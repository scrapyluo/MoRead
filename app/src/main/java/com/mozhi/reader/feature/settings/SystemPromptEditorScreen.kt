package com.mozhi.reader.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mozhi.reader.R
import com.mozhi.reader.ai.prompt.PromptKind
import com.mozhi.reader.ai.prompt.PromptTemplate
import com.mozhi.reader.ai.prompt.PromptTemplates
import com.mozhi.reader.ai.prompt.PromptVariable
import com.mozhi.reader.ai.prompt.SystemPromptSpec
import com.mozhi.reader.ui.components.MoReadRowDivider
import com.mozhi.reader.ui.components.MoReadSecondaryPage
import com.mozhi.reader.ui.components.MoReadSection
import kotlinx.coroutines.launch

@Composable
fun SystemPromptEditorScreen(
    onBack: () -> Unit,
    viewModel: SystemPromptEditorViewModel = hiltViewModel()
) {
    val spec = viewModel.spec
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    val savedMessage = stringResource(R.string.system_prompt_saved)
    val restoredMessage = stringResource(R.string.system_prompt_restored)
    val copiedMessage = stringResource(R.string.system_prompt_copied)
    val saveFailedMessage = stringResource(R.string.system_prompt_save_failed)
    val fallbackTitle = stringResource(R.string.system_prompt_editor_fallback_title)
    val notFoundMessage = stringResource(R.string.system_prompt_not_found)

    var draft by remember(spec?.id) { mutableStateOf(TextFieldValue("")) }
    var baseline by remember(spec?.id) { mutableStateOf("") }
    var initialized by remember(spec?.id) { mutableStateOf(false) }
    var showDiscard by remember { mutableStateOf(false) }
    var showReset by remember { mutableStateOf(false) }
    var showPreview by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel, savedMessage, restoredMessage, saveFailedMessage) {
        viewModel.events.collect { event ->
            when (event) {
                is SystemPromptEditorEvent.Saved -> {
                    baseline = event.template
                    draft = TextFieldValue(event.template)
                    snackbar.showSnackbar(savedMessage)
                }
                is SystemPromptEditorEvent.Reset -> {
                    baseline = event.template
                    draft = TextFieldValue(event.template)
                    snackbar.showSnackbar(restoredMessage)
                }
                is SystemPromptEditorEvent.Message -> snackbar.showSnackbar(event.text.ifBlank { saveFailedMessage })
            }
        }
    }
    LaunchedEffect(state.loaded, state.savedTemplate, spec?.id) {
        if (state.loaded && !initialized && spec != null) {
            draft = TextFieldValue(state.savedTemplate)
            baseline = state.savedTemplate
            initialized = true
        }
    }

    if (spec == null) {
        MoReadSecondaryPage(title = fallbackTitle, onBack = onBack) {
            item {
                Text(
                    notFoundMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    val editable = spec.editable
    val dirty = editable && initialized && draft.text.trim() != baseline.trim()
    val errors = remember(draft.text, spec) {
        if (editable) PromptTemplate.validate(draft.text, spec) else emptyList()
    }
    val previewText = remember(draft.text, spec, state.savedTemplate) {
        if (!editable) {
            spec.previewContent()
        } else {
            runCatching {
                PromptTemplates(mapOf(spec.id to draft.text)).render(spec.id, spec.sampleValues)
            }.getOrElse { draft.text }
        }
    }
    val handleBack: () -> Unit = { if (dirty) showDiscard = true else onBack() }
    BackHandler(enabled = dirty) { showDiscard = true }

    fun insertVariable(variable: PromptVariable) {
        val text = draft.text
        val start = minOf(draft.selection.start, draft.selection.end).coerceIn(0, text.length)
        val end = maxOf(draft.selection.start, draft.selection.end).coerceIn(0, text.length)
        val token = "{{${variable.name}}}"
        draft = TextFieldValue(
            text = text.replaceRange(start, end, token),
            selection = TextRange(start + token.length)
        )
    }

    Box(Modifier.fillMaxSize()) {
        MoReadSecondaryPage(
            title = spec.title,
            onBack = handleBack,
            modifier = Modifier.imePadding(),
            actions = {
                IconButton(onClick = { showPreview = true }, enabled = state.loaded) {
                    Icon(Icons.Outlined.Visibility, contentDescription = stringResource(R.string.system_prompt_preview_desc))
                }
                if (editable) {
                    IconButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(draft.text))
                            scope.launch { snackbar.showSnackbar(copiedMessage) }
                        },
                        enabled = state.loaded
                    ) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = stringResource(R.string.system_prompt_copy_desc))
                    }
                }
            },
            bottomBar = if (editable) {
                {
                    EditorBottomBar(
                        saving = state.saving,
                        dirty = dirty,
                        valid = errors.isEmpty(),
                        onReset = { showReset = true },
                        onSave = { viewModel.save(draft.text) }
                    )
                }
            } else {
                null
            }
        ) {
            if (!state.loaded || (editable && !initialized)) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                return@MoReadSecondaryPage
            }
            item { PromptHeader(spec, state.isCustomized) }
            if (!editable) {
                item {
                    MoReadSection(
                        title = stringResource(R.string.system_prompt_current_content),
                        footer = stringResource(R.string.system_prompt_generated_footer)
                    ) {
                        SelectionContainer {
                            Text(
                                text = state.savedTemplate,
                                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 20.sp),
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                }
            } else {
                item {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        label = { Text(stringResource(R.string.system_prompt_template_label)) },
                        supportingText = {
                            Text(
                                if (errors.isEmpty()) {
                                    stringResource(
                                        R.string.system_prompt_char_count,
                                        draft.text.length,
                                        PromptTemplate.MAX_TEMPLATE_CHARS
                                    )
                                } else {
                                    errors.first().message
                                }
                            )
                        },
                        isError = errors.isNotEmpty(),
                        minLines = 12,
                        maxLines = 18,
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, lineHeight = 22.sp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (spec.variables.isNotEmpty()) {
                    item {
                        MoReadSection(
                            title = stringResource(R.string.system_prompt_variables_title),
                            footer = stringResource(R.string.system_prompt_variables_footer)
                        ) {
                            spec.variables.forEachIndexed { index, variable ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { insertVariable(variable) }
                                        .padding(horizontal = 14.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(
                                        text = "{{${variable.name}}}",
                                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    if (variable.required) {
                                        Spacer(Modifier.size(6.dp))
                                        PromptBadge(
                                            stringResource(R.string.system_prompt_required),
                                            MaterialTheme.colorScheme.errorContainer,
                                            MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    Spacer(Modifier.size(10.dp))
                                    Text(
                                        text = variable.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                if (index != spec.variables.lastIndex) MoReadRowDivider()
                            }
                        }
                    }
                }
                if (spec.fixedSuffix.isNotBlank()) {
                    item {
                        MoReadSection(
                            title = stringResource(R.string.system_prompt_fixed_title),
                            footer = stringResource(R.string.system_prompt_fixed_footer)
                        ) {
                            SelectionContainer {
                                Text(
                                    text = spec.fixedSuffix,
                                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 20.sp),
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(20.dp))
    }

    if (showDiscard) {
        AlertDialog(
            onDismissRequest = { showDiscard = false },
            title = { Text(stringResource(R.string.system_prompt_discard_title)) },
            text = { Text(stringResource(R.string.system_prompt_discard_text)) },
            confirmButton = {
                TextButton(onClick = {
                    showDiscard = false
                    onBack()
                }) { Text(stringResource(R.string.system_prompt_discard_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showDiscard = false }) {
                    Text(stringResource(R.string.system_prompt_continue_editing))
                }
            }
        )
    }
    if (showReset) {
        AlertDialog(
            onDismissRequest = { showReset = false },
            title = { Text(stringResource(R.string.system_prompt_reset_title)) },
            text = { Text(stringResource(R.string.system_prompt_reset_text)) },
            confirmButton = {
                TextButton(onClick = {
                    showReset = false
                    viewModel.reset()
                }) { Text(stringResource(R.string.system_prompt_reset_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showReset = false }) {
                    Text(stringResource(R.string.system_prompts_cancel))
                }
            }
        )
    }
    if (showPreview) {
        AlertDialog(
            onDismissRequest = { showPreview = false },
            title = { Text(stringResource(R.string.system_prompt_preview_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(R.string.system_prompt_preview_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        SelectionContainer {
                            Text(
                                text = previewText,
                                style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 20.sp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPreview = false }) {
                    Text(stringResource(R.string.system_prompt_close))
                }
            }
        )
    }
}

@Composable
private fun PromptHeader(spec: SystemPromptSpec, customized: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            PromptBadge(
                spec.group.title,
                MaterialTheme.colorScheme.secondaryContainer,
                MaterialTheme.colorScheme.onSecondaryContainer
            )
            if (customized) {
                PromptBadge(
                    stringResource(R.string.system_prompts_badge_customized),
                    MaterialTheme.colorScheme.primaryContainer,
                    MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            when (spec.kind) {
                PromptKind.ADVANCED -> PromptBadge(
                    stringResource(R.string.system_prompts_badge_advanced),
                    MaterialTheme.colorScheme.tertiaryContainer,
                    MaterialTheme.colorScheme.onTertiaryContainer
                )
                PromptKind.READ_ONLY -> PromptBadge(
                    stringResource(R.string.system_prompts_badge_readonly),
                    MaterialTheme.colorScheme.surfaceVariant,
                    MaterialTheme.colorScheme.onSurfaceVariant
                )
                PromptKind.EDITABLE -> Unit
            }
        }
        Text(spec.description, style = MaterialTheme.typography.bodyMedium)
        if (!spec.notes.isNullOrBlank()) {
            Text(
                spec.notes,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (spec.kind == PromptKind.ADVANCED) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.errorContainer
            ) {
                Text(
                    stringResource(R.string.system_prompt_advanced_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
        Text(
            stringResource(R.string.system_prompt_effect_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun EditorBottomBar(
    saving: Boolean,
    dirty: Boolean,
    valid: Boolean,
    onReset: () -> Unit,
    onSave: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .navigationBarsPadding(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedButton(
            onClick = onReset,
            enabled = !saving,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.heightIn(min = 52.dp)
        ) { Text(stringResource(R.string.system_prompt_restore_default)) }
        Button(
            onClick = onSave,
            enabled = !saving && dirty && valid,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.weight(1f).heightIn(min = 52.dp)
        ) {
            Text(stringResource(if (saving) R.string.system_prompt_saving else R.string.system_prompt_save))
        }
    }
}
