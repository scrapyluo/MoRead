package com.mozhi.reader.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mozhi.reader.ai.provider.AiProviderRepository
import com.mozhi.reader.ai.provider.ModelPriceLookup
import com.mozhi.reader.core.datastore.ReaderSettingsRepository
import com.mozhi.reader.core.usage.ModelUsageRecord
import com.mozhi.reader.core.usage.ModelUsageRepository
import com.mozhi.reader.core.usage.ModelUsageSettingsStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class UsageLogItem(
    val record: ModelUsageRecord,
    /** Estimated from the current manual price table; null when no price is configured. */
    val estimatedCost: Double?
)

data class UsageLogUiState(
    val items: List<UsageLogItem> = emptyList(),
    val enabled: Boolean = true,
    val currency: String = "USD",
    val loaded: Boolean = false
)

@HiltViewModel
class UsageLogViewModel @Inject constructor(
    private val usageRepository: ModelUsageRepository,
    private val settingsStore: ModelUsageSettingsStore,
    private val settingsRepository: ReaderSettingsRepository,
    aiProviderRepository: AiProviderRepository
) : ViewModel() {
    val uiState: StateFlow<UsageLogUiState> = combine(
        usageRepository.recent,
        aiProviderRepository.observeModels(),
        settingsRepository.usagePriceCurrency,
        settingsStore.enabled
    ) { records, models, currency, enabled ->
        val lookup = ModelPriceLookup(models)
        UsageLogUiState(
            items = records.map { UsageLogItem(it, lookup.estimate(it)) },
            enabled = enabled,
            currency = currency,
            loaded = true
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UsageLogUiState())

    fun setEnabled(value: Boolean) {
        viewModelScope.launch { settingsStore.setEnabled(value) }
    }

    fun clear() {
        viewModelScope.launch { usageRepository.clear() }
    }
}
