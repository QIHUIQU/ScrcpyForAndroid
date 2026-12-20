package io.github.miuzarte.scrcpyforandroid.services.display

import android.util.Log
import io.github.miuzarte.scrcpyforandroid.nativecore.NativeAdbService
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolution.Phase
import io.github.miuzarte.scrcpyforandroid.storage.Storage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 被控端整机分辨率切换控制器（R17 P1）：ADB shell 执行 `wm size` / `wm density`，
 * 状态机与解析在 [AdbDisplayResolution]。默认关（setting key `autoDisplayResolution`）。
 *
 * 未接线点（B4/连接生命周期）：连接建立后 `arm + apply`、会话结束 `restoreIfOwned`、全屏「分辨率」按钮；
 * 本文件只提供后端入口，不自动触发。
 */
object AdbDisplayResolutionController {
    const val TAG = "AdbDisplayResolution"

    private val mutex = Mutex()

    @Volatile
    private var owned = AdbDisplayResolution.Owned()

    fun isEnabled(): Boolean =
        runCatching { Storage.appSettings.bundleState.value.autoDisplayResolution }.getOrDefault(false)

    fun state(): AdbDisplayResolution.Owned = owned

    suspend fun readSize(): AdbDisplayResolution.SizeState =
        AdbDisplayResolution.parseWmSize(NativeAdbService.shell(AdbDisplayResolution.CMD_SIZE))

    suspend fun readDensity(): AdbDisplayResolution.DensityState =
        AdbDisplayResolution.parseWmDensity(NativeAdbService.shell(AdbDisplayResolution.CMD_DENSITY))

    /** 读取当前状态并捕获基线；返回 false 表示不接管（原生/已是目标/读取失败）。 */
    suspend fun arm(preset: AdbDisplayResolution.Preset): Boolean = mutex.withLock {
        val current = runCatching { readSize() }.getOrNull()
        val density = runCatching { readDensity() }.getOrNull()
        val next = current?.let { AdbDisplayResolution.arm(it, preset) }
        owned = next ?: AdbDisplayResolution.Owned()
        Log.i(
            TAG,
            "arm preset=$preset state=[${current?.describe()}] density=[${density?.describe()}] " +
                "-> ${if (next != null) "ARMED" else "noop"}",
        )
        next != null
    }

    /** 发出 `wm size WxH` 并回读校验；失败即回滚到基线。 */
    suspend fun apply(): Boolean = mutex.withLock {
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
            return@withLock true
        }
        restoreLocked(active, "apply_failed")
        false
    }

    /** 回读当前是否仍是目标覆盖尺寸。 */
    suspend fun verify(): Boolean = mutex.withLock {
        val active = owned
        if (active.phase != Phase.APPLIED) return@withLock false
        val readBack = runCatching { readSize() }.getOrNull() ?: return@withLock false
        AdbDisplayResolution.verify(active, readBack).also {
            Log.i(TAG, "verify expected=${active.preset.size} readBack=[${readBack.describe()}] -> $it")
        }
    }

    /** 仅在本控制器接管期间恢复基线（ARMED/APPLIED；未接管 ⇒ no-op）。 */
    suspend fun restoreIfOwned(): Boolean = mutex.withLock {
        val active = owned
        if (!active.isOwned) return@withLock false
        restoreLocked(active, "restore")
    }

    private suspend fun restoreLocked(active: AdbDisplayResolution.Owned, reason: String): Boolean {
        val command = AdbDisplayResolution.restoreCommand(active)
        val sent = runCatching { NativeAdbService.shell(command) }.isSuccess
        val readBack = if (sent) runCatching { readSize() }.getOrNull() else null
        val next = if (readBack != null) AdbDisplayResolution.afterRestore(active, readBack) else active
        owned = next
        val restored = !next.isOwned
        Log.i(
            TAG,
            "restore($reason) command='$command' sent=$sent readBack=[${readBack?.describe()}] restored=$restored",
        )
        return restored
    }
}
