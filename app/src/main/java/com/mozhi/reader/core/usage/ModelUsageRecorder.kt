package com.mozhi.reader.core.usage

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Pure record builder, kept separate from async IO so it is easy to unit test. */
object ModelUsageRecords {
    fun build(
        identity: ModelIdentity,
        context: ModelCallContext?,
        kind: String,
        effectiveModel: String,
        breakdown: UsageBreakdown?,
        meta: ResponseMeta,
        prompt: PromptSummary?,
        streaming: Boolean,
        durationMs: Long?,
        ttftMs: Long?,
        requestParamsJson: String?,
        usageMissing: Boolean,
        incomplete: Boolean,
        error: String?,
        createdAt: Long = System.currentTimeMillis(),
        callId: String = UUID.randomUUID().toString()
    ): ModelUsageRecord = ModelUsageRecord(
        createdAt = createdAt,
        callId = callId,
        conversationId = context?.conversationId,
        roundId = context?.roundId,
        correlationId = context?.correlationId,
        purpose = context?.purpose?.name,
        callSite = context?.callSite,
        role = identity.role,
        kind = kind,
        providerId = identity.providerId,
        providerName = identity.providerName,
        adapter = identity.adapter,
        apiKeyAlias = identity.apiKeyAlias,
        modelId = identity.modelId,
        modelName = effectiveModel.ifBlank { identity.modelName },
        responseModel = meta.responseModel,
        dialect = identity.dialect,
        inputTokens = breakdown?.inputTokens,
        outputTokens = breakdown?.outputTokens,
        cacheReadTokens = breakdown?.cacheReadTokens,
        cacheWriteTokens = breakdown?.cacheWriteTokens,
        cacheWriteShortTokens = breakdown?.cacheWriteShortTokens,
        cacheWriteLongTokens = breakdown?.cacheWriteLongTokens,
        reasoningTokens = breakdown?.reasoningTokens,
        totalTokens = breakdown?.totalTokens,
        rawUsageJson = breakdown?.rawUsageJson,
        promptPreview = prompt?.preview,
        systemPromptChars = prompt?.systemChars,
        userPromptChars = prompt?.userChars,
        streaming = streaming,
        durationMs = durationMs,
        ttftMs = ttftMs,
        finishReason = meta.finishReason,
        responseId = meta.responseId,
        requestId = meta.requestId,
        requestParamsJson = requestParamsJson,
        usageMissing = usageMissing || breakdown == null || !breakdown.hasUsage,
        incomplete = incomplete,
        error = error
    )

    fun describeError(error: Throwable): String {
        val name = error.javaClass.simpleName
        val message = error.message?.takeIf { it.isNotBlank() }
        return if (message == null) name else "$name：$message"
    }
}

/** Fire-and-forget writer for the usage ledger; never blocks the request or UI thread. */
@Singleton
class ModelUsageRecorder @Inject constructor(
    private val repository: ModelUsageRepository,
    private val settingsStore: ModelUsageSettingsStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun record(
        identity: ModelIdentity,
        context: ModelCallContext?,
        kind: String,
        effectiveModel: String,
        breakdown: UsageBreakdown?,
        meta: ResponseMeta,
        prompt: PromptSummary?,
        streaming: Boolean,
        durationMs: Long?,
        ttftMs: Long?,
        requestParamsJson: String?,
        usageMissing: Boolean = false,
        incomplete: Boolean = false,
        error: String? = null
    ) {
        if (!settingsStore.recordingEnabled) return
        val record = ModelUsageRecords.build(
            identity = identity,
            context = context,
            kind = kind,
            effectiveModel = effectiveModel,
            breakdown = breakdown,
            meta = meta,
            prompt = prompt,
            streaming = streaming,
            durationMs = durationMs,
            ttftMs = ttftMs,
            requestParamsJson = requestParamsJson,
            usageMissing = usageMissing,
            incomplete = incomplete,
            error = error
        )
        scope.launch { runCatching { repository.insert(record) } }
    }
}
