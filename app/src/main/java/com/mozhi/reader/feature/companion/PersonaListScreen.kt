package com.mozhi.reader.feature.companion

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.mozhi.reader.core.database.entity.PersonaEntity
import com.mozhi.reader.core.database.entity.chatAppearance
import com.mozhi.reader.core.database.entity.worldBook
import com.mozhi.reader.ui.components.FrostedSurface
import com.mozhi.reader.ui.components.MoReadSecondaryPage
import com.mozhi.reader.ui.components.PersonaAvatarImage
import com.mozhi.reader.ui.theme.MoReadTokens

/** 伴读角色管理（设置 → AI 与伴读 → 伴读角色）：切换当前角色、编辑与新建。 */
@Composable
fun PersonaListScreen(
    onBack: () -> Unit,
    onEditPersona: (Long) -> Unit,
    onCreatePersona: () -> Unit,
    viewModel: CompanionViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    MoReadSecondaryPage(
        title = stringResource(R.string.persona_list_title),
        onBack = onBack,
        actions = {
            IconButton(onClick = onCreatePersona) {
                Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.persona_create))
            }
        }
    ) {
        if (!state.longTermMemoryEnabled && state.personas.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.persona_memory_paused),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        items(state.orderedPersonas, key = PersonaEntity::id) { persona ->
            PersonaCard(
                persona = persona,
                active = persona.id == state.activePersonaId,
                memoryCount = state.memoryCounts[persona.id] ?: 0L,
                memoryGloballyEnabled = state.longTermMemoryEnabled,
                onClick = { viewModel.activate(persona.id) },
                onEdit = { onEditPersona(persona.id) }
            )
        }
        if (state.loaded && state.personas.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.persona_empty_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun PersonaCard(
    persona: PersonaEntity,
    active: Boolean,
    memoryCount: Long,
    memoryGloballyEnabled: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit
) {
    val worldBookCount = remember(persona.worldBookJson) { persona.worldBook().size }
    val appearance = remember(persona.chatAppearanceJson) { persona.chatAppearance() }
    FrostedSurface(
        modifier = Modifier
            .fillMaxWidth()
            .let { base ->
                if (active) {
                    base.border(
                        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
                        RoundedCornerShape(24.dp)
                    )
                } else {
                    base
                }
            }
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(24.dp),
        shadowElevation = 6.dp
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PersonaAvatarImage(
                    name = persona.name,
                    avatarPath = persona.avatarPath,
                    modifier = Modifier.size(50.dp)
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 13.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(persona.name, style = MaterialTheme.typography.titleMedium)
                        if (active) {
                            Surface(
                                shape = MoReadTokens.CapsuleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.persona_active),
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                    val subtitle = persona.subtitle.ifBlank {
                        stringResource(
                            if (persona.isRoleplay) R.string.persona_roleplay else R.string.persona_assistant
                        )
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp)
                    )
                }
                FrostedSurface(shape = CircleShape, shadowElevation = 2.dp) {
                    IconButton(onClick = onEdit, modifier = Modifier.size(38.dp)) {
                        Icon(
                            Icons.Outlined.Edit,
                            contentDescription = stringResource(R.string.persona_edit),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
            Text(
                text = persona.personality,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 11.dp)
            )
            Row(
                modifier = Modifier.padding(top = 11.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MetricPill(
                    stringResource(if (persona.isRoleplay) R.string.persona_kind_roleplay else R.string.persona_kind_tool)
                )
                if (worldBookCount > 0) {
                    MetricPill(stringResource(R.string.persona_world_book_count, worldBookCount))
                }
                // 记忆胶囊要如实反映「现在还记不记」，而不只是数据库里堆了多少条。
                MetricPill(
                    when {
                        !persona.memoryEnabled -> stringResource(R.string.persona_memory_off)
                        !memoryGloballyEnabled -> stringResource(R.string.persona_memory_globally_off, memoryCount)
                        memoryCount > 0 -> stringResource(R.string.persona_memory_count, memoryCount)
                        else -> stringResource(R.string.persona_no_memory)
                    }
                )
                if (!appearance.isDefault) MetricPill(stringResource(R.string.persona_customized))
            }
        }
    }
}

@Composable
private fun MetricPill(text: String) {
    Surface(
        shape = MoReadTokens.CapsuleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.8f),
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}
