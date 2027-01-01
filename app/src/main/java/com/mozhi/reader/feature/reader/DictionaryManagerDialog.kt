package com.mozhi.reader.feature.reader

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.mozhi.reader.R
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mozhi.reader.core.dictionary.DICTIONARY_TITLE_MAX_LENGTH
import com.mozhi.reader.core.dictionary.LocalDictionary
import com.mozhi.reader.ui.components.*
import com.mozhi.reader.ui.theme.MoReadSpacing

@Composable
internal fun DictionaryManagerDialog(onDismiss: () -> Unit, viewModel: EnglishLearningViewModel = hiltViewModel()) {
    ReaderToolDialog(onDismiss) { DictionaryManagerPage(onDismiss, viewModel) }
}

@Composable
internal fun DictionaryManagerPage(onBack: () -> Unit, viewModel: EnglishLearningViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.readerSettings.collectAsStateWithLifecycle()
    var resourceTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<LocalDictionary?>(null) }
    var renaming by remember { mutableStateOf<LocalDictionary?>(null) }
    var picking by remember { mutableStateOf(false) }
    val defaultDictionary = state.dictionaries.firstOrNull { it.id == settings.defaultDictionaryId }
    val defaultValue = when {
        defaultDictionary == null -> stringResource(R.string.dictionary_default_auto)
        !defaultDictionary.enabled -> stringResource(R.string.dictionary_default_disabled, defaultDictionary.title)
        else -> defaultDictionary.title
    }
    val importMdx = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.importMdx(uris)
    }
    val importMdd = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        resourceTarget?.let { if (uris.isNotEmpty()) viewModel.importMdd(it, uris) }
    }
    val importFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.importDictionaryFolder(uri)
    }
    LaunchedEffect(Unit) { viewModel.refresh() }
    ReaderToolPage(title = "词典管理", onBack = onBack) {
        item {
            MoReadSection(title = "本地词典", footer = "相同文件内容自动去重；不同版本可同时保留。阅读时长按划线，选择「词典」查阅。") {
                MoReadRow(title = stringResource(R.string.dictionary_default_title),
                    subtitle = stringResource(R.string.dictionary_default_summary, defaultValue), onClick = { picking = true })
                MoReadRowDivider()
                MoReadRow(title = if (state.importing) "正在导入…" else "导入词典文件（可多选）",
                    subtitle = stringResource(R.string.dictionary_import_files_hint),
                    onClick = { if (!state.importing) importMdx.launch(arrayOf("*/*")) })
                MoReadRowDivider()
                MoReadRow(title = stringResource(R.string.dictionary_import_folder), subtitle = stringResource(R.string.dictionary_import_folder_hint),
                    onClick = { if (!state.importing) importFolder.launch(null) })
            }
        }
        state.message?.let { message -> item { MoReadBlock { Text(message, style = MaterialTheme.typography.bodySmall) } } }
        items(state.dictionaries, key = { it.id }) { dictionary ->
            val isDefault = dictionary.id == defaultDictionary?.id
            MoReadSection(title = if (isDefault) stringResource(R.string.dictionary_section_default, dictionary.title) else dictionary.title) {
                MoReadSwitchRow(title = "参与查词", subtitle = if (dictionary.enabled) "划线查词时可切换到此词典" else "保留文件，暂停查询",
                    checked = dictionary.enabled, onCheckedChange = { viewModel.setDictionaryEnabled(dictionary.id, it) })
                MoReadRowDivider()
                if (isDefault) {
                    MoReadRow(title = stringResource(R.string.dictionary_default_title),
                        subtitle = stringResource(R.string.dictionary_default_priority),
                        trailing = { Icon(Icons.Outlined.Check, contentDescription = stringResource(R.string.dictionary_default_current),
                            tint = MaterialTheme.colorScheme.primary) })
                } else {
                    MoReadRow(title = stringResource(R.string.dictionary_set_default),
                        subtitle = stringResource(R.string.dictionary_default_priority),
                        onClick = { viewModel.setDefaultDictionary(dictionary.id) })
                }
                MoReadRowDivider()
                MoReadRow(title = stringResource(R.string.dictionary_rename), subtitle = stringResource(R.string.dictionary_rename_summary),
                    onClick = { if (!state.importing) renaming = dictionary })
                MoReadRowDivider()
                MoReadRow(title = "添加配套资源", subtitle = "已导入 ${dictionary.resourceCount} 个 · MDD、样式、图片、字体",
                    onClick = { if (!state.importing) { resourceTarget = dictionary.id; importMdd.launch(arrayOf("*/*")) } })
                MoReadRowDivider()
                MoReadRow(title = "删除词典", onClick = { if (!state.importing) deleting = dictionary })
            }
        }
        item { MoReadBlock { Text("支持 MDX / MDD v1、v2；暂不支持授权加密词典。词典及资源保存在本机，无需联网。", style = MaterialTheme.typography.bodySmall) } }
    }
    if (picking) {
        val choices = listOf(MoReadChoice("", stringResource(R.string.dictionary_default_auto),
            supporting = stringResource(R.string.dictionary_default_auto_hint))) +
            state.dictionaries.map { dictionary ->
                MoReadChoice(dictionary.id, dictionary.title,
                    supporting = if (dictionary.enabled) null else stringResource(R.string.dictionary_default_disabled_hint))
            }
        MoReadChoiceDialog(stringResource(R.string.dictionary_default_title), choices, selected = defaultDictionary?.id ?: "",
            onSelect = { viewModel.setDefaultDictionary(it.ifBlank { null }) }, onDismiss = { picking = false })
    }
    renaming?.let { dictionary ->
        DictionaryRenameSheet(dictionary, onDismiss = { renaming = null }, onSave = { name ->
            viewModel.renameDictionary(dictionary.id, name)
            renaming = null
        })
    }
    deleting?.let { dictionary ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除 ${dictionary.title}？") },
            text = { Text("删除应用内的这本词典和配套资源包；原始文件、其他词典与生词本保留。") },
            confirmButton = { TextButton(onClick = { viewModel.deleteDictionary(dictionary.id); deleting = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DictionaryRenameSheet(dictionary: LocalDictionary, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by rememberSaveable(dictionary.id) { mutableStateOf(dictionary.title) }
    MoReadBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(start = MoReadSpacing.l, end = MoReadSpacing.l, bottom = MoReadSpacing.xl)) {
            Text(stringResource(R.string.dictionary_rename_title), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(dictionary.title, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = MoReadSpacing.xs, bottom = MoReadSpacing.l))
            MoReadFieldGroup {
                MoReadTextField(name, { name = it.take(DICTIONARY_TITLE_MAX_LENGTH) },
                    label = stringResource(R.string.dictionary_rename_label))
            }
            Row(Modifier.fillMaxWidth().padding(top = MoReadSpacing.xl), horizontalArrangement = Arrangement.spacedBy(MoReadSpacing.m)) {
                MoReadButton(stringResource(R.string.action_cancel), onDismiss, Modifier.weight(1f), style = MoReadButtonStyle.Outlined)
                MoReadButton(stringResource(R.string.dictionary_save), { onSave(name.trim()) },
                    Modifier.weight(1f), enabled = name.isNotBlank())
            }
        }
    }
}
