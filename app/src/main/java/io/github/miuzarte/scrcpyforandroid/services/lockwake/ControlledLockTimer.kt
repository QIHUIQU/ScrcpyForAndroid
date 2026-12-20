package io.github.miuzarte.scrcpyforandroid.services.lockwake

/**
 * 控制端熄屏计时（纯逻辑，JVM-testable）：R17 B1「控制端锁屏 60s → 被控端 KEYCODE_SLEEP」。
 *
 * - 控制端熄屏 [onControlScreenOff] ⇒ 起计时（同一回合重复熄屏不延后）；
 * - 亮屏/解锁 [onControlAwake] 或会话结束 [onSessionEnded] ⇒ 取消；
 * - [takeDue] 到点且会话仍在 ⇒ true 并清零（重复调用恒 false：不重复发；会话不在时顺带取消：不误发）。
 */
class ControlledLockTimer(private val timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
    private var deadlineMs: Long? = null

    /** 控制端熄屏：起计时并返回 true；已在计时 ⇒ false（幂等，不延后）。 */
    @Synchronized
    fun onControlScreenOff(nowMs: Long): Boolean {
        if (deadlineMs != null) return false
        deadlineMs = nowMs + timeoutMs
        return true
    }

    @Synchronized
    fun onControlAwake() {
        deadlineMs = null
    }

    @Synchronized
    fun onSessionEnded() {
        deadlineMs = null
    }

    @Synchronized
    fun isArmed(): Boolean = deadlineMs != null

    @Synchronized
    fun takeDue(nowMs: Long, sessionActive: Boolean): Boolean {
        val deadline = deadlineMs ?: return false
        if (!sessionActive) {
            deadlineMs = null
            return false
        }
        if (nowMs < deadline) return false
        deadlineMs = null
        return true
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 60_000L
    }
}
