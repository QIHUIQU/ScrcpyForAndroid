package io.github.miuzarte.scrcpyforandroid.services

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.miuzarte.scrcpyforandroid.StreamActivity
import io.github.miuzarte.scrcpyforandroid.nativecore.NativeAdbService
import io.github.miuzarte.scrcpyforandroid.services.display.AdbDisplayResolutionController
import io.github.miuzarte.scrcpyforandroid.services.lockwake.ControlledLockTimer
import io.github.miuzarte.scrcpyforandroid.services.lockwake.ControlledLockWakeController
import io.github.miuzarte.scrcpyforandroid.storage.Storage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * UnlockJumpController —— "解锁/回前台自动跳回远控"（移植 EasyControl 的
 * autoJumpOnUnlock + MainAutoJumpPlan 口径）。
 *
 * 触发面（三路冗余，任一先到即触发；去抖 1.5s）：
 *  1. ACTION_USER_PRESENT（解锁广播）
 *  2. ACTION_SCREEN_ON（亮屏广播；有锁屏时 keyguard 解除后才跳）
 *  3. 前台轮询兜底（2s；屏幕"可用性" false→true 跳变时触发）——即使本设备把全部
 *     广播都吞掉，轮询也能工作。
 *
 * 注册生命周期：**进程级**（Application 上下文；AppRuntime.init 一次注册，永不反注册，
 * 重连/会话抖动不影响）。原项目结论（RecoveryDynamicReceiverRegistrar）：targetSdk ≥ 26
 * 时 USER_PRESENT/SCREEN_ON 不在隐式广播豁免清单内，必须动态注册；这里用 EXPORTED
 * （过滤器只含受保护广播，其他应用无法伪造发送；EXPORTED 最大化各 ROM 送达率）。
 *
 * 判据（等价 MainAutoJumpPlan 五条）：enabled && sessionActive && !streamForeground
 * ⇒ startActivity(StreamActivity)（NEW_TASK|REORDER_TO_FRONT：实例存在则 reorder 不重建，
 * 不存在才新建）。触发来源包括 MainActivity.onResume（主界面被拉起时立即转串流）。
 *
 * 日志（tag UnlockJump，全量可 grep）：注册、每次广播送达、每次触发与判定、跳转结果。
 */
object UnlockJumpController {
    const val TAG = "UnlockJump"

    private const val POLL_INTERVAL_MS = 2_000L
    private const val JUMP_DEBOUNCE_MS = 1_500L
    private const val KEYCODE_SLEEP = 223

    /** 纯判据（JVM-testable）。 */
    fun shouldJump(enabled: Boolean, sessionActive: Boolean, streamInForeground: Boolean): Boolean =
        enabled && sessionActive && !streamInForeground

    /** 轮询跳变判据（JVM-testable）：屏幕从"不可用"变为"可用"（亮屏且无锁屏）才触发。 */
    fun shouldTriggerOnWakeTransition(usable: Boolean, lastUsable: Boolean): Boolean =
        usable && !lastUsable

    /** 解锁重新应用分辨率：必须屏幕已解锁（keyguard 解除）且仍有活跃会话。 */
    fun shouldReapplyResolutionOnUnlock(keyguardLocked: Boolean, sessionActive: Boolean): Boolean =
        !keyguardLocked && sessionActive

    @Volatile
    private var installed = false

    @Volatile
    private var lastJumpAttemptMs = 0L

    private val pollScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val controlledLockTimer = ControlledLockTimer()

    private val controlledLockScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var controlledLockJob: Job? = null

    /** Monotonic token invalidating a due callback if the control screen woke/unlocked meanwhile. */
    @Volatile
    private var controlledLockGeneration = 0L

    @Volatile
    private var controlledLockWakeLock: PowerManager.WakeLock? = null

    /** 控制端熄屏（广播/轮询兜底）：60s 后若仍未亮屏且会话仍在，向被控端发 KEYCODE_SLEEP。 */
    @Synchronized
    private fun armControlledLock(source: String) {
        // 已在计时（重复熄屏广播）⇒ 不重复起 job、不延后；新一回合才重启计时
        if (!controlledLockTimer.onControlScreenOff(SystemClock.elapsedRealtime())) return
        controlledLockJob?.cancel()
        releaseControlledLockWakeLock()
        val generation = ++controlledLockGeneration
        val wakeLock = runCatching {
            val pm = AppRuntime.context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                ?: return@runCatching null
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Scrcpy:ControlledLock").apply {
                setReferenceCounted(false)
                // 兜底超时：正常由 due/cancel/finally 提前释放。
                acquire(ControlledLockTimer.DEFAULT_TIMEOUT_MS + 15_000L)
            }
        }.onFailure { Log.w(TAG, "controlled lock wake lock acquire failed", it) }.getOrNull()
        controlledLockWakeLock = wakeLock
        Log.i(TAG, "controlled lock timer armed ($source, ${ControlledLockTimer.DEFAULT_TIMEOUT_MS}ms)")
        controlledLockJob = controlledLockScope.launch {
            try {
                delay(ControlledLockTimer.DEFAULT_TIMEOUT_MS)
                onControlledLockDue(generation)
            } finally {
                releaseControlledLockWakeLock(wakeLock)
            }
        }
    }

    /** 控制端进入锁屏/熄屏：立即恢复本应用接管的 wm size/density 基线（与 B1 60s 计时独立）。 */
    private fun restoreResolutionOnControlLocked(source: String) {
        pollScope.launch(start = CoroutineStart.UNDISPATCHED) {
            runCatching { AdbDisplayResolutionController.onControlScreenLocked() }
                .onSuccess { restored ->
                    if (restored) Log.i(TAG, "display resolution baseline restored ($source)")
                }
                .onFailure { Log.w(TAG, "display resolution lock restore failed ($source)", it) }
        }
    }

    /** 控制端解锁且会话仍活跃：重新应用上次接管的分辨率与缩放。 */
    private fun reapplyResolutionOnControlUnlocked(source: String, keyguardLocked: Boolean) {
        val sessionActive = AppRuntime.scrcpy?.isStarted() == true
        if (!shouldReapplyResolutionOnUnlock(keyguardLocked, sessionActive)) {
            Log.i(
                TAG,
                "display resolution reapply skipped ($source keyguardLocked=$keyguardLocked " +
                    "sessionActive=$sessionActive)",
            )
            return
        }
        pollScope.launch(start = CoroutineStart.UNDISPATCHED) {
            runCatching { AdbDisplayResolutionController.onControlScreenUnlocked() }
                .onSuccess { applied ->
                    if (applied) Log.i(TAG, "display resolution reapplied ($source)")
                }
                .onFailure { Log.w(TAG, "display resolution reapply failed ($source)", it) }
        }
    }

    @Synchronized
    private fun releaseControlledLockWakeLock(expected: PowerManager.WakeLock? = controlledLockWakeLock) {
        val current = controlledLockWakeLock ?: return
        if (expected != null && current !== expected) return
        controlledLockWakeLock = null
        runCatching { if (current.isHeld) current.release() }
            .onFailure { Log.w(TAG, "controlled lock wake lock release failed", it) }
    }

    /** 控制端亮屏/解锁：取消计时（未计时则静默）。 */
    @Synchronized
    private fun cancelControlledLock(reason: String) {
        val wasArmed = controlledLockTimer.isArmed() || controlledLockJob != null
        controlledLockTimer.onControlAwake()
        controlledLockJob?.cancel()
        controlledLockJob = null
        controlledLockGeneration++
        releaseControlledLockWakeLock()
        if (wasArmed) Log.i(TAG, "controlled lock timer cancelled ($reason)")
    }

    /** 会话结束：取消计时（NativeCoreFacade.onScrcpySessionStopped 调用）。 */
    @Synchronized
    fun onSessionStopped() {
        val wasArmed = controlledLockTimer.isArmed() || controlledLockJob != null
        controlledLockTimer.onSessionEnded()
        controlledLockJob?.cancel()
        controlledLockJob = null
        controlledLockGeneration++
        releaseControlledLockWakeLock()
        if (wasArmed) Log.i(TAG, "controlled lock timer cancelled (session_stopped)")
    }

    /** 到点：优先走控制会话 injectKeycode，控制通道不可用再退回 ADB shell input keyevent。 */
    private suspend fun onControlledLockDue(generation: Long) {
        val scrcpy = AppRuntime.scrcpy
        val sessionActive = scrcpy?.isStarted() == true
        if (!controlledLockTimer.takeDue(SystemClock.elapsedRealtime(), sessionActive)) {
            Log.i(TAG, "controlled lock timer due -> noop (sessionActive=$sessionActive or already taken)")
            return
        }
        // 取走 deadline 之后仍可能被解锁/会话结束抢占：发送前再核对一次。
        val keyguardLocked = keyguardManager()?.isKeyguardLocked == true
        val interactive = runCatching {
            (AppRuntime.context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive
        }.getOrNull() ?: false
        val screenUsable = interactive && !keyguardLocked
        if (generation != controlledLockGeneration || screenUsable) {
            Log.i(
                TAG,
                "controlled lock due -> skip (generation=$generation/${controlledLockGeneration} " +
                    "keyguardLocked=$keyguardLocked interactive=$interactive)",
            )
            return
        }
        val stillDue = {
            generation == controlledLockGeneration &&
                AppRuntime.scrcpy === scrcpy && scrcpy?.isStarted() == true &&
                (keyguardManager()?.isKeyguardLocked == true ||
                    (AppRuntime.context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                        ?.isInteractive == false)
        }
        val sentBySession = scrcpy != null && runCatching {
            scrcpy.injectKeycode(0, KEYCODE_SLEEP, notifyBlackout = false, precondition = stillDue) &&
                scrcpy.injectKeycode(1, KEYCODE_SLEEP, notifyBlackout = false, precondition = stillDue)
        }.getOrDefault(false)
        if (sentBySession) {
            Log.i(TAG, "controlled lock: KEYCODE_SLEEP($KEYCODE_SLEEP) sent via control session")
            return
        }
        if (!stillDue()) {
            Log.i(TAG, "controlled lock fallback cancelled by wake/session change")
            return
        }
        val sentByShell = runCatching { NativeAdbService.shell("input keyevent $KEYCODE_SLEEP") }.isSuccess
        Log.i(TAG, "controlled lock: session=$sentBySession -> shell fallback sent=$sentByShell")
    }

    private val receiver: BroadcastReceiver by lazy {
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val action = intent.action ?: return
                Log.i(TAG, "broadcast: $action")
                when (action) {
                    Intent.ACTION_USER_PRESENT -> {
                        cancelControlledLock("user_present")
                        ControlledLockWakeController.onControlUnlocked("user_present")
                        reapplyResolutionOnControlUnlocked("user_present", keyguardLocked = false)
                        tryJump(source = "user_present")
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        val keyguardLocked = keyguardManager()?.isKeyguardLocked == true
                        if (keyguardLocked) {
                            // 亮屏但仍是锁屏（如通知亮屏）不算解锁：保留 60s 计时，也不重应用分辨率。
                            restoreResolutionOnControlLocked("screen_on_locked")
                            Log.i(TAG, "screen_on: keyguard locked -> keep controlled-lock timer, wait for user_present/poll")
                        } else {
                            cancelControlledLock("screen_on")
                            ControlledLockWakeController.onControlUnlocked("screen_on")
                            reapplyResolutionOnControlUnlocked("screen_on", keyguardLocked = false)
                            tryJump(source = "screen_on")
                        }
                    }
                    Intent.ACTION_SCREEN_OFF -> {
                        restoreResolutionOnControlLocked("screen_off")
                        ControlledLockWakeController.resetEpisode("screen_off")
                        armControlledLock("screen_off")
                    }
                }
            }
        }
    }

    /** 进程级安装（幂等）：注册接收器 + 启动轮询兜底。 */
    fun install(context: Context) {
        if (installed) return
        installed = true
        runCatching {
            ContextCompat.registerReceiver(
                context.applicationContext,
                receiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_USER_PRESENT)
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                },
                ContextCompat.RECEIVER_EXPORTED,
            )
            Log.i(TAG, "receiver registered (process lifetime): USER_PRESENT, SCREEN_ON, SCREEN_OFF, flags=EXPORTED")
        }.onFailure {
            Log.w(TAG, "receiver register failed", it)
        }
        startWakePoll(context.applicationContext)
    }

    /**
     * 判定并尝试跳回串流界面。全部触发面（广播 / MainActivity.onResume / 轮询）都汇到这里。
     */
    fun tryJump(source: String) {
        val enabled = Storage.appSettings.bundleState.value.autoJumpOnUnlock
        val sessionActive = AppRuntime.scrcpy?.isStarted() == true
        val streamForeground = StreamActivity.isForeground()
        val jump = shouldJump(enabled, sessionActive, streamForeground)
        val now = SystemClock.elapsedRealtime()
        val debounced = jump && now - lastJumpAttemptMs < JUMP_DEBOUNCE_MS
        Log.i(
            TAG,
            "trigger=$source enabled=$enabled sessionActive=$sessionActive " +
                "streamForeground=$streamForeground debounced=$debounced -> " +
                if (jump && !debounced) "jump" else "noop",
        )
        if (!jump || debounced) return
        lastJumpAttemptMs = now
        val context = runCatching { AppRuntime.context }.getOrNull() ?: return
        runCatching {
            context.startActivity(
                StreamActivity.createIntent(context).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                    )
                },
            )
            Log.i(TAG, "jump startActivity(StreamActivity) dispatched")
        }.onFailure {
            // BAL 可能静默拦截; 打开 App 时主界面 onResume 会再试一次
            Log.w(TAG, "jump startActivity failed", it)
        }
    }

    /** 屏幕可用性轮询兜底：广播全部被 ROM 吞掉时的最后防线。 */
    private fun startWakePoll(context: Context) {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val keyguardManager = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return
        pollScope.launch {
            var lastUsable = isScreenUsable(powerManager, keyguardManager)
            Log.i(TAG, "wake poll started (interval=${POLL_INTERVAL_MS}ms), initialUsable=$lastUsable")
            while (true) {
                delay(POLL_INTERVAL_MS)
                val usable = isScreenUsable(powerManager, keyguardManager)
                if (shouldTriggerOnWakeTransition(usable, lastUsable)) {
                    cancelControlledLock("poll_wake")
                    ControlledLockWakeController.onControlUnlocked("poll_wake")
                    reapplyResolutionOnControlUnlocked("poll_wake", keyguardLocked = false)
                    tryJump(source = "poll_wake")
                } else if (!usable && lastUsable) {
                    restoreResolutionOnControlLocked("screen_off_poll")
                    ControlledLockWakeController.resetEpisode("screen_off_poll")
                    armControlledLock("screen_off_poll")
                }
                lastUsable = usable
            }
        }
    }

    private fun isScreenUsable(powerManager: PowerManager, keyguardManager: KeyguardManager): Boolean =
        powerManager.isInteractive && !keyguardManager.isKeyguardLocked

    private fun keyguardManager(): KeyguardManager? =
        runCatching {
            AppRuntime.context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        }.getOrNull()
}
