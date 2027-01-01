package com.mozhi.reader.feature.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.SavedStateHandle
import com.mozhi.reader.ai.prompt.PromptTemplates
import com.mozhi.reader.ai.prompt.SystemPromptCatalog
import com.mozhi.reader.ai.prompt.SystemPromptResolver
import com.mozhi.reader.core.datastore.SystemPromptStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SystemPromptViewModelsTest {
    private class MemoryPreferencesDataStore : DataStore<Preferences> {
        private val state = MutableStateFlow<Preferences>(emptyPreferences())
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val next = transform(state.value)
            state.value = next
            return next
        }
    }

    @Before fun setUp() { Dispatchers.setMain(UnconfinedTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test fun listResetsAllOverrides() = runTest {
        val store = SystemPromptStore(MemoryPreferencesDataStore())
        store.save("selection.system", "自定义")
        val viewModel = SystemPromptSettingsViewModel(store)
        val loaded = viewModel.state.first { it.loaded }
        assertEquals(mapOf("selection.system" to "自定义"), loaded.overrides)

        viewModel.resetAll()
        assertTrue(store.current().isEmpty())
    }

    @Test fun editorSavesResetsAndRejectsInvalidTemplate() = runTest {
        val store = SystemPromptStore(MemoryPreferencesDataStore())
        val resolver = SystemPromptResolver(store)
        val viewModel = SystemPromptEditorViewModel(
            SavedStateHandle(mapOf("promptId" to "selection.system")),
            store,
            resolver
        )
        assertEquals(SystemPromptCatalog.defaultTemplate("selection.system"), viewModel.state.value.savedTemplate)

        viewModel.save("自定义：{{bookTitle}}")
        assertEquals("自定义：{{bookTitle}}", store.current()["selection.system"])
        assertEquals("自定义：{{bookTitle}}", viewModel.state.value.savedTemplate)
        assertTrue(viewModel.state.value.isCustomized)

        viewModel.save("自定义 {{unknown}}")
        assertEquals("自定义：{{bookTitle}}", store.current()["selection.system"])

        viewModel.reset()
        assertTrue(store.current().isEmpty())
        assertFalse(viewModel.state.value.isCustomized)
        assertEquals(SystemPromptCatalog.defaultTemplate("selection.system"), viewModel.state.value.savedTemplate)
    }

    @Test fun editorRejectsUnknownPromptId() = runTest {
        val store = SystemPromptStore(MemoryPreferencesDataStore())
        val viewModel = SystemPromptEditorViewModel(
            SavedStateHandle(mapOf("promptId" to "missing.prompt")),
            store,
            SystemPromptResolver(store)
        )
        assertTrue(viewModel.state.value.loaded)
        assertTrue(viewModel.state.value.invalid)
    }

    @Test fun readOnlyPromptIsNotEditable() = runTest {
        val store = SystemPromptStore(MemoryPreferencesDataStore())
        val viewModel = SystemPromptEditorViewModel(
            SavedStateHandle(mapOf("promptId" to "companion.genUi")),
            store,
            SystemPromptResolver(store)
        )
        assertFalse(SystemPromptCatalog.require("companion.genUi").editable)
        assertTrue(viewModel.state.value.savedTemplate.isNotBlank())
    }
}
