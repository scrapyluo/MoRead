package com.mozhi.reader.ai.prompt

import com.mozhi.reader.ai.prompt.catalog.AnnotationPromptCatalog
import com.mozhi.reader.ai.prompt.catalog.CompanionPromptCatalog
import com.mozhi.reader.ai.prompt.catalog.KnowledgePromptCatalog
import com.mozhi.reader.ai.prompt.catalog.MediaPromptCatalog
import com.mozhi.reader.ai.prompt.catalog.ReadOnlyPromptCatalog
import com.mozhi.reader.ai.prompt.catalog.SelectionPromptCatalog

enum class PromptGroup(val title: String) {
    COMPANION("伴读对话"),
    LIBRARY("书库伴读"),
    SELECTION("选区与翻译"),
    ANNOTATION("主动段评"),
    KNOWLEDGE("知识整理与人物"),
    MEDIA("有声书与音色"),
    IMAGE("生图与封面"),
    IMPORT("导入与文本处理"),
    STAGE("演出"),
    READ_ONLY("只读生成型")
}

enum class PromptKind {
    /** 普通可编辑提示词。 */
    EDITABLE,

    /** 输出结构敏感（多为 JSON），编辑页显示警告。 */
    ADVANCED,

    /** 由程序生成，只读预览。 */
    READ_ONLY
}

data class PromptVariable(
    val name: String,
    val description: String,
    val required: Boolean = false,
    val sample: Any? = null
)

data class SystemPromptSpec(
    val id: String,
    val group: PromptGroup,
    val title: String,
    val description: String,
    val template: String = "",
    val variables: List<PromptVariable> = emptyList(),
    val kind: PromptKind = PromptKind.EDITABLE,
    /** 只读输出契约；渲染后自动附加，编辑器只展示不编辑。 */
    val fixedSuffix: String = "",
    val sampleValues: Map<String, Any?> = emptyMap(),
    val notes: String? = null,
    /** 只读生成型提示词的动态内容来源；与 template 二选一。 */
    val readOnlyContent: (() -> String)? = null
) {
    val editable: Boolean get() = kind != PromptKind.READ_ONLY

    /** 只读查看器显示的内容；可编辑条目返回默认模板。 */
    fun previewContent(): String = readOnlyContent?.invoke() ?: template
}

object SystemPromptCatalog {
    val all: List<SystemPromptSpec> by lazy {
        CompanionPromptCatalog.entries +
            listOf(CompanionPromptCatalog.library) +
            SelectionPromptCatalog.entries +
            AnnotationPromptCatalog.entries +
            KnowledgePromptCatalog.entries +
            MediaPromptCatalog.entries +
            ReadOnlyPromptCatalog.entries
    }

    private val byId: Map<String, SystemPromptSpec> by lazy { all.associateBy { it.id } }

    fun find(id: String): SystemPromptSpec? = byId[id]

    fun require(id: String): SystemPromptSpec =
        byId[id] ?: error("未知系统提示词：$id")

    fun defaultTemplate(id: String): String = require(id).template

    fun editableEntries(): List<SystemPromptSpec> = all.filter { it.editable }

    fun groupsInOrder(): List<PromptGroup> = PromptGroup.entries.filter { group ->
        all.any { it.group == group }
    }
}
