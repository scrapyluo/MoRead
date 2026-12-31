package com.mozhi.reader.core.diag.trace

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.mozhi.reader.MainActivity
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.File
import kotlinx.coroutines.CancellationException

/** 加密文件在入队前已生成；Worker 只负责上传密文，不接触口令。 */
class TraceUploadWorker(
    appContext: Context,
    parameters: WorkerParameters
) : CoroutineWorker(appContext, parameters) {
    override suspend fun doWork(): Result {
        val path = inputData.getString(KEY_FILE_PATH) ?: return Result.failure(errorData("缺少加密文件"))
        val traceId = inputData.getString(KEY_TRACE_ID) ?: return Result.failure(errorData("缺少 traceId"))
        val conversationId = inputData.getLong(KEY_CONVERSATION_ID, -1L)
        val file = File(path)
        if (!file.isFile) return Result.failure(errorData("加密文件已不存在"))
        val entry = EntryPointAccessors.fromApplication(applicationContext, TraceWorkerEntryPoint::class.java)
        val client = entry.gitHubTraceClient()
        setForeground(foregroundInfo("正在准备上传", 0, indeterminate = true))
        var lastPhase = ""
        return try {
            val result = client.upload(file, traceId) { phase ->
                if (phase != lastPhase) {
                    lastPhase = phase
                    setForegroundAsync(foregroundInfo(phase, 0, indeterminate = true))
                }
            }
            if (conversationId > 0) {
                entry.traceStore().recordUpload(
                    conversationId = conversationId,
                    traceId = traceId,
                    record = TraceUploadRecord(
                        traceId = traceId,
                        path = result.path,
                        htmlUrl = result.htmlUrl,
                        uploadedAt = System.currentTimeMillis()
                    )
                )
            }
            file.delete()
            Result.success(
                workDataOf(
                    KEY_PATH to result.path,
                    KEY_HTML_URL to result.htmlUrl.orEmpty(),
                    KEY_COMMIT_SHA to result.commitSha.orEmpty()
                )
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Result.failure(errorData(error.message ?: "上传失败"))
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        foregroundInfo("正在准备上传", 0, indeterminate = true)

    private fun foregroundInfo(phase: String, progress: Int, indeterminate: Boolean): ForegroundInfo {
        ensureChannel()
        return ForegroundInfo(
            NOTIFICATION_ID,
            buildNotification(phase, progress, indeterminate),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
        )
    }

    private fun buildNotification(phase: String, progress: Int, indeterminate: Boolean): Notification {
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            0,
            Intent(applicationContext, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("墨知会话追踪")
            .setContentText(phase)
            .setContentIntent(pendingIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(100, progress.coerceIn(0, 100), indeterminate)
            .build()
    }

    private fun ensureChannel() {
        applicationContext.getSystemService(NotificationManager::class.java)
            ?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "会话追踪上传",
                    NotificationManager.IMPORTANCE_LOW
                ).apply { description = "加密会话追踪上传进度" }
            )
    }

    private fun errorData(message: String) = workDataOf(KEY_ERROR to message.take(1_000))

    companion object {
        const val KEY_FILE_PATH = "file_path"
        const val KEY_TRACE_ID = "trace_id"
        const val KEY_CONVERSATION_ID = "conversation_id"
        const val KEY_PATH = "remote_path"
        const val KEY_HTML_URL = "html_url"
        const val KEY_COMMIT_SHA = "commit_sha"
        const val KEY_ERROR = "error"
        private const val CHANNEL_ID = "trace_upload"
        private const val NOTIFICATION_ID = 4_420
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TraceWorkerEntryPoint {
    fun gitHubTraceClient(): GitHubTraceClient
    fun traceStore(): SessionTraceStore
}

object TraceUploadScheduler {
    fun enqueue(context: Context, encryptedFile: File, traceId: String, conversationId: Long) {
        val request = OneTimeWorkRequestBuilder<TraceUploadWorker>()
            .setInputData(
                workDataOf(
                    TraceUploadWorker.KEY_FILE_PATH to encryptedFile.absolutePath,
                    TraceUploadWorker.KEY_TRACE_ID to traceId,
                    TraceUploadWorker.KEY_CONVERSATION_ID to conversationId
                )
            )
            .addTag(traceId)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "trace-upload-$traceId",
            androidx.work.ExistingWorkPolicy.REPLACE,
            request
        )
    }
}
