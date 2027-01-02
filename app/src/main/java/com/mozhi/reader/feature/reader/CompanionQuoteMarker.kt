package com.mozhi.reader.feature.reader

import com.mozhi.reader.core.database.entity.BookTocEntryEntity

/**
 * 选区引用在目录树中的落点：优先当前章节关联的目录项；没有时沿用最近的前置目录项
 * （EPUB 常把一个逻辑章节拆成多个连续 spine 文档）。同一章节有多个目录项时，
 * 按目录锚点偏移选出选区起点所在的最细一级。
 */
internal fun selectCompanionQuoteTocEntry(
    entries: List<BookTocEntryEntity>,
    chapterIndex: Int,
    selectionOffset: Int,
    offsetOf: (BookTocEntryEntity) -> Int?
): BookTocEntryEntity? {
    val linked = entries.filter { it.chapterIndex == chapterIndex }
    if (linked.isEmpty()) {
        val previous = entries.mapNotNull { entry ->
            entry.chapterIndex?.takeIf { it <= chapterIndex }?.let { entry to it }
        }
        val nearest = previous.maxOfOrNull { it.second } ?: return null
        return previous.filter { it.second == nearest }
            .map { it.first }
            .maxWithOrNull(compareBy<BookTocEntryEntity> { it.depth }.thenBy { it.orderIndex })
    }
    val resolved = linked.mapNotNull { entry -> offsetOf(entry)?.let { entry to it } }
    if (resolved.isEmpty()) {
        return linked.maxWithOrNull(compareBy<BookTocEntryEntity> { it.depth }.thenBy { it.orderIndex })
    }
    val atOrBefore = resolved.filter { it.second <= selectionOffset }
    val pool = atOrBefore.ifEmpty { resolved }
    return pool.maxWithOrNull(
        compareBy<Pair<BookTocEntryEntity, Int>> { it.second }
            .thenBy { it.first.depth }
            .thenBy { it.first.orderIndex }
    )?.first
}

internal fun companionQuoteTocPath(
    entries: List<BookTocEntryEntity>,
    entry: BookTocEntryEntity
): List<String> {
    val byOrder = entries.associateBy { it.orderIndex }
    val titles = mutableListOf<String>()
    val seen = mutableSetOf<Int>()
    var current: BookTocEntryEntity? = entry
    while (current != null && seen.add(current.orderIndex)) {
        current.title.trim().takeIf { it.isNotEmpty() }?.let(titles::add)
        current = current.parentOrderIndex?.let(byOrder::get)
    }
    return titles.asReversed()
}

internal fun companionQuoteMarker(
    chapterNumber: Int,
    chapterTitle: String,
    tocPath: List<String>,
    selectedText: String
): String {
    val path = tocPath.map { it.trim() }.filter { it.isNotEmpty() }
    val title = chapterTitle.trim()
    val location = when {
        path.isEmpty() -> chapterLocationLabel(chapterNumber, title)
        path.any { it.hasExplicitChapterTitle() } -> path.joinToString(" › ")
        else -> "第${chapterNumber}章 " + path.joinToString(" › ")
    }
    return "〔原文 $location〕「${selectedText.trim()}」"
}

private fun chapterLocationLabel(chapterNumber: Int, title: String): String = when {
    title.isEmpty() -> "第${chapterNumber}章"
    title.hasExplicitChapterTitle() -> title
    else -> "第${chapterNumber}章 $title"
}
