package com.mozhi.reader.core.diag.trace

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** 调用在会话中的角色。用于桌面端按用途拆分成本，而不是把 planner/摘要和主回答混在一起。 */
@Serializable
enum class TracePurpose(val wire: String, val label: String) {
    @SerialName("main_answer")
    MAIN_ANSWER("main_answer", "主模型回答"),

    @SerialName("tool_planner")
    TOOL_PLANNER("tool_planner", "工具规划"),

    @SerialName("rerank")
    RERANK("rerank", "重排"),

    @SerialName("embedding")
    EMBEDDING("embedding", "嵌入"),

    @SerialName("rolling_summary")
    ROLLING_SUMMARY("rolling_summary", "滚动摘要"),

    @SerialName("memory_consolidation")
    MEMORY_CONSOLIDATION("memory_consolidation", "记忆固化"),

    @SerialName("reply_suggestion")
    REPLY_SUGGESTION("reply_suggestion", "回复建议"),

    @SerialName("selection_translate")
    SELECTION_TRANSLATE("selection_translate", "划词翻译"),

    @SerialName("selection_ask")
    SELECTION_ASK("selection_ask", "划词提问"),

    @SerialName("selection_analyze")
    SELECTION_ANALYZE("selection_analyze", "划词解析"),

    @SerialName("paragraph_translation")
    PARAGRAPH_TRANSLATION("paragraph_translation", "本段对照"),

    @SerialName("other")
    OTHER("other", "其他"),

    /** 主模型在回答阶段自己发起了工具调用（不是最终回答）。 */
    @SerialName("main_tool_round")
    MAIN_TOOL_ROUND("main_tool_round", "主模型工具轮");

    companion object {
        fun fromWire(value: String?): TracePurpose =
            entries.firstOrNull { it.wire == value } ?: OTHER
    }
}

/**
 * 由调用入口显式提供，随 Request.tag 传给拦截器。没有这个标签的请求不会进入会话追踪，
 * 避免后台并发请求被按时间误归属。
 */
data class ApiTraceContext(
    val conversationId: Long,
    val purpose: TracePurpose,
    val turnId: String? = null,
    val roundId: String? = null,
    val callSite: String? = null,
    val modelRole: String? = null
)

/** OkHttp Request 的追踪标签；不参与网络传输，也不会被写进请求体。 */
class ApiTraceRequestTag(val context: ApiTraceContext)

/**
 * Trace context for a nested call (embedding/rerank) made while executing a tool round: own
 * purpose and call site, while keeping the parent conversation/turn/round for attribution.
 */
fun ApiTraceContext.forSubCall(purpose: TracePurpose, callSite: String): ApiTraceContext =
    copy(purpose = purpose, callSite = callSite)

@Serializable
data class TraceSegment(
    val schemaVersion: Int = 1,
    val traceId: String,
    val conversationId: Long,
    val startedAt: Long,
    val captureComplete: Boolean = false
)

@Serializable
data class TraceCallMeta(
    val traceId: String,
    val conversationId: Long,
    val startedAt: Long,
    val purpose: TracePurpose,
    val turnId: String? = null,
    val roundId: String? = null,
    val callSite: String? = null,
    val modelRole: String? = null,
    val method: String,
    val url: String,
    val model: String? = null,
    val status: Int = 0,
    val streaming: Boolean = false,
    val finishedAt: Long? = null,
    val durationMs: Long? = null,
    val ttftMs: Long? = null,
    val requestBytes: Long = 0,
    val responseBytes: Long = 0,
    val requestTruncated: Boolean = false,
    val responseTruncated: Boolean = false,
    val responseIncomplete: Boolean = false,
    val error: String? = null,
    val finishReason: String? = null,
    val responseId: String? = null,
    /** 中转/Provider 的响应追踪头（只允许 x-request-id 等白名单）。 */
    val providerRequestId: String? = null,
    /** 响应里的原始 usage 对象，保留 cached/reasoning/cache read/write 等字段。 */
    val usage: JsonObject? = null,
    val usageMissing: Boolean = true,
    val redactions: Int = 0,
    val requestFile: String? = null,
    val responseFile: String? = null
)

private val TOOL_CALL_FINISH_REASONS = setOf("tool_calls", "tool_use", "function_call")
private val CHAT_PURPOSES = setOf(
    TracePurpose.MAIN_ANSWER,
    TracePurpose.MAIN_TOOL_ROUND,
    TracePurpose.TOOL_PLANNER
)

/**
 * Effective purpose for display and summaries. Older trace files recorded every main-model
 * round as [TracePurpose.MAIN_ANSWER] (including tool rounds) and nested rerank/embedding calls
 * inherited their parent round's purpose (main or planner); fall back to response/URL hints.
 */
fun TraceCallMeta.displayPurpose(): TracePurpose = when {
    purpose == TracePurpose.MAIN_ANSWER && finishReason in TOOL_CALL_FINISH_REASONS ->
        TracePurpose.MAIN_TOOL_ROUND
    purpose in CHAT_PURPOSES && url.contains("rerank", ignoreCase = true) -> TracePurpose.RERANK
    purpose in CHAT_PURPOSES && url.contains("embed", ignoreCase = true) -> TracePurpose.EMBEDDING
    else -> purpose
}

/** 详情页列表项：目录名用于按需读取请求/响应正文。 */
data class TraceCallEntry(
    val dirName: String,
    val meta: TraceCallMeta
)

/** 详情页展开时读取的完整正文；null 表示该文件不存在。 */
data class TraceCallBody(
    val requestText: String?,
    val responseText: String?,
    val responseFileName: String?
)

/** 从原始 usage 中提取的展示字段；null 表示该调用/该字段缺失，不做猜测。 */
@Serializable
data class TraceUsageSummary(
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val cachedTokens: Long? = null,
    val cacheCreationTokens: Long? = null,
    val reasoningTokens: Long? = null
) {
    fun plus(other: TraceUsageSummary): TraceUsageSummary = TraceUsageSummary(
        inputTokens = sum(inputTokens, other.inputTokens),
        outputTokens = sum(outputTokens, other.outputTokens),
        cachedTokens = sum(cachedTokens, other.cachedTokens),
        cacheCreationTokens = sum(cacheCreationTokens, other.cacheCreationTokens),
        reasoningTokens = sum(reasoningTokens, other.reasoningTokens)
    )

    private fun sum(a: Long?, b: Long?): Long? = when {
        a == null -> b
        b == null -> a
        else -> a + b
    }
}

/** 会话列表用的轻量摘要，不包含请求/响应正文。 */
data class TraceSummary(
    val traceId: String,
    val conversationId: Long,
    val startedAt: Long,
    val lastCallAt: Long,
    val callCount: Int,
    val bytes: Long,
    val purposes: Map<TracePurpose, Int>,
    val usage: TraceUsageSummary,
    val usageMissingCalls: Int,
    val incompleteCalls: Int,
    val redactions: Int,
    val captureComplete: Boolean,
    val uploadedPath: String? = null,
    val uploadedAt: Long? = null
)

@Serializable
data class TraceUploadRecord(
    val traceId: String,
    val path: String,
    val htmlUrl: String? = null,
    val uploadedAt: Long
)

@Serializable
data class TraceConversationInfo(
    val id: Long,
    val title: String,
    val type: String,
    val bookId: Long? = null,
    val personaId: Long? = null,
    val createdAt: Long? = null,
    val updatedAt: Long? = null
)

@Serializable
data class TraceMessageIndex(
    val id: Long,
    val role: String,
    val createdAt: Long,
    val clientRoundId: String? = null,
    val contentLength: Int,
    val toolNames: List<String> = emptyList()
)

@Serializable
data class TraceCallIndex(
    val index: Int,
    val startedAt: Long,
    val purpose: TracePurpose,
    val status: Int,
    val streaming: Boolean,
    val durationMs: Long? = null,
    val ttftMs: Long? = null,
    val model: String? = null,
    val messageCount: Int? = null,
    val toolCount: Int? = null,
    val requestBytes: Long = 0,
    val responseBytes: Long = 0,
    val requestTruncated: Boolean = false,
    val responseTruncated: Boolean = false,
    val responseIncomplete: Boolean = false,
    val finishReason: String? = null,
    val providerRequestId: String? = null,
    val usage: TraceUsageSummary = TraceUsageSummary(),
    val usageMissing: Boolean = true,
    val redactions: Int = 0,
    val requestFile: String? = null,
    val responseFile: String? = null,
    val error: String? = null
)

@Serializable
data class TraceManifest(
    val schemaVersion: Int = 1,
    val traceId: String,
    val appVersion: String,
    val generatedAt: Long,
    val captureStartedAt: Long,
    val captureComplete: Boolean,
    val conversation: TraceConversationInfo,
    val callCount: Int,
    val purposeCounts: Map<String, Int>,
    val usage: TraceUsageSummary,
    val usageMissingCalls: Int,
    val incompleteCalls: Int,
    val truncatedCalls: Int,
    val redactions: Int,
    val calls: List<TraceCallIndex>,
    val messages: List<TraceMessageIndex>
)

@Serializable
data class TraceIndex(
    val schemaVersion: Int = 1,
    val traceId: String,
    val calls: List<TraceCallIndex>
)
