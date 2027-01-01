package com.mozhi.reader.core.usage

import com.mozhi.reader.core.diag.trace.ApiTraceContext
import com.mozhi.reader.core.diag.trace.TracePurpose

/**
 * Per-call attribution for the usage ledger. Passed alongside (or derived from) the diagnostics
 * [ApiTraceContext]; unlike trace it does not require a conversation and is always recorded.
 */
data class ModelCallContext(
    val purpose: TracePurpose? = null,
    val callSite: String? = null,
    val conversationId: Long? = null,
    val roundId: String? = null,
    val correlationId: String? = null
) {
    companion object {
        fun fromTrace(trace: ApiTraceContext?): ModelCallContext? = trace?.let {
            ModelCallContext(
                purpose = it.purpose,
                callSite = it.callSite,
                conversationId = it.conversationId,
                roundId = it.roundId
            )
        }

        /** Explicit context wins; otherwise derive from the diagnostics trace context. */
        fun resolve(trace: ApiTraceContext?, explicit: ModelCallContext?): ModelCallContext? =
            explicit ?: fromTrace(trace)
    }
}

/** Provider/model identity captured when the client is constructed by AiClientFactory. */
data class ModelIdentity(
    val providerId: Long?,
    val providerName: String,
    val adapter: String,
    val apiKeyAlias: String?,
    val modelId: Long?,
    val modelName: String,
    val role: String?,
    val dialect: String
)
