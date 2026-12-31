package com.mozhi.reader.core.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.mozhi.reader.MainActivity
import com.mozhi.reader.R
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 应用更新下载的前台服务：只管进程优先级、通知与完成提示，下载本身跑在
 * [AppUpdateRepository] 的应用级作用域里。
 *
 * 没有它，切到后台后系统会冻结缓存进程、断开网络：几十 MB 的安装包会卡到 OkHttp 读超时，
 * 进程被回收则整趟白下。前台服务让进程保持可联网，通知栏显示进度；下载完成时用户不在
 * 应用里，再发一条可直接点开系统安装器的通知，结束后自行退出。
 */
@AndroidEntryPoint
class AppUpdateDownloadService : Service() {

    @Inject lateinit var repository: AppUpdateRepository

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        ServiceCompat.startForeground(
            this,
            PROGRESS_NOTIFICATION_ID,
            buildProgress(repository.state.value),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
        acquireWakeLock()
        serviceScope.launch {
            repository.state.collect { state ->
                if (state.downloading) {
                    acquireWakeLock()
                    getSystemService(NotificationManager::class.java)
                        ?.notify(PROGRESS_NOTIFICATION_ID, buildProgress(state))
                } else {
                    finish(state)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        serviceScope.cancel()
        wakeLock?.takeIf { it.isHeld }?.runCatching { release() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * 下载结束：成功时发一条可点开安装器的完成通知（应用在前台时由界面立即拉起安装器并把它清掉，
     * 不在前台时留作用户回来点按的入口），随后退出前台。
     */
    private fun finish(state: AppUpdateState) {
        val apk = state.downloadedApk?.takeIf { it.isFile && state.error == null }
        if (apk != null) {
            getSystemService(NotificationManager::class.java)?.notify(
                DONE_NOTIFICATION_ID,
                buildDone(state.available?.tag, apk)
            )
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildProgress(state: AppUpdateState): Notification {
        val progress = state.downloadProgress
        val percent = progress?.let { (it.coerceIn(0f, 1f) * 100).toInt() }
        val text = percent?.let { getString(R.string.app_update_notification_progress, it) }
            ?: getString(R.string.app_update_notification_connecting)
        return NotificationCompat.Builder(this, PROGRESS_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.app_update_notification_downloading))
            .setContentText(text)
            .setProgress(100, percent ?: 0, percent == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openApp())
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun buildDone(tag: String?, apk: File): Notification {
        val text = if (tag.isNullOrBlank()) {
            getString(R.string.app_update_notification_done_text_generic)
        } else {
            getString(R.string.app_update_notification_done_text, tag)
        }
        return NotificationCompat.Builder(this, DONE_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(getString(R.string.app_update_notification_done_title))
            .setContentText(text)
            .setAutoCancel(true)
            .setSilent(true)
            .setContentIntent(installPendingIntent(apk))
            .build()
    }

    /** 通知点按直达系统安装器；未授予「安装未知应用」权限时改为打开授权页。 */
    private fun installPendingIntent(apk: File): PendingIntent {
        val intent = if (!packageManager.canRequestPackageInstalls()) {
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
        } else {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", apk)
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this,
        1,
        Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun acquireWakeLock() {
        val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "moread:update").also {
                it.setReferenceCounted(false)
                wakeLock = it
            }
        // 每次有进度就续期；下载长时间没有进展时锁自动过期。
        lock.acquire(WAKE_LOCK_TIMEOUT_MS)
    }

    private fun createChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(PROGRESS_CHANNEL,
            getString(R.string.app_update_notification_channel), NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(DONE_CHANNEL,
            getString(R.string.app_update_notification_channel_done), NotificationManager.IMPORTANCE_DEFAULT))
    }

    companion object {
        private const val PROGRESS_CHANNEL = "app_update_progress"
        private const val DONE_CHANNEL = "app_update_done"
        private const val PROGRESS_NOTIFICATION_ID = 4301
        private const val DONE_NOTIFICATION_ID = 4302
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60_000L

        /** 在用户点「下载并安装」的当口调用：应用在前台，满足 Android 14 起对启动前台服务的限制。 */
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, AppUpdateDownloadService::class.java))
        }

        /** 应用内自动拉起安装器时，把完成通知清掉，避免通知栏留一条已处理的旧消息。 */
        fun clearDoneNotification(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.cancel(DONE_NOTIFICATION_ID)
        }
    }
}
