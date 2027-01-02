package com.mozhi.reader.feature.reader

import com.mozhi.reader.core.database.entity.BookTocEntryEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class CompanionQuoteMarkerTest {
    @Test fun `toc path follows parent chain from root to leaf`() {
        val entries = listOf(
            toc(order = 0, title = "第一卷 风起", depth = 0, chapterIndex = null),
            toc(order = 1, title = "第三章 初遇", depth = 1, parent = 0, chapterIndex = null),
            toc(order = 2, title = "第二节 夜谈", depth = 2, parent = 1, chapterIndex = 4)
        )
        val selected = selectCompanionQuoteTocEntry(entries, chapterIndex = 4, selectionOffset = 0) { 0 }
        assertEquals(listOf("第一卷 风起", "第三章 初遇", "第二节 夜谈"),
            companionQuoteTocPath(entries, selected!!))
    }

    @Test fun `finest toc entry before selection offset wins`() {
        val entries = listOf(
            toc(order = 0, title = "第三章 初遇", depth = 0, chapterIndex = 4),
            toc(order = 1, title = "第一节 晨", depth = 1, parent = 0, chapterIndex = 4, href = "c.xhtml#s1"),
            toc(order = 2, title = "第二节 夜", depth = 1, parent = 0, chapterIndex = 4, href = "c.xhtml#s2")
        )
        val offsets = mapOf(0 to 0, 1 to 100, 2 to 300)
        val first = selectCompanionQuoteTocEntry(entries, 4, 150) { offsets[it.orderIndex] }
        val second = selectCompanionQuoteTocEntry(entries, 4, 350) { offsets[it.orderIndex] }
        assertEquals(1, first?.orderIndex)
        assertEquals(2, second?.orderIndex)
    }

    @Test fun `marker uses toc path and omits duplicate chapter number`() {
        assertEquals(
            "〔原文 第一卷 风起 › 第三章 初遇 › 第二节 夜谈〕「原文摘录」",
            companionQuoteMarker(
                chapterNumber = 12,
                chapterTitle = "第二节 夜谈",
                tocPath = listOf("第一卷 风起", "第三章 初遇", "第二节 夜谈"),
                selectedText = " 原文摘录 "
            )
        )
    }

    @Test fun `marker falls back to chapter title and adds number only when missing`() {
        assertEquals(
            "〔原文 第1章 序章〕「引文」",
            companionQuoteMarker(1, "序章", emptyList(), "引文")
        )
        assertEquals(
            "〔原文 第3章 开端〕「引文」",
            companionQuoteMarker(3, "第3章 开端", emptyList(), "引文")
        )
        assertEquals(
            "〔原文 第12章 初遇 › 夜谈〕「引文」",
            companionQuoteMarker(12, "夜谈", listOf("初遇", "夜谈"), "引文")
        )
    }

    @Test fun `chapter without toc falls back to nearest previous toc entry`() {
        val entries = listOf(
            toc(order = 0, title = "第三章 初遇", depth = 0, chapterIndex = 2)
        )
        val selected = selectCompanionQuoteTocEntry(entries, chapterIndex = 3, selectionOffset = 0) { 0 }
        assertEquals(0, selected?.orderIndex)
    }

    private fun toc(
        order: Int,
        title: String,
        depth: Int,
        parent: Int? = null,
        chapterIndex: Int? = null,
        href: String = "c.xhtml"
    ) = BookTocEntryEntity(
        id = order + 1L,
        bookId = 1L,
        orderIndex = order,
        title = title,
        href = href,
        depth = depth,
        parentOrderIndex = parent,
        chapterIndex = chapterIndex,
        hasChildren = false
    )
}
