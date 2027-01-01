package com.mozhi.reader.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Summarize
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Theaters
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mozhi.reader.R
import com.mozhi.reader.ai.prompt.PromptGroup
import com.mozhi.reader.ai.prompt.PromptKind
import com.mozhi.reader.ai.prompt.PromptTemplate
import com.mozhi.reader.ai.prompt.SystemPromptCatalog
import com.mozhi.reader.ai.prompt.SystemPromptSpec
import com.mozhi.reader.ui.components.MoReadRow
import com.mozhi.reader.ui.components.MoReadRowDivider
import com.mozhi.reader.ui.components.MoReadSecondaryPage
import com.mozhi.reader.ui.components.MoReadSection
import com.mozhi.reader.ui.components.MoReadTextField

@Composable
fun SystemPromptSettingsScreen(
    onBack: () -> Unit,
    onOpenPrompt: (String) -> Unit,
    onOpenGlobalPresets: () -> Unit,
    onOpenAnnotationPrompts: () -> Unit,
    viewModel: SystemPromptSettingsViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var query by rememberSaveable { mutableStateOf("") }
    var confirmResetAll by remember { mutableStateOf(false) }
    val resetAllDone = stringResource(R.string.system_prompts_reset_all_done)
    val resetAllFailed = stringResource(R.string.system_prompts_reset_all_failed)
    LaunchedEffect(viewModel, resetAllDone, resetAllFailed) {
        viewModel.events.collect { event ->
            snackbar.showSnackbar(if (event.success) resetAllDone else event.message ?: resetAllFailed)
        }
    }

    Box(Modifier.fillMaxSize()) {
        MoReadSecondaryPage(title = stringResource(R.string.system_prompts_title), onBack = onBack) {
            if (!state.loaded) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                return@MoReadSecondaryPage
            }
            item {
                Text(
                    stringResource(R.string.system_prompts_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
            item {
                MoReadTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = stringResource(R.string.system_prompts_search_label),
                    placeholder = stringResource(R.string.system_prompts_search_placeholder),
                    leadingIcon = Icons.Outlined.Search,
                    singleLine = true
                )
            }
            item {
                MoReadSection(
                    title = stringResource(R.string.system_prompts_attached_title),
                    icon = Icons.Outlined.Tune,
                    footer = stringResource(R.string.system_prompts_attached_footer)
                ) {
                    MoReadRow(
                        title = stringResource(R.string.system_prompts_global_presets),
                        subtitle = stringResource(R.string.system_prompts_global_presets_summary),
                        onClick = onOpenGlobalPresets
                    )
                    MoReadRowDivider()
                    MoReadRow(
                        title = stringResource(R.string.system_prompts_annotation_presets),
                        subtitle = stringResource(R.string.system_prompts_annotation_presets_summary),
                        onClick = onOpenAnnotationPrompts
                    )
                }
            }
            if (state.overrides.isNotEmpty()) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { confirmResetAll = true }) {
                            Text(stringResource(R.string.system_prompts_reset_all))
                        }
                    }
                }
            }
            val filtered = SystemPromptCatalog.all.filter { spec ->
                query.isBlank() || listOf(spec.title, spec.description, spec.group.title, spec.id)
                    .any { it.contains(query.trim(), ignoreCase = true) }
            }
            val groups = PromptGroup.entries.filter { group -> filtered.any { it.group == group } }
            if (groups.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.system_prompts_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp)
                    )
                }
            }
            groups.forEach { group ->
                val entries = filtered.filter { it.group == group }
                item(key = "group-${group.name}") {
                    MoReadSection(title = group.title, icon = group.icon()) {
                        entries.forEachIndexed { index, spec ->
                            val customized = isCustomized(spec, state.overrides[spec.id])
                            SystemPromptRow(spec, customized) { onOpenPrompt(spec.id) }
                            if (index != entries.lastIndex) MoReadRowDivider()
                        }
                    }
                }
            }
            item { Text("", modifier = Modifier.padding(PaddingValues(bottom = 8.dp))) }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(20.dp))
    }

    if (confirmResetAll) {
        AlertDialog(
            onDismissRequest = { confirmResetAll = false },
            title = { Text(stringResource(R.string.system_prompts_reset_all_title)) },
            text = { Text(stringResource(R.string.system_prompts_reset_all_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmResetAll = false
                    viewModel.resetAll()
                }) { Text(stringResource(R.string.system_prompts_reset_all)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetAll = false }) {
                    Text(stringResource(R.string.system_prompts_cancel))
                }
            }
        )
    }
}

private fun isCustomized(spec: SystemPromptSpec, override: String?): Boolean {
    if (!spec.editable) return false
    val clean = override?.trim().orEmpty()
    return clean.isNotEmpty() && clean != spec.template.trim() && PromptTemplate.validate(clean, spec).isEmpty()
}

@Composable
private fun SystemPromptRow(spec: SystemPromptSpec, customized: Boolean, onClick: () -> Unit) {
    MoReadRow(
        title = spec.title,
        subtitle = spec.description,
        onClick = onClick,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (customized) PromptBadge(
                    stringResource(R.string.system_prompts_badge_customized),
                    MaterialTheme.colorScheme.primaryContainer,
                    MaterialTheme.colorScheme.onPrimaryContainer
                )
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
                Icon(
                    Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    )
}

@Composable
internal fun PromptBadge(text: String, container: Color, content: Color) {
    Surface(shape = RoundedCornerShape(6.dp), color = container) {
        Text(
            text = text,
            color = content,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

private fun PromptGroup.icon(): ImageVector = when (this) {
    PromptGroup.COMPANION -> Icons.Outlined.AutoAwesome
    PromptGroup.LIBRARY -> Icons.AutoMirrored.Outlined.MenuBook
    PromptGroup.SELECTION -> Icons.Outlined.TextFields
    PromptGroup.ANNOTATION -> Icons.Outlined.EditNote
    PromptGroup.KNOWLEDGE -> Icons.Outlined.Summarize
    PromptGroup.MEDIA -> Icons.Outlined.GraphicEq
    PromptGroup.IMAGE -> Icons.Outlined.Brush
    PromptGroup.IMPORT -> Icons.Outlined.Description
    PromptGroup.STAGE -> Icons.Outlined.Theaters
    PromptGroup.READ_ONLY -> Icons.Outlined.Visibility
}
