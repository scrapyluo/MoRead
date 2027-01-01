package com.mozhi.reader.ai.prompt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptTemplateTest {
    @Test fun interpolatesAndKeepsPlainText() {
        assertEquals("你好，阿翎！", PromptTemplate.render("你好，{{name}}！", mapOf("name" to "阿翎")))
        assertEquals("空", PromptTemplate.render("空{{missing}}", emptyMap()))
    }

    @Test fun supportsNestedConditionsAndElse() {
        val template = "A{{#if first}}1{{#if second}}2{{else}}3{{/if}}{{else}}4{{/if}}B"
        assertEquals("A12B", PromptTemplate.render(template, mapOf("first" to true, "second" to true)))
        assertEquals("A13B", PromptTemplate.render(template, mapOf("first" to true, "second" to false)))
        assertEquals("A4B", PromptTemplate.render(template, mapOf("first" to false, "second" to true)))
    }

    @Test fun stringConditionUsesNonBlank() {
        val template = "{{#if name}}有{{else}}无{{/if}}"
        assertEquals("有", PromptTemplate.render(template, mapOf("name" to "x")))
        assertEquals("无", PromptTemplate.render(template, mapOf("name" to "  ")))
        assertEquals("无", PromptTemplate.render(template, mapOf("name" to null)))
    }

    @Test fun standaloneBlockTagsDoNotLeaveBlankLines() {
        val template = "第一行\n{{#if ok}}\n第二行\n{{else}}\n第三行\n{{/if}}\n第四行"
        assertEquals("第一行\n第二行\n第四行", PromptTemplate.render(template, mapOf("ok" to true)))
        assertEquals("第一行\n第三行\n第四行", PromptTemplate.render(template, mapOf("ok" to false)))
    }

    @Test fun emptyStandaloneVariableLineIsCollapsed() {
        val template = "A\n\n{{block}}\n\nB"
        assertEquals("A\n\nB", PromptTemplate.render(template, mapOf("block" to "")))
        assertEquals("A\n\n内容\n\nB", PromptTemplate.render(template, mapOf("block" to "内容")))
    }

    @Test fun validationRejectsUnknownAndMissingRequiredVariables() {
        val spec = SystemPromptSpec(
            id = "test",
            group = PromptGroup.SELECTION,
            title = "test",
            description = "test",
            template = "{{required}} {{unknown}}",
            variables = listOf(PromptVariable("required", "必填", required = true))
        )
        val errors = PromptTemplate.validate("{{unknown}}", spec)
        assertTrue(errors.any { it.variable == "unknown" })
        assertTrue(errors.any { it.variable == "required" })
        assertTrue(PromptTemplate.validate("{{required}}", spec).isEmpty())
    }

    @Test fun validationRejectsMalformedTemplates() {
        val spec = SystemPromptSpec("test", PromptGroup.SELECTION, "test", "test")
        assertTrue(PromptTemplate.validate("{{#if a}}x", spec).any { it.message.contains("缺少") })
        assertTrue(PromptTemplate.validate("{{/if}}", spec).any { it.message.contains("没有对应") })
        assertTrue(PromptTemplate.validate("{{", spec).any { it.message.contains("没有对应") })
        assertTrue(PromptTemplate.validate("", spec).any { it.message.contains("不能为空") })
    }
}
