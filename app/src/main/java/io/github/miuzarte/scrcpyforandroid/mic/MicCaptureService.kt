package io.github.miuzarte.scrcpyforandroid.mic

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.miuzarte.scrcpyforandroid.R
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Keeps the tablet microphone capture in a microphone-type foreground service so
 * Android 11+ does not mute [MicInjectorClient] when the tablet screen locks or
 * the app leaves the foreground while a remote session is active.
 */
class MicCaptureService : Service() {
    @Volatile
    private var foregroundStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("麦克风注入运行中")
            .setOngoing(true)
            .setSilent(true)
            .build()
        foregroundStarted = runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure { Log.w(TAG, "startForeground failed", it) }.isSuccess
        completeStart(foregroundStarted)
        if (!foregroundStarted) stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 服务已在运行时再次 start 不会走 onCreate，这里补一次回执。
        completeStart(foregroundStarted)
        return START_NOT_STICKY
    }

    private fun completeStart(ok: Boolean) {
        synchronized(startLock) {
            startResult = ok
            startLatch?.countDown()
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "麦克风注入", NotificationManager.IMPORTANCE_LOW),
        )
    }

    companion object {
        private const val TAG = "MicCaptureService"
        private const val CHANNEL_ID = "mic_capture"
        private const val NOTIFICATION_ID = 0x4d49

        private val startLock = Any()
        private var startLatch: CountDownLatch? = null
        @Volatile
        private var startResult = false

        /** 启动并等待 startForeground 真正成功；失败必须在开始 AudioRecord 前拒绝注入。 */
        fun start(context: Context): Boolean {
            val latch = CountDownLatch(1)
            synchronized(startLock) {
                startLatch = latch
                startResult = false
                try {
                    ContextCompat.startForegroundService(
                        context,
                        Intent(context, MicCaptureService::class.java),
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "start failed", e)
                    startLatch = null
                    return false
                }
            }
            val completed = runCatching { latch.await(2500, TimeUnit.MILLISECONDS) }
                .onFailure { Log.w(TAG, "start wait interrupted", it) }
                .getOrDefault(false)
            if (!completed) Log.w(TAG, "start timed out waiting for foreground")
            return completed && startResult
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, MicCaptureService::class.java)) }
                .onFailure { Log.w(TAG, "stop failed", it) }
        }
    }
}
