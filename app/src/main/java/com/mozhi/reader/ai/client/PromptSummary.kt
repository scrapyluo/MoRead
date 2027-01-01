package com.mozhi.reader.ai.client

import com.mozhi.reader.core.usage.PromptSummary

/** Metadata-only prompt summary: last user message preview (≤100 code points) plus char counts. */
object PromptSummarizer {
    const val PREVIEW_CODE_POINTS = 100

    fun fromMessages(messages: List<ChatMessage>): PromptSummary {
        val systemChars = messages.filter { it.role == ChatRole.SYSTEM }
            .sumOf { it.content.codePointCount(0, it.content.length) }
        val userMessages = messages.filter { it.role == ChatRole.USER }
        val userChars = userMessages.sumOf { it.content.codePointCount(0, it.content.length) }
        val lastUser = userMessages.lastOrNull { it.content.isNotBlank() }?.content
        return PromptSummary(
            preview = lastUser?.let { preview(it) },
            systemChars = systemChars,
            userChars = userChars
        )
    }

    fun fromTexts(texts: List<String>): PromptSummary {
        val first = texts.firstOrNull { it.isNotBlank() }
        return PromptSummary(
            preview = first?.let { preview(it) },
            systemChars = 0,
            userChars = texts.sumOf { it.codePointCount(0, it.length) }
        )
    }

    fun fromRerank(query: String, documents: List<String>): PromptSummary = PromptSummary(
        preview = query.takeIf { it.isNotBlank() }?.let { preview(it) },
        systemChars = 0,
        userChars = query.codePointCount(0, query.length) +
            documents.sumOf { it.codePointCount(0, it.length) }
    )

    /** Trimmed text truncated to 100 code points with an ellipsis when longer. */
    fun preview(text: String): String {
        val trimmed = text.trim()
        val count = trimmed.codePointCount(0, trimmed.length)
        if (count <= PREVIEW_CODE_POINTS) return trimmed
        val end = trimmed.offsetByCodePoints(0, PREVIEW_CODE_POINTS)
        return trimmed.substring(0, end) + "…"
    }
}
