package com.mozhi.reader.core.usage

/**
 * Metadata-only summary of the prompt sent to the model: the last user message truncated to
 * 100 code points plus character counts of the system and user messages. Never stores full text.
 */
data class PromptSummary(
    val preview: String?,
    val systemChars: Int?,
    val userChars: Int?
)
