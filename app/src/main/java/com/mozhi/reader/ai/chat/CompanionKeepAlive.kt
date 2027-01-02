package com.mozhi.reader.ai.chat

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.mozhi.reader.core.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 伴读后台保活：只在应用退到后台且仍有伴读生成进行时启动前台服务。
 *
 * 伴读生成挂在应用级作用域里，切后台/锁屏本身不会取消它；但锁屏后进入 Doze 会掐掉后台网络，
 * 省电策略会冻结进程，多步工具调用的长回复就可能卡到超时。前台服务让进程保持可联网，
 * 生成本身仍跑在应用级作用域里，这里只负责起停 [CompanionKeepAliveService]。
 *
 * 前台生成时不启动服务、不显示通知；回前台时停服务（生成继续），生成结束或切后台时服务自行退出。
 * 启动被系统拒绝（Android 12+ 后台启动限制、ROM 策略）时静默降级为无保活，不影响生成。
 */
@Singleton
class CompanionKeepAlive @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tracker: CompanionGenerationTracker,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val lock = Any()
    private var appInBackground = false
    private var serviceRequested = false

    init {
        scope.launch {
            tracker.observeAnyActive().collect { active ->
                if (active) {
                    // 正常不会在后台才开始生成；万一发生也尝试一次，失败静默降级。
                    if (synchronized(lock) { appInBackground }) startService()
                } else {
                    stopService()
                }
            }
        }
    }

    fun onAppBackgrounded() {
        val start = synchronized(lock) {
            appInBackground = true
            tracker.isAnyActive()
        }
        // 在 Activity onPause 的当口同步启动：界面仍算可见，满足 Android 12+ 对后台启动前台服务的限制。
        if (start) startService()
    }

    fun onAppForegrounded() {
        synchronized(lock) { appInBackground = false }
        stopService()
    }

    private fun startService() {
        synchronized(lock) {
            if (serviceRequested) return
            // 失败只是少了保活，不影响正在进行的生成；记一条日志便于排查。
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, CompanionKeepAliveService::class.java)
                )
                serviceRequested = true
            }.onFailure { Log.w(TAG, "startForegroundService failed", it) }
        }
    }

    private fun stopService() {
        synchronized(lock) {
            if (!serviceRequested) return
            serviceRequested = false
            runCatching { context.stopService(Intent(context, CompanionKeepAliveService::class.java)) }
        }
    }

    private companion object {
        const val TAG = "CompanionKeepAlive"
    }
}
