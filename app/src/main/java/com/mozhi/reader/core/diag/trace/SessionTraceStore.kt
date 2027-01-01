package com.mozhi.reader.core.diag.trace

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * 会话级完整追踪仓库。与 ApiCallLogStore 的 200 条诊断日志完全分开：
 * 每个会话/捕获片段一个目录，每次调用一个子目录，正文不截断（仅设安全上限）。
 */
@Singleton
class SessionTraceStore @Inject constructor(
    @ApplicationContext context: Context,
    private val dataStore: DataStore<Preferences>
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val rootDir = File(context.filesDir, "diagnostics/traces")
    private val lock = Any()
    private val active = mutableMapOf<Long, ActiveTrace>()

    @Volatile
    var recordingEnabled: Boolean = false
        private set

    val enabled: Flow<Boolean> = dataStore.data
        .map { it[Keys.Enabled] ?: false }
        .distinctUntilChanged()

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    init {
        scope.launch {
            enabled.collect { value ->
                recordingEnabled = value
                if (!value) {
                    synchronized(lock) {
                        active.values.forEach { markSegmentComplete(it) }
                        active.clear()
                    }
                    bump()
                }
            }
        }
        scope.launch {
            runCatching { sanitizeStaleParts() }
            runCatching { prune() }
        }
    }

    suspend fun setEnabled(value: Boolean) {
        recordingEnabled = value
        dataStore.edit { it[Keys.Enabled] = value }
        synchronized(lock) {
            if (!value) {
                active.values.forEach { markSegmentComplete(it) }
            }
            // 无论开/关都结束当前片段：重新开启后从下一次调用开始新片段，避免不可解释的空洞。
            active.clear()
        }
        bump()
    }

    /** 拦截器入口。返回 null 表示未开启/无法创建，请求照常进行。 */
    fun startCall(
        context: ApiTraceContext,
        method: String,
        url: String,
        streaming: Boolean,
        requestBody: String?,
        requestBytes: Long,
        requestTruncated: Boolean,
        redactions: Int,
        startedAtNanos: Long
    ): TraceCallWriter? {
        if (!recordingEnabled) return null
        return runCatching {
            synchronized(lock) {
                val trace = active[context.conversationId] ?: createTrace(context.conversationId).also {
                    active[context.conversationId] = it
                }
                val startedAt = System.currentTimeMillis()
                val callDir = File(trace.dir, "calls/${startedAt}-${UUID.randomUUID().toString().take(8)}")
                callDir.mkdirs()
                val requestFile = if (requestBody != null) {
                    File(callDir, "request.json").apply { writeText(requestBody) }
                } else {
                    null
                }
                val model = requestBody?.let { body ->
                    runCatching {
                        val root = json.parseToJsonElement(body).jsonObject
                        (root["model"] as? JsonPrimitive)?.contentOrNull
                    }.getOrNull()
                }
                val meta = TraceCallMeta(
                    traceId = trace.segment.traceId,
                    conversationId = context.conversationId,
                    startedAt = startedAt,
                    purpose = context.purpose,
                    turnId = context.turnId,
                    roundId = context.roundId,
                    callSite = context.callSite,
                    modelRole = context.modelRole,
                    method = method,
                    url = url,
                    model = model,
                    streaming = streaming,
                    requestBytes = requestBytes,
                    requestTruncated = requestTruncated,
                    redactions = redactions,
                    requestFile = requestFile?.name
                )
                val writer = TraceCallWriter(
                    callDir = callDir,
                    initial = meta,
                    startedAtNanos = startedAtNanos,
                    streaming = streaming,
                    onChanged = ::bump
                )
                writer.writeMeta()
                bump()
                writer
            }
        }.getOrNull()
    }

    private fun createTrace(conversationId: Long): ActiveTrace {
        val startedAt = System.currentTimeMillis()
        val traceId = "tr_${startedAt}_${UUID.randomUUID().toString().take(8)}"
        val dir = File(rootDir, "$conversationId/$traceId").apply { mkdirs() }
        val segment = TraceSegment(traceId = traceId, conversationId = conversationId, startedAt = startedAt)
        File(dir, "trace.json").writeText(json.encodeToString(TraceSegment.serializer(), segment))
        return ActiveTrace(segment, dir)
    }

    private fun markSegmentComplete(trace: ActiveTrace) {
        runCatching {
            val complete = trace.segment.copy(captureComplete = true)
            File(trace.dir, "trace.json").writeText(json.encodeToString(TraceSegment.serializer(), complete))
        }
    }

    private fun bump() {
        _revision.value = _revision.value + 1
    }

    fun traceDir(conversationId: Long, traceId: String): File =
        File(rootDir, "$conversationId/$traceId")

    fun listSummaries(): List<TraceSummary> {
        val conversations = rootDir.listFiles { file -> file.isDirectory }.orEmpty()
        return conversations.flatMap { conversationDir ->
            conversationDir.listFiles { file -> file.isDirectory }.orEmpty().mapNotNull { traceDir ->
                summarize(conversationDir.name.toLongOrNull() ?: return@mapNotNull null, traceDir)
            }
        }.sortedByDescending { it.lastCallAt }
    }

    fun getSummary(conversationId: Long, traceId: String): TraceSummary? =
        summarize(conversationId, traceDir(conversationId, traceId))

    /** 只读 meta，供详情页先渲染列表；请求/响应正文由 [loadCallBody] 按需读取。 */
    fun listCalls(conversationId: Long, traceId: String): List<TraceCallEntry> {
        val callsDir = File(traceDir(conversationId, traceId), "calls")
        return callsDir.listFiles { file -> file.isDirectory }.orEmpty().mapNotNull { callDir ->
            val meta = runCatching {
                json.decodeFromString(TraceCallMeta.serializer(), File(callDir, "meta.json").readText())
            }.getOrNull() ?: return@mapNotNull null
            TraceCallEntry(callDir.name, meta)
        }.sortedBy { it.meta.startedAt }
    }

    fun loadCallBody(conversationId: Long, traceId: String, dirName: String): TraceCallBody {
        require(dirName == File(dirName).name) { "无效的调用目录" }
        val callDir = File(File(traceDir(conversationId, traceId), "calls"), dirName)
        val meta = runCatching {
            json.decodeFromString(TraceCallMeta.serializer(), File(callDir, "meta.json").readText())
        }.getOrNull()
        val requestName = meta?.requestFile ?: "request.json"
        val responseName = meta?.responseFile
            ?: listOf("response.sse", "response.json").firstOrNull { File(callDir, it).isFile }
        return TraceCallBody(
            requestText = readIfExists(File(callDir, requestName)),
            responseText = responseName?.let { readIfExists(File(callDir, it)) },
            responseFileName = responseName
        )
    }

    private fun readIfExists(file: File): String? =
        runCatching { file.takeIf(File::isFile)?.readText() }.getOrNull()

    private fun summarize(conversationId: Long, traceDir: File): TraceSummary? {
        val segment = runCatching {
            json.decodeFromString(TraceSegment.serializer(), File(traceDir, "trace.json").readText())
        }.getOrNull() ?: return null
        val upload = runCatching {
            json.decodeFromString(TraceUploadRecord.serializer(), File(traceDir, "upload.json").readText())
        }.getOrNull()
        val calls = File(traceDir, "calls").listFiles { file -> file.isDirectory }.orEmpty()
        val metas = calls.mapNotNull { dir ->
            runCatching {
                json.decodeFromString(TraceCallMeta.serializer(), File(dir, "meta.json").readText())
            }.getOrNull()
        }
        var usage = TraceUsageSummary()
        var missing = 0
        var incomplete = 0
        var redactions = 0
        var lastCallAt = segment.startedAt
        val purposes = mutableMapOf<TracePurpose, Int>()
        metas.forEach { meta ->
            val purpose = meta.displayPurpose()
            purposes[purpose] = (purposes[purpose] ?: 0) + 1
            redactions += meta.redactions
            if (!TraceUsageParser.hasUsage(meta.usage)) missing++ else usage = usage.plus(TraceUsageParser.summarize(meta.usage))
            if (meta.responseIncomplete) incomplete++
            lastCallAt = maxOf(lastCallAt, meta.startedAt)
        }
        val bytes = calls.sumOf { dir -> dir.listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() } }
        return TraceSummary(
            traceId = segment.traceId,
            conversationId = conversationId,
            startedAt = segment.startedAt,
            lastCallAt = lastCallAt,
            callCount = metas.size,
            bytes = bytes,
            purposes = purposes,
            usage = usage,
            usageMissingCalls = missing,
            incompleteCalls = incomplete,
            redactions = redactions,
            captureComplete = segment.captureComplete,
            uploadedPath = upload?.path,
            uploadedAt = upload?.uploadedAt
        )
    }

    fun recordUpload(conversationId: Long, traceId: String, record: TraceUploadRecord) {
        runCatching {
            File(traceDir(conversationId, traceId), "upload.json").writeText(
                json.encodeToString(TraceUploadRecord.serializer(), record)
            )
        }
        bump()
    }

    fun deleteTrace(conversationId: Long, traceId: String) {
        synchronized(lock) {
            if (active[conversationId]?.segment?.traceId == traceId) active.remove(conversationId)
        }
        runCatching { traceDir(conversationId, traceId).deleteRecursively() }
        bump()
    }

    fun deleteConversation(conversationId: Long) {
        synchronized(lock) { active.remove(conversationId) }
        runCatching { File(rootDir, conversationId.toString()).deleteRecursively() }
        bump()
    }

    fun deleteAll() {
        synchronized(lock) { active.clear() }
        runCatching { rootDir.deleteRecursively() }
        bump()
    }

    /** 进程被杀时留下的 response.part 可能没经过收尾清洗；启动时先抹掉疑似密钥。 */
    private fun sanitizeStaleParts() {
        val cutoff = System.currentTimeMillis() - 60_000
        rootDir.walkTopDown()
            .filter { it.isFile && it.name == "response.part" && it.lastModified() < cutoff }
            .forEach { file ->
            runCatching {
                val sanitized = TraceSanitizer.sanitize(file.readText())
                file.writeText(sanitized.text)
            }
        }
    }

    /** 默认保留 30 天 / 512 MB，按最旧片段开始清理；正在写入的片段不动。 */
    fun prune(now: Long = System.currentTimeMillis()) {
        val candidates = rootDir.listFiles { file -> file.isDirectory }.orEmpty().flatMap { conversationDir ->
            val conversationId = conversationDir.name.toLongOrNull() ?: return@flatMap emptyList()
            conversationDir.listFiles { file -> file.isDirectory }.orEmpty().mapNotNull { dir ->
                val segment = runCatching {
                    json.decodeFromString(TraceSegment.serializer(), File(dir, "trace.json").readText())
                }.getOrNull() ?: return@mapNotNull null
                val activeNow = synchronized(lock) {
                    active[conversationId]?.segment?.traceId == segment.traceId
                }
                if (activeNow) null else Triple(conversationId, segment, dir)
            }
        }.sortedBy { it.second.startedAt }
        var total = candidates.sumOf { it.third.walkTopDown().filter(File::isFile).sumOf(File::length) }
        candidates.forEach { (_, segment, dir) ->
            val old = now - segment.startedAt > MAX_AGE_MS
            if (old || total > MAX_BYTES) {
                val size = dir.walkTopDown().filter(File::isFile).sumOf(File::length)
                dir.deleteRecursively()
                total -= size
                dir.parentFile?.takeIf { it.listFiles().isNullOrEmpty() }?.delete()
            }
        }
    }

    private data class ActiveTrace(val segment: TraceSegment, val dir: File)

    private object Keys {
        val Enabled = booleanPreferencesKey("api_trace_enabled")
    }

    private companion object {
        const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
        const val MAX_BYTES = 512L * 1024 * 1024
    }
}
