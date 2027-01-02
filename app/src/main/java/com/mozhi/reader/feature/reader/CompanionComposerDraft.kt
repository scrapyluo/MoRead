package com.mozhi.reader.feature.reader

/** One immutable session value; old screen callbacks cannot edit the next persona's draft. */
internal data class CompanionComposerDraft(val personaId: Long?, val text: String = "") {
    fun edit(owner: Long?, text: String): CompanionComposerDraft =
        if (owner == personaId) copy(text = text) else this

    fun visibleTo(owner: Long?): String = text.takeIf { owner == personaId }.orEmpty()
}

/** 从阅读页选区带进来的引用追加到草稿末尾，不覆盖用户已经写的内容。 */
internal fun appendCompanionQuote(draft: String, quote: String): String {
    val cleanQuote = quote.trim()
    if (cleanQuote.isEmpty()) return draft
    return if (draft.isBlank()) cleanQuote else draft.trimEnd() + "\n" + cleanQuote
}
