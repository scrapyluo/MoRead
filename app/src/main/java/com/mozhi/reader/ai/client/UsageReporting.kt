package com.mozhi.reader.ai.client

import com.mozhi.reader.core.usage.ModelCallContext
import com.mozhi.reader.core.usage.ModelIdentity
import com.mozhi.reader.core.usage.ModelUsageKind
import com.mozhi.reader.core.usage.ModelUsageRecorder
import com.mozhi.reader.core.usage.ModelUsageRecords
import com.mozhi.reader.core.usage.PromptSummary
import com.mozhi.reader.core.usage.ResponseMeta
import com.mozhi.reader.core.usage.UsageBreakdown
import com.mozhi.reader.core.usage.UsageBreakdownParser
import com.mozhi.reader.core.usage.UsageEnvelope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Headers

internal fun requestIdOf(headers: Headers): String? =
    headers["x-request-id"] ?: headers["request-id"] ?: headers["openai-request-id"]

/** The model actually sent on the wire: `extraJson.body.model` overrides the configured name. */
internal fun effectiveModelOf(options: ChatOptions, configured: String): String =
    (options.extraBody?.get("model") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        ?: configured

internal fun requestParamsJson(options: ChatOptions, streaming: Boolean): String =
    buildJsonObject {
        put("stream", streaming)
        options.temperature?.let { put("temperature", it) }
        options.maxTokens?.let { put("max_tokens", it) }
        options.topP?.let { put("top_p", it) }
        options.reasoning?.let { put("reasoning", it.wire) }
        options.cacheTtl?.let { put("cache_ttl", it.wire) }
        options.claudeThinkingMode?.let { put("thinking_mode", it.wire) }
    }.toString()

/** Collects response model/id/finish reason/request id across SSE events and headers. */
internal class ResponseMetaAccumulator {
    private var model: String? = null
    private var id: String? = null
    private var finish: String? = null
    private var request: String? = null

    fun accept(event: ParsedUsageEvent?) {
        event ?: return
        event.responseModel?.let { model = it }
        event.responseId?.let { id = it }
        event.finishReason?.let { finish = it }
    }

    fun acceptHeaders(headers: Headers) {
        if (request == null) request = requestIdOf(headers)
    }

    fun snapshot(): ResponseMeta = ResponseMeta(model, id, finish, request)
}

internal data class ParsedResponseBody(
    val breakdown: UsageBreakdown?,
    val meta: ResponseMeta
)

/** Parses usage + response identity from a non-streaming JSON response body. */
internal fun parseUsageResponse(
    body: String,
    dialect: ApiDialect,
    headers: Headers? = null
): ParsedResponseBody {
    val root = runCatching { AiJson.parseToJsonElement(body) as? JsonObject }.getOrNull()
    val usageJson = root?.let(UsageEnvelope::usage)
    return ParsedResponseBody(
        breakdown = usageJson?.let {
            UsageBreakdownParser.parse(it, inclusiveInput = dialect != ApiDialect.CLAUDE)
        },
        meta = ResponseMeta(
            responseModel = root?.let(UsageEnvelope::responseModel),
            responseId = root?.let(UsageEnvelope::responseId),
            finishReason = root?.let(UsageEnvelope::finishReason),
            requestId = headers?.let(::requestIdOf)
        )
    )
}

/** Records one completed non-streaming call (chat / embedding / rerank). */
internal fun recordCompletedCall(
    recorder: ModelUsageRecorder?,
    identity: ModelIdentity?,
    context: ModelCallContext?,
    kind: String,
    effectiveModel: String,
    breakdown: UsageBreakdown?,
    meta: ResponseMeta,
    prompt: PromptSummary?,
    durationMs: Long?,
    requestParamsJson: String?
) {
    if (recorder == null || identity == null) return
    recorder.record(
        identity = identity,
        context = context,
        kind = kind,
        effectiveModel = effectiveModel,
        breakdown = breakdown,
        meta = meta,
        prompt = prompt,
        streaming = false,
        durationMs = durationMs,
        ttftMs = null,
        requestParamsJson = requestParamsJson,
        usageMissing = breakdown?.hasUsage != true
    )
}

/**
 * Passes a streaming chat flow through unchanged while accumulating usage deltas, first-content
 * latency and response meta, then writes exactly one ledger row on completion, error or cancel.
 */
internal fun Flow<ChatDelta>.reportingUsage(
    recorder: ModelUsageRecorder?,
    identity: ModelIdentity?,
    context: ModelCallContext?,
    messages: List<ChatMessage>,
    effectiveModel: String,
    requestParamsJson: String?,
    meta: ResponseMetaAccumulator,
    startedAtNanos: Long
): Flow<ChatDelta> {
    if (recorder == null || identity == null) return this
    return flow {
        var breakdown: UsageBreakdown? = null
        var firstContentNanos: Long? = null
        var failure: Throwable? = null
        var completed = false
        try {
            collect { delta ->
                when (delta) {
                    is ChatDelta.Usage ->
                        breakdown = (breakdown ?: UsageBreakdown.Empty).merge(delta.breakdown)
                    is ChatDelta.Text, is ChatDelta.Reasoning -> if (firstContentNanos == null) {
                        firstContentNanos = System.nanoTime()
                    }
                    else -> Unit
                }
                emit(delta)
            }
            completed = true
        } catch (t: Throwable) {
            failure = t
            throw t
        } finally {
            val endNanos = System.nanoTime()
            val snapshot = meta.snapshot()
            val gotResponse = breakdown?.hasUsage == true ||
                snapshot.responseId != null || snapshot.finishReason != null || snapshot.responseModel != null
            val cancelled = failure is CancellationException
            // Request failed before any response (network/4xx/5xx): nothing billed, skip.
            if (gotResponse || completed || cancelled) {
                recorder.record(
                    identity = identity,
                    context = context,
                    kind = ModelUsageKind.CHAT,
                    effectiveModel = effectiveModel,
                    breakdown = breakdown,
                    meta = snapshot,
                    prompt = PromptSummarizer.fromMessages(messages),
                    streaming = true,
                    durationMs = (endNanos - startedAtNanos) / 1_000_000,
                    ttftMs = firstContentNanos?.let { (it - startedAtNanos) / 1_000_000 },
                    requestParamsJson = requestParamsJson,
                    usageMissing = breakdown?.hasUsage != true,
                    incomplete = failure != null,
                    error = failure?.let { ModelUsageRecords.describeError(it) }
                )
            }
        }
    }
}
