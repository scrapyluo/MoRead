package com.mozhi.reader.ai.prompt

/** The three selection actions of M1; ASK opens the panel with an empty input instead of firing. */
enum class SelectionAiAction(val label: String) {
    TRANSLATE("翻译"),
    ANALYZE("解析"),
    ASK("提问")
}

/**
 * Prompt templates for selection actions. Kept together so tone and format rules stay consistent;
 * the context window is assembled by the caller (selection + surrounding paragraph slice).
 */
object SelectionPrompts {
    val PROMPT_IDS = listOf(
        "selection.system", "selection.translate", "selection.analyze", "selection.ask"
    )

    fun system(
        bookTitle: String,
        chapterTitle: String,
        prompts: PromptTemplates = PromptTemplates.DEFAULT
    ): String = prompts.render(
        "selection.system",
        mapOf("bookTitle" to bookTitle, "chapterTitle" to chapterTitle)
    )

    fun firstMessage(
        action: SelectionAiAction,
        selection: String,
        context: String,
        prompts: PromptTemplates = PromptTemplates.DEFAULT
    ): String {
        val hasContext = context.isNotBlank() && context != selection
        val id = when (action) {
            SelectionAiAction.TRANSLATE -> "selection.translate"
            SelectionAiAction.ANALYZE -> "selection.analyze"
            SelectionAiAction.ASK -> "selection.ask"
        }
        return prompts.render(
            id,
            mapOf(
                "selection" to selection,
                "hasContext" to hasContext,
                "context" to context
            )
        )
    }
}
