package com.mozhi.reader.feature.reader

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.mozhi.reader.core.datastore.ReaderSettings
import com.mozhi.reader.core.dictionary.LocalDictionary
import com.mozhi.reader.ui.theme.MoReadTheme
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w411dp-h891dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DictionaryManagerVisualTest {
    @get:Rule val compose = createComposeRule()
    private val first = LocalDictionary("a", "古汉语", 0)
    private val second = LocalDictionary("b", "汉语", 0)

    private fun model(state: EnglishLearningState, defaultId: String?): EnglishLearningViewModel {
        val vm = mockk<EnglishLearningViewModel>(relaxed = true)
        every { vm.state } returns MutableStateFlow(state)
        every { vm.readerSettings } returns MutableStateFlow(ReaderSettings(defaultDictionaryId = defaultId))
        return vm
    }

    @Test fun defaultDictionaryIsChosenFromTheTopRowAndFromEachDictionarySection() {
        val vm = model(EnglishLearningState(dictionaries = listOf(first, second)), "b")
        compose.setContent { MoReadTheme { DictionaryManagerPage({}, vm) } }
        compose.onNodeWithText("查词时优先显示 · 当前：汉语", substring = true).assertIsDisplayed().performClick()
        compose.onNodeWithTag("choice-自动（首本可用词典）").assertIsDisplayed()
        compose.onNodeWithTag("choice-古汉语").performClick()
        verify(exactly = 1) { vm.setDefaultDictionary("a") }

        compose.onNodeWithText("设为默认词典").performClick()
        verify(exactly = 2) { vm.setDefaultDictionary("a") }
    }

    @Test fun renamingADictionaryUsesTheEnteredName() {
        val vm = model(EnglishLearningState(dictionaries = listOf(first)), null)
        compose.setContent { MoReadTheme { DictionaryManagerPage({}, vm) } }
        compose.onNodeWithText("重命名").performClick()
        compose.onNodeWithText("重命名词典").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("柯林斯高阶")
        compose.onNodeWithText("保存").performClick()
        verify { vm.renameDictionary("a", "柯林斯高阶") }
    }

    @Test fun defaultDictionaryDialogSupportsDictionariesWithTheSameTitle() {
        val duplicate = LocalDictionary("c", "古汉语", 0)
        val vm = model(EnglishLearningState(dictionaries = listOf(first, duplicate)), "a")
        compose.setContent { MoReadTheme { DictionaryManagerPage({}, vm) } }
        compose.onNodeWithText("查词时优先显示 · 当前：古汉语", substring = true).performClick()
        compose.onAllNodesWithTag("choice-古汉语").assertCountEquals(2)
        compose.onAllNodesWithTag("choice-古汉语")[1].performClick()
        verify { vm.setDefaultDictionary("c") }
    }
}
