package com.mozhi.reader.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class CompanionComposerDraftTest {
    @Test fun `empty draft receives the quote directly`() {
        assertEquals("〔原文 第1章〕「引文」", appendCompanionQuote("", "〔原文 第1章〕「引文」"))
        assertEquals("〔原文 第1章〕「引文」", appendCompanionQuote("   ", "〔原文 第1章〕「引文」"))
    }

    @Test fun `existing draft is preserved and quote is appended on a new line`() {
        assertEquals(
            "我想问的是\n〔原文 第1章〕「引文」",
            appendCompanionQuote("我想问的是", "〔原文 第1章〕「引文」")
        )
        assertEquals(
            "我想问的是\n〔原文 第1章〕「引文」",
            appendCompanionQuote("我想问的是\n", "〔原文 第1章〕「引文」")
        )
    }

    @Test fun `blank quote leaves draft unchanged`() {
        assertEquals("已有草稿", appendCompanionQuote("已有草稿", "  "))
    }
}
