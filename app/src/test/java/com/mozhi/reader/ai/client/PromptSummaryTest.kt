package com.mozhi.reader.ai.client

import com.mozhi.reader.core.usage.ModelCallContext
import com.mozhi.reader.core.usage.ModelIdentity
import com.mozhi.reader.core.usage.ModelUsageKind
import com.mozhi.reader.core.usage.ModelUsageRecords
import com.mozhi.reader.core.usage.PromptSummary
import com.mozhi.reader.core.usage.ResponseMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptSummaryTest {
    @Test fun previewUsesLastUserMessageWithoutSystemPrompt() {
        val system = "将用户提供的英语书籍段落翻译成自然、准确的简体中文。"
        val lastUser = "  Not untwist—slack they may be—these last strands of man  "
        val messages = listOf(
            ChatMessage(ChatRole.SYSTEM, system),
            ChatMessage(ChatRole.USER, "第一问"),
            ChatMessage(ChatRole.ASSISTANT, "回答"),
            ChatMessage(ChatRole.USER, lastUser)
        )
        val summary = PromptSummarizer.fromMessages(messages)
        assertEquals("Not untwist—slack they may be—these last strands of man", summary.preview)
        assertEquals(system.codePointCount(0, system.length), summary.systemChars)
        assertEquals("第一问".length + lastUser.length, summary.userChars)
    }

    @Test fun previewTruncatesAtOneHundredCodePoints() {
        val long = "字".repeat(150)
        val preview = PromptSummarizer.preview(long)
        assertEquals(101, preview.length)
        assertTrue(preview.endsWith("…"))
        assertEquals(100, preview.removeSuffix("…").length)

        val emoji = "😀".repeat(120)
        val emojiPreview = PromptSummarizer.preview(emoji)
        assertEquals(100, emojiPreview.removeSuffix("…").codePointCount(0, emojiPreview.removeSuffix("…").length))
    }

    @Test fun rerankAndEmbeddingSummaries() {
        val rerank = PromptSummarizer.fromRerank("主角是谁", listOf("甲", "乙乙"))
        assertEquals("主角是谁", rerank.preview)
        assertEquals(0, rerank.systemChars)
        assertEquals(4 + 1 + 2, rerank.userChars)

        val embedding = PromptSummarizer.fromTexts(listOf("第一段文本", "第二段"))
        assertEquals("第一段文本", embedding.preview)
        assertEquals(5 + 3, embedding.userChars)
    }

    @Test fun recordBuilderMarksMissingUsageAndCopiesIdentity() {
        val identity = ModelIdentity(
            providerId = 7,
            providerName = "中转",
            adapter = "CUSTOM",
            apiKeyAlias = "provider-1",
            modelId = 3,
            modelName = "claude-haiku-5-5",
            role = "COMPANION_TOOLS",
            dialect = "CLAUDE"
        )
        val record = ModelUsageRecords.build(
            identity = identity,
            context = ModelCallContext(callSite = "AgentLoop.planner", conversationId = 5, roundId = "round-1"),
            kind = ModelUsageKind.CHAT,
            effectiveModel = "claude-haiku-5-5",
            breakdown = null,
            meta = ResponseMeta(responseModel = "claude-haiku-5-5", responseId = "msg_1"),
            prompt = PromptSummary("问题", 10, 2),
            streaming = true,
            durationMs = 1200,
            ttftMs = 300,
            requestParamsJson = null,
            usageMissing = false,
            incomplete = true,
            error = null,
            createdAt = 1000,
            callId = "call-1"
        )
        assertTrue(record.usageMissing)
        assertTrue(record.incomplete)
        assertEquals(7L, record.providerId)
        assertEquals(3L, record.modelId)
        assertEquals("round-1", record.roundId)
        assertEquals(5L, record.conversationId)
        assertEquals("msg_1", record.responseId)
        assertNull(record.inputTokens)
    }
}
