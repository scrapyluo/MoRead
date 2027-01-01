package com.mozhi.reader.ai.prompt.catalog

import com.mozhi.reader.ai.agent.ToolDescriptions
import com.mozhi.reader.ai.genui.GenUiCapabilities
import com.mozhi.reader.ai.genui.GenUiPrompt
import com.mozhi.reader.ai.prompt.PromptGroup
import com.mozhi.reader.ai.prompt.PromptKind
import com.mozhi.reader.ai.prompt.SystemPromptSpec
import com.mozhi.reader.core.datastore.GenUiLevel

object ReadOnlyPromptCatalog {
    val entries: List<SystemPromptSpec> = listOf(
        SystemPromptSpec(
            id = "companion.genUi",
            group = PromptGroup.READ_ONLY,
            title = "互动回答规范（GenUI）",
            description = "伴读开启互动回答时，程序根据组件目录、示例和能力开关生成的界面 DSL 规范。",
            kind = PromptKind.READ_ONLY,
            readOnlyContent = {
                GenUiPrompt.section(
                    GenUiCapabilities(
                        level = GenUiLevel.ACTIVE,
                        freeStyle = true,
                        book = true,
                        characters = true,
                        image = true,
                        voice = true,
                        library = true,
                        web = true,
                        appBlock = true
                    )
                ).orEmpty()
            },
            notes = "由 GenUiCatalog 与 GenUiPromptExamples 自动生成，随版本更新；此处仅供查看。"
        )
    ) + ToolDescriptions.entries.map { tool ->
        SystemPromptSpec(
            id = "tool.${tool.name}",
            group = PromptGroup.READ_ONLY,
            title = "工具：${tool.name}",
            description = "模型可调用的工具说明；由工具定义提供，此处只读展示。",
            kind = PromptKind.READ_ONLY,
            readOnlyContent = { tool.description },
            notes = "工具说明决定模型何时以及如何调用工具；当前仅查看，不支持在此修改。"
        )
    }
}
