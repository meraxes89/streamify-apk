package com.maxrave.simpmusic.viewModel.vault

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.streamify.vault.api.InlinePreviewHandle
import com.streamify.vault.api.VaultApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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

    // Single tracked job + generation guard (#642): fast file switching (or the double-close
    // from ON_STOP + onDispose in the screen) can no longer let a stale open/close clobber a
    // fresh lease. Every open cancels the previous job and bumps the generation; results are
    // applied only while their generation is current, and close only affects its own file.
    private var previewJob: Job? = null
    private var previewGeneration = 0
    private var currentFileId: String? = null

    fun openPreview(fileId: String) {
        previewJob?.cancel()
        val generation = ++previewGeneration
        currentFileId = fileId
        previewJob =
            viewModelScope.launch {
                _isLoading.value = true
                _errorMessage.value = null
                try {
                    vaultApi
                        .prepareInlinePreview(fileId)
                        .onSuccess { handle ->
                            if (generation == previewGeneration && currentFileId == fileId) {
                                _previewHandle.value = handle
                            }
                        }.onFailure { err ->
                            if (generation == previewGeneration && currentFileId == fileId) {
                                _errorMessage.value = err.message ?: "Unable to open inline preview"
                            }
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (generation == previewGeneration && currentFileId == fileId) {
                        _errorMessage.value = e.message ?: "Unable to open inline preview"
                    }
                } finally {
                    if (generation == previewGeneration) {
                        _isLoading.value = false
                    }
                }
            }
    }

    fun closePreview(fileId: String) {
        // Stale closes (previous file, double-dispose) must not kill a fresh lease.
        if (currentFileId != fileId) return
        previewGeneration++
        currentFileId = null
        previewJob?.cancel()
        previewJob = null
        _previewHandle.value = null
        _isLoading.value = false
        viewModelScope.launch {
            vaultApi.closePreview(fileId)
        }
    }
}