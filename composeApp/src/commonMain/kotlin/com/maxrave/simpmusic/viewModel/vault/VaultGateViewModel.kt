package com.maxrave.simpmusic.viewModel.vault

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.streamify.vault.api.VaultApi
import com.streamify.vault.api.VaultAutoLockPolicy
import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.api.VaultUnlockState
import com.streamify.vault.data.DefaultVaultApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class VaultGateViewModel(
    private val vaultApi: VaultApi,
) : ViewModel() {
    val capabilities: VaultCapabilities = vaultApi.capabilities()

    val unlockState: StateFlow<VaultUnlockState> =
        vaultApi
            .observeUnlockState()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue =
                    if (capabilities.supported) VaultUnlockState.LOCKED else VaultUnlockState.UNSUPPORTED,
            )

    val autoLockPolicy: StateFlow<VaultAutoLockPolicy> = vaultApi.autoLockTimeout

    private val _hasDeviceCredential = MutableStateFlow(false)
    val hasDeviceCredential: StateFlow<Boolean> = _hasDeviceCredential.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _recoveryPhraseToConfirm = MutableStateFlow<String?>(null)
    val recoveryPhraseToConfirm: StateFlow<String?> = _recoveryPhraseToConfirm.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    fun refresh() {
        viewModelScope.launch {
            _hasDeviceCredential.value = vaultApi.hasCachedDeviceCredential()
            (vaultApi as? DefaultVaultApi)?.refreshUnlockState()
            _hasDeviceCredential.value = vaultApi.hasCachedDeviceCredential()
        }
    }

    fun setupPassphrase(passphrase: String) {
        if (passphrase.length < MIN_PASSPHRASE_LENGTH) {
            _errorMessage.value = "Passphrase must be at least $MIN_PASSPHRASE_LENGTH characters"
            return
        }
        viewModelScope.launch {
            _isBusy.value = true
            _errorMessage.value = null
            vaultApi
                .setupVaultPassphrase(passphrase)
                .onSuccess { phrase ->
                    _recoveryPhraseToConfirm.value = phrase
                    _hasDeviceCredential.value = vaultApi.hasCachedDeviceCredential()
                }.onFailure { err ->
                    _errorMessage.value = err.message ?: "Failed to initialize Vault passphrase"
                }
            _isBusy.value = false
        }
    }

    fun confirmRecoverySaved() {
        _recoveryPhraseToConfirm.value = null
    }

    fun unlockWithPassphrase(passphrase: String) {
        if (passphrase.isBlank()) {
            _errorMessage.value = "Enter your Vault passphrase"
            return
        }
        viewModelScope.launch {
            _isBusy.value = true
            _errorMessage.value = null
            vaultApi
                .unlockVault(passphrase)
                .onSuccess {
                    _hasDeviceCredential.value = vaultApi.hasCachedDeviceCredential()
                }.onFailure { err ->
                    _errorMessage.value = err.message ?: "Incorrect passphrase"
                }
            _isBusy.value = false
        }
    }

    fun unlockWithRecoveryKey(recoveryPhrase: String) {
        if (recoveryPhrase.isBlank()) {
            _errorMessage.value = "Enter your 24-word recovery phrase"
            return
        }
        viewModelScope.launch {
            _isBusy.value = true
            _errorMessage.value = null
            vaultApi
                .unlockWithRecoveryKey(recoveryPhrase.trim())
                .onSuccess {
                    _hasDeviceCredential.value = vaultApi.hasCachedDeviceCredential()
                }.onFailure { err ->
                    _errorMessage.value = err.message ?: "Invalid recovery phrase"
                }
            _isBusy.value = false
        }
    }

    fun unlockWithDeviceCredential() {
        viewModelScope.launch {
            _isBusy.value = true
            _errorMessage.value = null
            vaultApi
                .unlockWithDeviceCredential()
                .onFailure { err ->
                    _errorMessage.value = err.message ?: "Device unlock unavailable"
                }
            _isBusy.value = false
        }
    }

    fun setAutoLockPolicy(policy: VaultAutoLockPolicy) {
        viewModelScope.launch {
            vaultApi.setAutoLockPolicy(policy)
        }
    }

    fun lockVault() {
        viewModelScope.launch {
            vaultApi.lockVault()
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    companion object {
        const val MIN_PASSPHRASE_LENGTH = 8
    }
}