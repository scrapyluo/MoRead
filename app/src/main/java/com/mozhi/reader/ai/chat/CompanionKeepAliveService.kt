package com.mozhi.reader.ai.chat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.mozhi.reader.MainActivity
import com.mozhi.reader.R
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 伴读后台保活的前台服务：只管进程优先级、联网与 CPU 不休眠，生成本身仍跑在应用级作用域里。
 *
 * 由 [CompanionKeepAlive] 在应用切到后台且仍有伴读生成时启动；所有生成结束后自行退出。
 * 熄屏时持有带超时、定期续期的 partial WakeLock，生成卡死也不会一直耗电。
 * 通知只做状态展示，不提供「停止」：残段保存逻辑在界面层，直接取消 job 会丢掉半条回复。
 */
@AndroidEntryPoint
class CompanionKeepAliveService : Service() {

    @Inject lateinit var tracker: CompanionGenerationTracker

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
        acquireWakeLock()
        Log.i(TAG, "started")
        serviceScope.launch {
            tracker.observeAnyActive().collect { active ->
                if (active) {
                    acquireWakeLock()
                    getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification())
                } else {
                    ServiceCompat.stopForeground(this@CompanionKeepAliveService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        // 生成没有进度事件可续期，靠定时续期保证长时间多步工具调用期间锁不过期。
        serviceScope.launch {
            while (true) {
                delay(WAKE_LOCK_RENEW_MS)
                acquireWakeLock()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        Log.i(TAG, "stopped")
        serviceScope.cancel()
        wakeLock?.takeIf { it.isHeld }?.runCatching { release() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(getString(R.string.companion_notification_title))
            .setContentText(getString(R.string.companion_notification_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openApp())
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun acquireWakeLock() {
        val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "moread:companion").also {
                it.setReferenceCounted(false)
                wakeLock = it
            }
        lock.acquire(WAKE_LOCK_TIMEOUT_MS)
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.companion_notification_channel),
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    private companion object {
        const val TAG = "CompanionKeepAlive"
        const val CHANNEL_ID = "companion_generating"
        const val NOTIFICATION_ID = 4108
        const val WAKE_LOCK_TIMEOUT_MS = 10 * 60_000L
        const val WAKE_LOCK_RENEW_MS = 5 * 60_000L
    }
}
