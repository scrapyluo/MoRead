package com.mozhi.reader.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mozhi.reader.R
import com.mozhi.reader.ai.provider.ProviderProtocolPolicy
import com.mozhi.reader.core.database.entity.AiModelEntity
import com.mozhi.reader.core.database.entity.AiProviderEntity
import com.mozhi.reader.ui.components.DashedAddRow
import com.mozhi.reader.ui.components.MoReadSecondaryPage
import com.mozhi.reader.ui.theme.sectionCardColor
import com.mozhi.reader.ui.theme.sectionHairline

/** 模型供应商独立页：管理服务连接与可用模型，模型用途分配在「模型分配」页。 */
@Composable
fun ModelProvidersScreen(
    onBack: () -> Unit,
    onOpenProvider: (Long) -> Unit,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) { is SettingsEvent.ShowMessage -> snackbar.showSnackbar(event.message) }
        }
    }
    Box(Modifier.fillMaxSize()) {
        ModelProvidersContent(state, onBack, onOpenProvider)
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(20.dp))
    }
}

@Composable
internal fun ModelProvidersContent(
    state: SettingsUiState,
    onBack: () -> Unit,
    onOpenProvider: (Long) -> Unit
) {
    val modelsByProvider = remember(state.models) { state.models.groupBy(AiModelEntity::providerId) }
    MoReadSecondaryPage(
        title = stringResource(R.string.settings_model_providers),
        subtitle = stringResource(R.string.settings_model_providers_summary),
        onBack = onBack,
        actions = { IconButton(onClick = { onOpenProvider(0) }) { Icon(Icons.Outlined.Add, "添加供应商") } }
    ) {
        if (!state.isLoaded) return@MoReadSecondaryPage
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.settings_model_providers), Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall)
                Text("${state.providers.size} 家 · ${state.models.size} 个模型",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        items(state.providers, key = { "provider-${it.id}" }) { provider ->
            ProviderRow(provider, modelsByProvider[provider.id].orEmpty()) { onOpenProvider(provider.id) }
        }
        item { DashedAddRow(label = "添加供应商", onClick = { onOpenProvider(0) }) }
    }
}

@Composable
private fun ProviderRow(provider: AiProviderEntity, models: List<AiModelEntity>, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        color = sectionCardColor(), border = BorderStroke(1.dp, sectionHairline())) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            AiIdentityIcon(providerBrand(provider.adapter, provider.name, provider.baseUrl), size = 54.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(provider.name, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                Text(models.take(2).joinToString(" · ") { it.modelName }.ifBlank { "添加模型后即可分配" },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${ProviderProtocolPolicy.providerChatDialect(provider).label()} · ${models.size} 个模型",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
