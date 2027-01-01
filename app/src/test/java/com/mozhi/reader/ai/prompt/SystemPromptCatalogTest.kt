package com.mozhi.reader.ai.prompt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemPromptCatalogTest {
    @Test fun idsAreUniqueAndGroupsArePresent() {
        val ids = SystemPromptCatalog.all.map { it.id }
        assertEquals(ids.size, ids.distinct().size)
        assertTrue(SystemPromptCatalog.all.isNotEmpty())
        PromptGroup.entries.forEach { group ->
            assertTrue("分组 ${group.title} 没有提示词", SystemPromptCatalog.all.any { it.group == group })
        }
    }

    @Test fun defaultTemplatesAreValidAndRenderWithSampleValues() {
        SystemPromptCatalog.all.forEach { spec ->
            if (spec.kind != PromptKind.READ_ONLY) {
                val errors = PromptTemplate.validate(spec.template, spec)
                assertTrue("${spec.id}: $errors", errors.isEmpty())
                val rendered = PromptTemplates.DEFAULT.render(spec.id, spec.sampleValues)
                assertFalse("${spec.id} 渲染后仍有占位符", rendered.contains("{{"))
                assertTrue("${spec.id} 渲染为空", rendered.isNotBlank())
            } else {
                assertTrue("${spec.id} 只读内容为空", spec.previewContent().isNotBlank())
            }
        }
    }

    @Test fun requiredVariablesArePresentInDefaultTemplate() {
        SystemPromptCatalog.all.filter { it.editable }.forEach { spec ->
            val used = PromptTemplate.referencedVariables(spec.template)
            spec.variables.filter { it.required }.forEach { variable ->
                assertTrue("${spec.id} 缺少必填变量 ${variable.name}", variable.name in used)
            }
        }
    }

    @Test fun fixedSuffixIsReadOnlyAndAppended() {
        val spec = SystemPromptCatalog.require("companion.replySuggestion")
        assertTrue(spec.fixedSuffix.isNotBlank())
        val rendered = PromptTemplates.DEFAULT.render(spec.id, spec.sampleValues)
        assertTrue(rendered.endsWith(spec.fixedSuffix))
    }

    @Test fun readOnlyToolsAreListed() {
        assertNotNull(SystemPromptCatalog.find("tool.search_book"))
        assertEquals(PromptKind.READ_ONLY, SystemPromptCatalog.require("tool.search_book").kind)
        assertNotNull(SystemPromptCatalog.find("companion.genUi"))
    }
}
