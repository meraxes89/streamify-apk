package com.maxrave.simpmusic.viewModel.vault

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.streamify.vault.api.InlinePreviewHandle
import com.streamify.vault.api.VaultApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class VaultPreviewViewModel(
    private val vaultApi: VaultApi,
) : ViewModel() {
    private val _previewHandle = MutableStateFlow<InlinePreviewHandle?>(null)
    val previewHandle: StateFlow<InlinePreviewHandle?> = _previewHandle.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun openPreview(fileId: String) {
        viewModelScope.launch {
            _isLoading.value = true
            _errorMessage.value = null
            vaultApi
                .prepareInlinePreview(fileId)
                .onSuccess { handle ->
                    _previewHandle.value = handle
                }.onFailure { err ->
                    _errorMessage.value = err.message ?: "Unable to open inline preview"
                }
            _isLoading.value = false
        }
    }

    fun closePreview(fileId: String) {
        _previewHandle.value = null
        viewModelScope.launch {
            vaultApi.closePreview(fileId)
        }
    }
}