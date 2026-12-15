package com.streamify.vault.ui

import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.VaultUiQuota
import com.streamify.vault.ui.model.VaultUiSection
import com.streamify.vault.ui.seam.VaultUiRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class VaultUiState(
    val section: VaultUiSection = VaultUiSection.FILES,
    val items: List<VaultUiItem> = emptyList(),
    val quota: VaultUiQuota? = null,
    val syncLabel: String? = null,
    /** Section-rail collapse (236dp ↔ 72dp); persisted by the host layer in phase 2. */
    val railCollapsed: Boolean = false,
    val isLoading: Boolean = true,
)

/**
 * Phase-1 shell ViewModel: owns section selection, item/quota/sync observation, and
 * rail collapse. Plain class (not AndroidX ViewModel) so the module stays
 * platform-free; the composeApp host constructs it via Koin and calls [onCleared].
 */
class VaultUiViewModel(
    private val repository: VaultUiRepository,
    dispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val _uiState = MutableStateFlow(VaultUiState())
    val uiState: StateFlow<VaultUiState> = _uiState.asStateFlow()

    private var itemsJob: Job? = null

    init {
        observeSection(VaultUiSection.FILES)
        scope.launch {
            repository.observeQuota().collect { quota ->
                _uiState.update { it.copy(quota = quota) }
            }
        }
        scope.launch {
            repository.observeSyncLabel().collect { label ->
                _uiState.update { it.copy(syncLabel = label) }
            }
        }
    }

    fun selectSection(section: VaultUiSection) {
        if (_uiState.value.section == section) return
        _uiState.update { it.copy(section = section, isLoading = true) }
        observeSection(section)
    }

    fun setRailCollapsed(collapsed: Boolean) {
        _uiState.update { it.copy(railCollapsed = collapsed) }
    }

    fun toggleRailCollapsed() {
        _uiState.update { it.copy(railCollapsed = !it.railCollapsed) }
    }

    fun toggleStarred(item: VaultUiItem) {
        scope.launch {
            repository.setStarred(item.id, item.isFolder, starred = !item.isStarred)
        }
    }

    fun onCleared() {
        scope.cancel()
    }

    private fun observeSection(section: VaultUiSection) {
        itemsJob?.cancel()
        itemsJob =
            scope.launch {
                repository.observeItems(section).collect { items ->
                    _uiState.update { it.copy(items = items, isLoading = false) }
                }
            }
    }
}