package com.mozhi.reader.feature.reader

import com.mozhi.reader.core.dictionary.DictionaryDefinition
import com.mozhi.reader.core.dictionary.LocalDictionary
import org.junit.Assert.assertEquals
import org.junit.Test

class DictionarySelectionTest {
    private val first = LocalDictionary("a", "词典一", 0)
    private val second = LocalDictionary("b", "词典二", 0)
    private val third = LocalDictionary("c", "词典三", 0)
    private fun definition(id: String) = DictionaryDefinition(id, id, "<p>释义</p>")

    @Test fun explicitChoiceWinsOverDefaultAndDefinitions() {
        assertEquals("a", resolveDictionarySelection("a", listOf(definition("b")), listOf(first, second), "b"))
    }

    @Test fun disabledOrUnknownExplicitChoiceIsIgnored() {
        assertEquals("b", resolveDictionarySelection("gone", listOf(definition("b")), listOf(first, second), "b"))
    }

    @Test fun defaultDictionaryIsPreferredWhenItContainsTheWord() {
        assertEquals("b", resolveDictionarySelection(null, listOf(definition("a"), definition("b")), listOf(first, second, third), "b"))
    }

    @Test fun missingDefaultFallsBackToTheFirstDictionaryWithTheWord() {
        assertEquals("c", resolveDictionarySelection(null, listOf(definition("c")), listOf(first, second, third), "b"))
    }

    @Test fun disabledDefaultIsTreatedAsUnset() {
        // 停用的词典不会进入 available，等价于默认词典不存在。
        assertEquals("a", resolveDictionarySelection(null, listOf(definition("a"), definition("b")), listOf(first), "b"))
    }

    @Test fun defaultIsShownWhenNoDictionaryContainsTheWord() {
        assertEquals("b", resolveDictionarySelection(null, emptyList(), listOf(first, second), "b"))
        assertEquals("a", resolveDictionarySelection(null, emptyList(), listOf(first, second), null))
        assertEquals("a", resolveDictionarySelection(null, emptyList(), listOf(first, second), "gone"))
    }

    @Test fun noEnabledDictionarySelectsNothing() {
        assertEquals(null, resolveDictionarySelection(null, emptyList(), emptyList(), "b"))
    }
}
