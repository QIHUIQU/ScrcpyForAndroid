package io.github.miuzarte.scrcpyforandroid.services.display

import android.content.Context
import android.util.Log
import io.github.miuzarte.scrcpyforandroid.nativecore.NativeAdbService
import io.github.miuzarte.scrcpyforandroid.services.AppRuntime
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Phase
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Preset
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Size
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.SizeState
import io.github.miuzarte.scrcpyforandroid.storage.Storage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 被控端整机分辨率切换控制器（R17 P1）：ADB shell 执行 `wm size` / `wm density`，
 * 状态机与解析在 [AdbDisplayResolution]。
 *
 * 所有权持久化到本机 SharedPreferences：进程被杀/重启后仍知道基线，避免 `wm size` override
 * 永久留在被控端。接线点：NativeCoreFacade 会话开始/结束、全屏 B4 快捷按钮（cyclePreset）。
 */
object AdbDisplayResolutionController {
    const val TAG = "AdbDisplayResolution"

    private const val PREFS = "display_resolution_state"
    private const val K_PHASE = "phase"
    private const val K_PRESET = "preset"
    private const val K_PHYS_W = "phys_w"
    private const val K_PHYS_H = "phys_h"
    private const val K_OVR_W = "ovr_w"
    private const val K_OVR_H = "ovr_h"
    private const val K_DEVICE_ID = "device_id"

    private val mutex = Mutex()

    @Volatile
    private var owned = AdbDisplayResolution.Owned()

    @Volatile
    private var ownedDeviceId: String? = null

    @Volatile
    private var loaded = false

    fun isEnabled(): Boolean =
        runCatching { Storage.appSettings.bundleState.value.autoDisplayResolution }.getOrDefault(false)

    fun state(): AdbDisplayResolution.Owned {
        loadLocked()
        return owned
    }

    suspend fun readSize(): AdbDisplayResolution.SizeState =
        AdbDisplayResolution.parseWmSize(NativeAdbService.shell(AdbDisplayResolution.CMD_SIZE))

    suspend fun readDensity(): AdbDisplayResolution.DensityState =
        AdbDisplayResolution.parseWmDensity(NativeAdbService.shell(AdbDisplayResolution.CMD_DENSITY))

    /** 会话开始：按设置自动接管并应用预设（NATIVE 则只恢复）。 */
    suspend fun onSessionStarted() {
        if (!isEnabled()) {
            restoreIfOwned()
            return
        }
        val preset = presetFromSetting()
        if (preset == Preset.NATIVE) {
            restoreIfOwned()
            return
        }
        if (arm(preset)) apply()
    }

    /** 会话结束：仅归还本控制器接管的基线。 */
    suspend fun onSessionStopped() {
        restoreIfOwned()
    }

    /** 读取当前状态并捕获基线；返回 false 表示不接管（原生/已是目标/读取失败/保留失败）。 */
    suspend fun arm(preset: Preset): Boolean = mutex.withLock {
        loadLocked()
        if (!checkDevice()) return@withLock false
        if (preset == Preset.NATIVE) {
            if (owned.isOwned) restoreLocked(owned, "arm_native")
            return@withLock false
        }
        if (owned.isOwned) {
            if (owned.preset == preset && owned.phase == Phase.APPLIED) {
                val current = runCatching { readSize() }.getOrNull()
                if (current?.override == preset.size || current?.effective == preset.size) {
                    Log.i(TAG, "arm preset=$preset already applied")
                    return@withLock true
                }
                if (current == null || !restoreLocked(owned, "rearm_verify")) {
                    Log.w(TAG, "arm preset=$preset -> stored APPLIED state no longer valid")
                    return@withLock false
                }
            } else if (!restoreLocked(owned, "rearm")) {
                Log.w(TAG, "arm preset=$preset -> previous ownership could not be restored")
                return@withLock false
            }
        }
        val current = runCatching { readSize() }.getOrNull()
        val density = runCatching { readDensity() }.getOrNull()
        val next = current?.let { AdbDisplayResolution.arm(it, preset) }
        if (next == null) {
            Log.i(
                TAG,
                "arm preset=$preset state=[${current?.describe()}] density=[${density?.describe()}] -> noop",
            )
            return@withLock false
        }
        owned = next
        ownedDeviceId = deviceId()
        saveLocked()
        Log.i(
            TAG,
            "arm preset=$preset baseline=[${current.describe()}] density=[${density?.describe()}] -> ARMED",
        )
        true
    }

    /** 发出 `wm size WxH` 并回读校验；失败即回滚到基线。 */
    suspend fun apply(): Boolean = mutex.withLock {
        loadLocked()
        if (!checkDevice()) return@withLock false
        val active = owned
        val command = AdbDisplayResolution.applyCommand(active.preset)
        if (active.phase != Phase.ARMED || command == null) {
            Log.i(TAG, "apply -> noop (phase=${active.phase})")
            return@withLock false
        }
        val sent = runCatching { NativeAdbService.shell(command) }.isSuccess
        val readBack = if (sent) runCatching { readSize() }.getOrNull() else null
        val verified = readBack?.let { AdbDisplayResolution.verify(active, it) } == true
        Log.i(
            TAG,
            "apply command='$command' sent=$sent readBack=[${readBack?.describe()}] verified=$verified",
        )
        if (readBack != null && verified) {
            owned = AdbDisplayResolution.afterApply(active, readBack)
            saveLocked()
            return@withLock true
        }
        restoreLocked(active, "apply_failed")
        false
    }

    /** 回读当前是否仍是目标覆盖尺寸。 */
    suspend fun verify(): Boolean = mutex.withLock {
        loadLocked()
        val active = owned
        if (active.phase != Phase.APPLIED) return@withLock false
        val readBack = runCatching { readSize() }.getOrNull() ?: return@withLock false
        AdbDisplayResolution.verify(active, readBack).also {
            Log.i(TAG, "verify expected=${active.preset.size} readBack=[${readBack.describe()}] -> $it")
        }
    }

    /** 仅在本控制器接管期间恢复基线（ARMED/APPLIED；未接管 ⇒ no-op）。 */
    suspend fun restoreIfOwned(): Boolean = mutex.withLock {
        loadLocked()
        val active = owned
        if (!active.isOwned) return@withLock false
        if (!checkDevice()) return@withLock false
        restoreLocked(active, "restore")
    }

    /** B4 快捷按钮：按 原生 → 1280×800 → 1600×1000 → 1920×1200 循环并立即应用。 */
    suspend fun cyclePreset(): String = mutex.withLock {
        loadLocked()
        if (!checkDevice()) throw IllegalStateException("Resolution state belongs to another device")
        val current = if (owned.isOwned) owned.preset else Preset.NATIVE
        val presets = Preset.entries
        val next = presets[(presets.indexOf(current) + 1) % presets.size]
        if (!applyPresetLocked(next)) throw IllegalStateException("Resolution preset $next could not be verified")
        Storage.appSettings.updateBundle { it.copy(autoDisplayResolutionPreset = next.name) }
        next.name
    }

    private suspend fun applyPresetLocked(preset: Preset): Boolean {
        if (preset == Preset.NATIVE) {
            return if (owned.isOwned) restoreLocked(owned, "preset_native") else true
        }
        if (owned.isOwned && owned.preset != preset) {
            if (!restoreLocked(owned, "preset_change")) return false
        }
        val current = runCatching { readSize() }.getOrNull()
        if (owned.isOwned && owned.preset == preset && owned.phase == Phase.APPLIED &&
            current?.override == preset.size
        ) return true
        val next = current?.let { AdbDisplayResolution.arm(it, preset) }
        if (next == null) {
            val adopted = current?.let { AdbDisplayResolution.adoptEffective(it, preset) }
            if (adopted != null) {
                owned = adopted
                ownedDeviceId = deviceId()
                saveLocked()
                Log.i(TAG, "preset=$preset already effective -> owned")
                return true
            }
            Log.i(TAG, "preset=$preset state=[${current?.describe()}] -> already/noop")
            return false
        }
        owned = next
        ownedDeviceId = deviceId()
        saveLocked()
        val command = AdbDisplayResolution.applyCommand(preset) ?: return false
        val sent = runCatching { NativeAdbService.shell(command) }.isSuccess
        val readBack = if (sent) runCatching { readSize() }.getOrNull() else null
        val verified = readBack?.let { AdbDisplayResolution.verify(owned, it) } == true
        Log.i(TAG, "cycle apply command='$command' sent=$sent readBack=[${readBack?.describe()}] verified=$verified")
        if (verified) {
            owned = AdbDisplayResolution.afterApply(owned, readBack)
            saveLocked()
            return true
        }
        restoreLocked(owned, "cycle_failed")
        return false
    }

    private suspend fun restoreLocked(active: AdbDisplayResolution.Owned, reason: String): Boolean {
        val before = runCatching { readSize() }.getOrNull() ?: return false
        if (active.phase == Phase.APPLIED && before.override != active.preset.size) {
            // 用户或另一个应用改过分辨率；不能再把过时基线强行写回。
            Log.w(TAG, "restore($reason) skipped: external override changed to ${before.override}")
            owned = AdbDisplayResolution.Owned()
            ownedDeviceId = null
            saveLocked()
            return true
        }
        if (before.override == active.baseline.override) {
            owned = AdbDisplayResolution.Owned()
            ownedDeviceId = null
            saveLocked()
            return true
        }
        val command = AdbDisplayResolution.restoreCommand(active)
        val sent = runCatching { NativeAdbService.shell(command) }.isSuccess
        val readBack = if (sent) runCatching { readSize() }.getOrNull() else null
        val next = if (readBack != null) AdbDisplayResolution.afterRestore(active, readBack) else active
        owned = next
        if (!next.isOwned) ownedDeviceId = null
        saveLocked()
        val restored = !next.isOwned
        Log.i(
            TAG,
            "restore($reason) command='$command' sent=$sent readBack=[${readBack?.describe()}] restored=$restored",
        )
        return restored
    }

    private fun presetFromSetting(): Preset = runCatching {
        Preset.valueOf(Storage.appSettings.bundleState.value.autoDisplayResolutionPreset)
    }.getOrDefault(Preset.P1600X1000)

    private suspend fun deviceId(): String =
        NativeAdbService.shell("settings get secure android_id").trim()
            .takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            ?: throw IllegalStateException("No stable controlled-device identity")

    /** Never apply/restore a prior device's wm size on a different currently connected phone. */
    private suspend fun checkDevice(): Boolean {
        val current = deviceId()
        if (owned.isOwned && ownedDeviceId != current) {
            Log.w(TAG, "resolution belongs to a different device; refusing mutation")
            return false
        }
        return true
    }

    private fun prefs() = AppRuntime.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun loadLocked() {
        if (loaded) return
        loaded = true
        val p = prefs()
        val phase = runCatching { Phase.valueOf(p.getString(K_PHASE, Phase.IDLE.name) ?: Phase.IDLE.name) }
            .getOrDefault(Phase.IDLE)
        if (phase == Phase.IDLE) {
            owned = AdbDisplayResolution.Owned()
            ownedDeviceId = null
            return
        }
        ownedDeviceId = p.getString(K_DEVICE_ID, null)
        val preset = runCatching { Preset.valueOf(p.getString(K_PRESET, Preset.NATIVE.name)!!) }
            .getOrDefault(Preset.NATIVE)
        val physW = p.getInt(K_PHYS_W, -1)
        val physH = p.getInt(K_PHYS_H, -1)
        val ovrW = p.getInt(K_OVR_W, -1)
        val ovrH = p.getInt(K_OVR_H, -1)
        owned = AdbDisplayResolution.Owned(
            phase = phase,
            preset = preset,
            baseline = SizeState(
                physical = if (physW > 0 && physH > 0) Size(physW, physH) else null,
                override = if (ovrW > 0 && ovrH > 0) Size(ovrW, ovrH) else null,
            ),
        )
    }

    private fun saveLocked() {
        val p = prefs().edit()
        if (!owned.isOwned) {
            p.clear().commit()
            return
        }
        p.putString(K_PHASE, owned.phase.name)
            .putString(K_DEVICE_ID, ownedDeviceId)
            .putString(K_PRESET, owned.preset.name)
            .putInt(K_PHYS_W, owned.baseline.physical?.width ?: -1)
            .putInt(K_PHYS_H, owned.baseline.physical?.height ?: -1)
            .putInt(K_OVR_W, owned.baseline.override?.width ?: -1)
            .putInt(K_OVR_H, owned.baseline.override?.height ?: -1)
            .commit()
    }
}
