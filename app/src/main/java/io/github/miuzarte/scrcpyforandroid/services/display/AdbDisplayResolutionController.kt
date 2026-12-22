package io.github.miuzarte.scrcpyforandroid.services.display

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import io.github.miuzarte.scrcpyforandroid.nativecore.NativeAdbService
import io.github.miuzarte.scrcpyforandroid.services.AppRuntime
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Phase
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Preset
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Size
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.SizeState
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Zoom
import io.github.miuzarte.scrcpyforandroid.storage.Storage
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 被控端整机分辨率 / 界面缩放控制器：ADB shell 执行 `wm size` / `wm density`，
 * 状态机与解析在 [AdbDisplayResolution]。
 *
 * 所有权持久化到本机 SharedPreferences：进程被杀/重启后仍知道基线，避免 override
 * 永久留在被控端。控制端锁屏/熄屏时恢复基线并保留 SUSPENDED 记录，解锁且会话仍活跃时
 * 重新应用；会话结束或关闭开关时彻底归还并清除记录。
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
    private const val K_TARGET_W = "target_w"
    private const val K_TARGET_H = "target_h"
    private const val K_ZOOM = "zoom"
    private const val K_SIZE_MANAGED = "size_managed"
    private const val K_DENS_PHYS = "dens_phys"
    private const val K_DENS_OVR = "dens_ovr"

    private enum class RestoreResult { RESTORED, RELEASED_EXTERNAL, FAILED }

    private val mutex = Mutex()

    @Volatile
    private var owned = AdbDisplayResolution.Owned()

    @Volatile
    private var ownedDeviceId: String? = null

    @Volatile
    private var loaded = false

    fun isEnabled(): Boolean =
        runCatching { Storage.appSettings.bundleState.value.autoDisplayResolution }.getOrDefault(true)

    fun state(): AdbDisplayResolution.Owned {
        loadLocked()
        return owned
    }

    /** 首包仍是 wm size 变更前的物理尺寸时，等目标尺寸的新视频包，不触发降级。 */
    fun isStaleBaselineFrame(width: Int, height: Int): Boolean =
        AdbDisplayResolution.isStaleBaselineFrame(owned, width, height)

    suspend fun readSize(): AdbDisplayResolution.SizeState =
        AdbDisplayResolution.parseWmSize(NativeAdbService.shell(AdbDisplayResolution.CMD_SIZE))

    suspend fun readDensity(): AdbDisplayResolution.DensityState =
        AdbDisplayResolution.parseWmDensity(NativeAdbService.shell(AdbDisplayResolution.CMD_DENSITY))

    /** 会话开始：按已保存设置自动接管并应用（开关关闭/原生则只恢复）。 */
    suspend fun onSessionStarted() = mutex.withLock {
        loadLocked()
        if (!isEnabled()) {
            restoreCurrentLocked("session_disabled")
            return@withLock
        }
        val selection = selectionFromSettings()
        if (!checkDevice()) return@withLock
        applySelectionLocked(
            selection.preset,
            selection.customSize,
            selection.zoom,
            "session_started",
            adoptIfEffective = false,
        )
    }

    /** 会话结束：仅归还本控制器接管的基线。 */
    suspend fun onSessionStopped() {
        mutex.withLock {
            loadLocked()
            restoreCurrentLocked("session_stopped")
        }
    }

    /** 控制端真正锁屏/熄屏：立即恢复基线，保留 SUSPENDED 记录供解锁重新应用。 */
    suspend fun onControlScreenLocked(): Boolean = mutex.withLock {
        loadLocked()
        val active = owned
        if (!active.isOwned) return@withLock false
        if (active.phase == Phase.SUSPENDED) return@withLock true
        if (!checkDevice()) return@withLock false
        val result = restoreLocked(active, "control_locked", suspendAfter = true)
        Log.i(TAG, "control screen locked -> restore=$result")
        result != RestoreResult.FAILED
    }

    /** 控制端解锁且会话仍活跃：重新应用上次接管的自动/预设/自定义与缩放。 */
    suspend fun onControlScreenUnlocked(): Boolean = mutex.withLock {
        loadLocked()
        if (AppRuntime.scrcpy?.isStarted() != true) return@withLock false
        val active = owned
        if (!active.isOwned) return@withLock false
        if (!checkDevice()) return@withLock false
        when (active.phase) {
            Phase.SUSPENDED -> {
                val size = runCatching { readSize() }.getOrNull() ?: return@withLock false
                val density = runCatching { readDensity() }.getOrNull() ?: return@withLock false
                if (!AdbDisplayResolution.baselineIntact(active, size, density)) {
                    Log.w(TAG, "unlock skipped: baseline changed externally while suspended")
                    clearLocked()
                    return@withLock false
                }
                val rearmed = active.copy(phase = Phase.ARMED)
                owned = rearmed
                saveLocked()
                executeApplyLocked(rearmed, "control_unlocked")
            }
            Phase.ARMED -> {
                owned = active.copy(phase = Phase.ARMED)
                saveLocked()
                executeApplyLocked(active.copy(phase = Phase.ARMED), "control_unlocked_retry")
            }
            Phase.APPLIED -> {
                val size = runCatching { readSize() }.getOrNull() ?: return@withLock false
                val density = runCatching { readDensity() }.getOrNull() ?: return@withLock false
                if (AdbDisplayResolution.verify(active, size, density)) {
                    true
                } else if (AdbDisplayResolution.externallyChanged(active, size, density)) {
                    Log.w(TAG, "unlock skipped: external override changed while locked")
                    clearLocked()
                    false
                } else {
                    val rearmed = active.copy(phase = Phase.ARMED)
                    owned = rearmed
                    saveLocked()
                    executeApplyLocked(rearmed, "control_unlocked_repair")
                }
            }
            Phase.IDLE -> false
        }
    }

    /** 设置页开关关闭：恢复基线并释放接管，不留下 override。 */
    suspend fun onAutoResolutionDisabled(): Boolean = mutex.withLock {
        loadLocked()
        restoreCurrentLocked("disabled") != RestoreResult.FAILED
    }

    /**
     * 设置页修改后立即应用（调用方已先把设置写入 DataStore，参数显式传入避免读到旧值）。
     * 没有活跃会话时只保存设置，不碰被控端。
     */
    suspend fun applySelection(preset: Preset, customSize: Size?, zoom: Zoom): Boolean = mutex.withLock {
        loadLocked()
        if (AppRuntime.scrcpy?.isStarted() != true) return@withLock true
        if (!checkDevice()) return@withLock false
        applySelectionLocked(preset, customSize, zoom, "settings", adoptIfEffective = false)
    }

    /** 读取当前状态并捕获基线；返回 false 表示不接管（原生/已是目标/读取失败/保留失败）。 */
    suspend fun arm(preset: Preset): Boolean = mutex.withLock {
        loadLocked()
        if (!checkDevice()) return@withLock false
        if (preset == Preset.NATIVE) {
            if (owned.isOwned) restoreLocked(owned, "arm_native", suspendAfter = false)
            return@withLock false
        }
        if (owned.isOwned) {
            if (!restoreLocked(owned, "arm_previous", suspendAfter = false).let {
                    it == RestoreResult.RESTORED
                }
            ) return@withLock false
        }
        val current = runCatching { readSize() }.getOrNull() ?: return@withLock false
        val density = runCatching { readDensity() }.getOrNull()
        val target = resolveTarget(preset, null, current.physical) ?: return@withLock false
        val next = AdbDisplayResolution.arm(current, preset, target, Zoom.Z100, density ?: return@withLock false)
            ?: return@withLock false
        val id = runCatching { deviceId() }.getOrNull() ?: return@withLock false
        owned = next
        ownedDeviceId = id
        saveLocked()
        Log.i(TAG, "arm preset=$preset baseline=[${current.describe()}] -> ARMED")
        true
    }

    /** 发出接管命令并回读校验；失败即回滚到基线。 */
    suspend fun apply(): Boolean = mutex.withLock {
        loadLocked()
        if (!checkDevice()) return@withLock false
        val active = owned
        if (active.phase != Phase.ARMED) {
            Log.i(TAG, "apply -> noop (phase=${active.phase})")
            return@withLock false
        }
        executeApplyLocked(active, "apply")
    }

    /** 回读当前是否仍是目标覆盖尺寸与密度。 */
    suspend fun verify(): Boolean = mutex.withLock {
        loadLocked()
        val active = owned
        if (active.phase != Phase.APPLIED) return@withLock false
        val readBack = runCatching { readSize() }.getOrNull() ?: return@withLock false
        val densityBack = runCatching { readDensity() }.getOrNull() ?: return@withLock false
        AdbDisplayResolution.verify(active, readBack, densityBack).also {
            Log.i(
                TAG,
                "verify target=${active.target} zoom=${active.zoom} size=[${readBack.describe()}] " +
                    "density=[${densityBack.describe()}] -> $it",
            )
        }
    }

    /** 仅在本控制器接管期间恢复基线（ARMED/APPLIED/SUSPENDED；未接管 ⇒ no-op）。 */
    suspend fun restoreIfOwned(): Boolean = mutex.withLock {
        loadLocked()
        restoreCurrentLocked("restore") != RestoreResult.FAILED
    }

    /** B4 快捷按钮：保留原有四档循环，不丢失自定义宽高与当前缩放。 */
    suspend fun cyclePreset(): String = mutex.withLock {
        loadLocked()
        if (!checkDevice()) throw IllegalStateException("Resolution state belongs to another device")
        val current = owned.preset.takeIf { it in AdbDisplayResolution.CYCLE_PRESETS } ?: Preset.NATIVE
        val presets = AdbDisplayResolution.CYCLE_PRESETS
        val next = presets[(presets.indexOf(current) + 1) % presets.size]
        val selection = selectionFromSettings()
        if (!applySelectionLocked(
                next,
                selection.customSize,
                selection.zoom,
                "cycle",
                adoptIfEffective = true,
            )
        ) {
            throw IllegalStateException("Resolution preset $next could not be verified")
        }
        // B4 快捷循环只作用于当前会话（自动适配/设置里的默认预设不被改写），
        // 避免一次切到横屏预设后，下次首次连接默认也跟着变成横屏。
        next.name
    }

    private suspend fun restoreCurrentLocked(reason: String): RestoreResult {
        val active = owned
        if (!active.isOwned) return RestoreResult.RESTORED
        if (!checkDevice()) return RestoreResult.FAILED
        return restoreLocked(active, reason, suspendAfter = false)
    }

    private suspend fun applySelectionLocked(
        preset: Preset,
        customSize: Size?,
        zoom: Zoom,
        reason: String,
        adoptIfEffective: Boolean,
    ): Boolean {
        if (preset == Preset.CUSTOM && (customSize == null || !AdbDisplayResolution.isValidCustomSize(customSize))) {
            Log.w(TAG, "apply($reason) custom size invalid: $customSize")
            return false
        }
        var current = runCatching { readSize() }.getOrNull()
        var density = runCatching { readDensity() }.getOrNull()
        if (current == null || density == null) {
            Log.w(TAG, "apply($reason) read state failed")
            return false
        }
        var target = resolveTarget(preset, customSize, current.physical)
        if (preset == Preset.AUTO && target == null) {
            Log.w(TAG, "apply($reason) cannot resolve auto target (physical=${current.physical}, bounds=${controllerBounds()})")
            return false
        }

        if (owned.isOwned) {
            val active = owned
            if (active.phase == Phase.SUSPENDED &&
                !AdbDisplayResolution.baselineIntact(active, current, density)
            ) {
                Log.w(TAG, "apply($reason) baseline changed externally while suspended; refusing mutation")
                clearLocked()
                return false
            }
            val same = active.phase == Phase.APPLIED && active.target == target && active.zoom == zoom
            if (same) {
                if (AdbDisplayResolution.verify(active, current, density)) {
                    if (active.preset != preset) {
                        owned = active.copy(preset = preset)
                        saveLocked()
                    }
                    return true
                }
                // 不把外部 override 变更当成自己的状态继续写；若只是回到基线（如被控端重启），继续重新应用。
                Log.w(TAG, "apply($reason) stored APPLIED no longer verifies")
                val restored = restoreLocked(active, "${reason}_verify_failed", suspendAfter = false)
                if (restored != RestoreResult.RESTORED) return false
                current = runCatching { readSize() }.getOrNull() ?: return false
                density = runCatching { readDensity() }.getOrNull() ?: return false
                target = resolveTarget(preset, customSize, current.physical)
                if (preset == Preset.AUTO && target == null) return false
            }
            val restored = restoreLocked(active, "${reason}_rearm", suspendAfter = false)
            if (restored != RestoreResult.RESTORED) {
                Log.w(TAG, "apply($reason) previous ownership not restored: $restored")
                return false
            }
            current = runCatching { readSize() }.getOrNull() ?: return false
            density = runCatching { readDensity() }.getOrNull() ?: return false
            target = resolveTarget(preset, customSize, current.physical)
            if (preset == Preset.AUTO && target == null) return false
        }

        val next = AdbDisplayResolution.arm(current, preset, target, zoom, density)
        if (next == null) {
            if (adoptIfEffective && target != null && current.effective == target) {
                val adopted = AdbDisplayResolution.adoptEffective(current, preset)
                if (adopted != null) {
                    owned = adopted.copy(zoom = zoom, densityBaseline = density)
                    ownedDeviceId = runCatching { deviceId() }.getOrNull()
                    saveLocked()
                    Log.i(TAG, "preset=$preset already effective -> owned")
                    return true
                }
            }
            Log.i(
                TAG,
                "apply($reason) preset=$preset target=$target zoom=$zoom state=[${current.describe()}] " +
                    "density=[${density.describe()}] -> noop",
            )
            return true
        }
        val id = runCatching { deviceId() }.getOrNull() ?: return false
        owned = next
        ownedDeviceId = id
        saveLocked() // 写前持久化
        return executeApplyLocked(next, reason)
    }

    private suspend fun executeApplyLocked(active: AdbDisplayResolution.Owned, reason: String): Boolean {
        val commands = AdbDisplayResolution.applyCommands(active)
        Log.i(TAG, "apply($reason) commands=$commands target=${active.target} zoom=${active.zoom}")
        var allSent = true
        for (command in commands) {
            val sent = runCatching { NativeAdbService.shell(command) }
            if (sent.isFailure) allSent = false
            Log.i(TAG, "apply($reason) command='$command' sent=${sent.isSuccess}")
        }
        if (commands.any { it.startsWith("wm ") }) {
            // 熄屏状态下 launcher 常常不会处理 density 配置变更，先亮屏让它完成重排；
            // 之后 scrcpy 的熄屏逻辑会在会话启动后立即关屏，不影响黑屏使用。
            runCatching { NativeAdbService.shell("input keyevent KEYCODE_WAKEUP") }
                .onFailure { Log.w(TAG, "apply($reason) wake screen failed", it) }
            delay(350)
        }
        val readBack = runCatching { readSize() }.getOrNull()
        val densityBack = runCatching { readDensity() }.getOrNull()
        val verified = allSent && readBack != null && densityBack != null &&
            AdbDisplayResolution.verify(active, readBack, densityBack)
        Log.i(
            TAG,
            "apply($reason) readBack=[${readBack?.describe()}] density=[${densityBack?.describe()}] " +
                "sent=$allSent verified=$verified",
        )
        if (verified) {
            owned = AdbDisplayResolution.afterApply(active, readBack, densityBack)
            saveLocked()
            return true
        }
        restoreLocked(active, "${reason}_failed", suspendAfter = false)
        return false
    }

    private suspend fun restoreLocked(
        active: AdbDisplayResolution.Owned,
        reason: String,
        suspendAfter: Boolean,
    ): RestoreResult {
        if (active.phase == Phase.SUSPENDED) {
            if (!suspendAfter) clearLocked()
            return RestoreResult.RESTORED
        }
        val before = runCatching { readSize() }.getOrNull()
        val beforeDensity = runCatching { readDensity() }.getOrNull()
        if (before == null || beforeDensity == null) {
            Log.w(TAG, "restore($reason) read failed; keeping ownership")
            return RestoreResult.FAILED
        }
        if (AdbDisplayResolution.externallyChanged(active, before, beforeDensity)) {
            if (AdbDisplayResolution.baselineIntact(active, before, beforeDensity)) {
                // 重启/外部重置把设置回到了基线：清掉陈旧记录，不要阻止本次重新接管。
                Log.i(TAG, "restore($reason) already back at baseline -> release stale ownership")
                if (suspendAfter) {
                    owned = active.copy(phase = Phase.SUSPENDED)
                    saveLocked()
                } else {
                    clearLocked()
                }
                return RestoreResult.RESTORED
            }
            Log.w(
                TAG,
                "restore($reason) skipped: external override changed " +
                    "size=[${before.describe()}] density=[${beforeDensity.describe()}]",
            )
            clearLocked()
            return RestoreResult.RELEASED_EXTERNAL
        }
        val needSize = active.sizeManaged && active.target != null &&
            before.override != active.baseline.override
        val needDensity = AdbDisplayResolution.densityManaged(active) &&
            beforeDensity.override != active.densityBaseline.override
        if (!needSize && !needDensity) {
            if (suspendAfter) {
                owned = active.copy(phase = Phase.SUSPENDED)
            } else {
                clearLocked()
            }
            saveLocked()
            Log.i(TAG, "restore($reason) already at baseline -> phase=${owned.phase}")
            return RestoreResult.RESTORED
        }

        // 写前持久化可恢复状态（用 ARMED 表示正在恢复，失败时下次可重试）
        if (active.phase != Phase.ARMED) {
            owned = active.copy(phase = Phase.ARMED)
            saveLocked()
        }
        val commands = mutableListOf<String>()
        if (needSize) commands += AdbDisplayResolution.restoreCommand(active)
        if (needDensity) commands += AdbDisplayResolution.restoreDensityCommand(active)
        var allSent = true
        for (command in commands) {
            val sent = runCatching { NativeAdbService.shell(command) }
            if (sent.isFailure) allSent = false
            Log.i(TAG, "restore($reason) command='$command' sent=${sent.isSuccess}")
        }
        val sizeBack = runCatching { readSize() }.getOrNull()
        val densityBack = runCatching { readDensity() }.getOrNull()
        val restored = allSent && sizeBack != null && densityBack != null &&
            AdbDisplayResolution.baselineIntact(active, sizeBack, densityBack)
        if (restored) {
            if (suspendAfter) {
                owned = active.copy(phase = Phase.SUSPENDED)
            } else {
                clearLocked()
            }
            saveLocked()
        } else {
            // 保留 ARMED（写前已持久化），后续解锁/会话结束可重试恢复
            saveLocked()
        }
        Log.i(
            TAG,
            "restore($reason) sent=$allSent size=[${sizeBack?.describe()}] " +
                "density=[${densityBack?.describe()}] restored=$restored phase=${owned.phase}",
        )
        return if (restored) RestoreResult.RESTORED else RestoreResult.FAILED
    }

    private fun clearLocked() {
        owned = AdbDisplayResolution.Owned()
        ownedDeviceId = null
        saveLocked()
    }

    private data class Selection(
        val preset: Preset,
        val customSize: Size?,
        val zoom: Zoom,
    )

    private fun selectionFromSettings(): Selection = runCatching {
        val bundle = Storage.appSettings.bundleState.value
        val preset = runCatching { Preset.valueOf(bundle.autoDisplayResolutionPreset) }
            .getOrDefault(Preset.AUTO)
        val custom = AdbDisplayResolution.parseCustomSize(
            bundle.autoDisplayResolutionCustomWidth.toString(),
            bundle.autoDisplayResolutionCustomHeight.toString(),
        )
        Selection(preset, custom, Zoom.fromScale(bundle.autoDisplayResolutionZoom))
    }.getOrDefault(Selection(Preset.AUTO, null, Zoom.DEFAULT))

    private suspend fun resolveTarget(preset: Preset, custom: Size?, physical: Size?): Size? =
        when (preset) {
            Preset.AUTO -> physical?.let { p ->
                controllerBounds()?.let { bounds -> AdbDisplayResolution.autoTarget(p, bounds) }
            }
            Preset.NATIVE -> null
            Preset.CUSTOM -> custom?.takeIf(AdbDisplayResolution::isValidCustomSize)
            else -> preset.size
        }

    /** 控制端（平板）真实屏幕边界，用 Android API 取当前方向下的全屏像素尺寸。 */
    private fun controllerBounds(): Size? = runCatching {
        val context = AppRuntime.context
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@runCatching null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            Size(bounds.width(), bounds.height())
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            Size(metrics.widthPixels, metrics.heightPixels)
        }
    }.getOrNull()?.takeIf { it.width > 0 && it.height > 0 }

    private suspend fun deviceId(): String =
        NativeAdbService.shell("settings get secure android_id").trim()
            .takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
            ?: throw IllegalStateException("No stable controlled-device identity")

    /** Never apply/restore a prior device's wm size/density on a different currently connected phone. */
    private suspend fun checkDevice(): Boolean {
        val current = runCatching { deviceId() }.getOrNull() ?: return false
        if (owned.isOwned && ownedDeviceId != current) {
            Log.w(TAG, "display state belongs to a different device; refusing mutation")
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
        val targetW = p.getInt(K_TARGET_W, -1)
        val targetH = p.getInt(K_TARGET_H, -1)
        val target = when {
            !p.contains(K_TARGET_W) -> preset.size // 旧版本记录没有 target 字段
            targetW > 0 && targetH > 0 -> Size(targetW, targetH)
            else -> null
        }
        val sizeManaged = if (p.contains(K_SIZE_MANAGED)) {
            p.getBoolean(K_SIZE_MANAGED, false)
        } else {
            target != null
        }
        val zoom = runCatching { Zoom.valueOf(p.getString(K_ZOOM, Zoom.DEFAULT.name)!!) }
            .getOrDefault(Zoom.DEFAULT)
        val densPhys = p.getInt(K_DENS_PHYS, -1)
        val densOvr = p.getInt(K_DENS_OVR, -1)
        val baselineOverride = if (ovrW > 0 && ovrH > 0) Size(ovrW, ovrH) else null
        val baselineDensityOverride = if (densOvr > 0) densOvr else null
        // 旧构建没有 size_managed 字段：当时若安装/杀进程中断，会把上一次会话目标
        // 误记成基线。两者都有旧覆盖时按遗留污染处理，恢复时归还物理原机状态。
        val legacyPolluted = !p.contains(K_SIZE_MANAGED) &&
            baselineOverride != null && baselineDensityOverride != null
        // 老状态把旧预设目标（如 1600x1000）误当成用户基线；这类 preset 尺寸不可能是设备原机
        // 物理基线，恢复时按物理原机处理，避免永久残留横屏/旧密度覆盖。
        val baselineLooksLikePreset = baselineOverride != null &&
            Preset.entries.mapNotNull { it.size }.contains(baselineOverride)
        val pollutedBaseline = legacyPolluted || baselineLooksLikePreset
        owned = AdbDisplayResolution.Owned(
            phase = phase,
            preset = preset,
            baseline = SizeState(
                physical = if (physW > 0 && physH > 0) Size(physW, physH) else null,
                override = if (pollutedBaseline) null else baselineOverride,
            ),
            target = target,
            sizeManaged = sizeManaged,
            zoom = zoom,
            densityBaseline = AdbDisplayResolution.DensityState(
                physical = if (densPhys > 0) densPhys else null,
                override = if (pollutedBaseline) null else baselineDensityOverride,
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
            .putString(K_ZOOM, owned.zoom.name)
            .putBoolean(K_SIZE_MANAGED, owned.sizeManaged)
            .putInt(K_TARGET_W, owned.target?.width ?: -1)
            .putInt(K_TARGET_H, owned.target?.height ?: -1)
            .putInt(K_PHYS_W, owned.baseline.physical?.width ?: -1)
            .putInt(K_PHYS_H, owned.baseline.physical?.height ?: -1)
            .putInt(K_OVR_W, owned.baseline.override?.width ?: -1)
            .putInt(K_OVR_H, owned.baseline.override?.height ?: -1)
            .putInt(K_DENS_PHYS, owned.densityBaseline.physical ?: -1)
            .putInt(K_DENS_OVR, owned.densityBaseline.override ?: -1)
            .commit()
    }
}
