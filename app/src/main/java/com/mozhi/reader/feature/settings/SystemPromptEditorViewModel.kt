package com.mozhi.reader.feature.settings

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mozhi.reader.ai.prompt.PromptTemplate
import com.mozhi.reader.ai.prompt.SystemPromptCatalog
import com.mozhi.reader.ai.prompt.SystemPromptResolver
import com.mozhi.reader.core.datastore.SystemPromptStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SystemPromptEditorUiState(
    val loaded: Boolean = false,
    val invalid: Boolean = false,
    val savedTemplate: String = "",
    val isCustomized: Boolean = false,
    val saving: Boolean = false
)

sealed interface SystemPromptEditorEvent {
    data class Saved(val template: String) : SystemPromptEditorEvent
    data class Reset(val template: String) : SystemPromptEditorEvent
    data class Message(val text: String) : SystemPromptEditorEvent
}

@HiltViewModel
class SystemPromptEditorViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val store: SystemPromptStore,
    private val resolver: SystemPromptResolver
) : ViewModel() {
    val promptId: String = savedStateHandle.get<String>("promptId").orEmpty()
    val spec = SystemPromptCatalog.find(promptId)

    private val mutableState = MutableStateFlow(SystemPromptEditorUiState())
    val state = mutableState.asStateFlow()

    private val eventChannel = Channel<SystemPromptEditorEvent>(Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()

    init {
        viewModelScope.launch {
            store.overrides.collect { overrides ->
                val current = spec
                if (current == null) {
                    mutableState.update { it.copy(loaded = true, invalid = true) }
                    return@collect
                }
                val saved = if (current.editable) {
                    resolver.resolveTemplate(current.id, overrides[current.id])
                } else {
                    current.previewContent()
                }
                val customized = current.editable && overrides[current.id]
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && it != current.template.trim() }
                    ?.let { PromptTemplate.validate(it, current).isEmpty() } == true
                mutableState.update {
                    it.copy(loaded = true, invalid = false, savedTemplate = saved, isCustomized = customized)
                }
            }
        }
    }

    fun save(text: String) {
        val current = spec ?: return
        if (!current.editable) return
        val errors = PromptTemplate.validate(text, current)
        if (errors.isNotEmpty()) {
            viewModelScope.launch { eventChannel.send(SystemPromptEditorEvent.Message(errors.first().message)) }
            return
        }
        viewModelScope.launch {
            mutableState.update { it.copy(saving = true) }
            runCatching { store.save(current.id, text, current.template) }
                .onSuccess {
                    mutableState.update { it.copy(saving = false) }
                    eventChannel.send(SystemPromptEditorEvent.Saved(text.trim()))
                }
                .onFailure { error ->
                    mutableState.update { it.copy(saving = false) }
                    eventChannel.send(SystemPromptEditorEvent.Message(error.message.orEmpty()))
                }
        }
    }

    fun reset() {
        val current = spec ?: return
        if (!current.editable) return
        viewModelScope.launch {
            mutableState.update { it.copy(saving = true) }
            runCatching { store.reset(current.id) }
                .onSuccess {
                    mutableState.update { it.copy(saving = false) }
                    eventChannel.send(SystemPromptEditorEvent.Reset(current.template))
                }
                .onFailure { error ->
                    mutableState.update { it.copy(saving = false) }
                    eventChannel.send(SystemPromptEditorEvent.Message(error.message.orEmpty()))
                }
        }
    }
}
