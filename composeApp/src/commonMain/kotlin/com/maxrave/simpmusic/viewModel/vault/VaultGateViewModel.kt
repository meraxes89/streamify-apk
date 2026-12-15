package com.maxrave.simpmusic.viewModel.vault

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.streamify.vault.api.VaultApi
import com.streamify.vault.api.VaultAutoLockPolicy
import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.api.VaultUnlockState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class PassphraseStrength(
    val label: String,
    val progress: Float,
) {
    TOO_SHORT("Too short (min 8 chars)", 0.15f),
    WEAK("Weak", 0.35f),
    FAIR("Fair", 0.6f),
    STRONG("Strong", 0.85f),
    VERY_STRONG("Very strong", 1.0f),
}

class VaultGateViewModel(
    private val vaultApi: VaultApi,
) : ViewModel() {
    val capabilities: VaultCapabilities = vaultApi.capabilities()

    val unlockState: StateFlow<VaultUnlockState> = vaultApi.observeUnlockState()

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
            // Port method (#642): no downcast to DefaultVaultApi needed.
            vaultApi.refreshUnlockState()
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
            try {
                vaultApi
                    .setupVaultPassphrase(passphrase)
                    .onSuccess { phrase ->
                        _recoveryPhraseToConfirm.value = phrase
                        _hasDeviceCredential.value = vaultApi.hasCachedDeviceCredential()
                    }.onFailure { err ->
                        _errorMessage.value = err.message ?: "Failed to initialize Vault passphrase"
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // APIs contractually return Result, but a throwing impl must surface an
                // error instead of crashing the scope or sticking the busy state (#642).
                _errorMessage.value = e.message ?: "Vault operation failed"
            } finally {
                _isBusy.value = false
            }
        }
    }

    fun confirmRecoverySaved() {
        _recoveryPhraseToConfirm.value = null
        _errorMessage.value = null
    }

    fun verifyAndConfirmRecovery(
        indexA: Int,
        wordA: String,
        indexB: Int,
        wordB: String,
    ): Boolean {
        val words =
            _recoveryPhraseToConfirm.value
                ?.trim()
                ?.split(Regex("\\s+"))
                .orEmpty()
        if (indexA !in words.indices || indexB !in words.indices) {
            _errorMessage.value = "Recovery phrase unavailable"
            return false
        }
        val matchA = words[indexA].equals(wordA.trim(), ignoreCase = true)
        val matchB = words[indexB].equals(wordB.trim(), ignoreCase = true)
        return if (matchA && matchB) {
            confirmRecoverySaved()
            true
        } else {
            _errorMessage.value = "Word #${indexA + 1} or #${indexB + 1} does not match your 24-word phrase"
            false
        }
    }

    fun reportError(message: String) {
        _errorMessage.value = message
    }

    fun unlockWithPassphrase(passphrase: String) {
        if (passphrase.isBlank()) {
            _errorMessage.value = "Enter your Vault passphrase"
            return
        }
        viewModelScope.launch {
            _isBusy.value = true
            _errorMessage.value = null
            try {
                vaultApi
                    .unlockVault(passphrase)
                    .onSuccess {
                        _hasDeviceCredential.value = vaultApi.hasCachedDeviceCredential()
                    }.onFailure { err ->
                        _errorMessage.value = err.message ?: "Incorrect passphrase"
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // APIs contractually return Result, but a throwing impl must surface an
                // error instead of crashing the scope or sticking the busy state (#642).
                _errorMessage.value = e.message ?: "Vault operation failed"
            } finally {
                _isBusy.value = false
            }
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
            try {
                vaultApi
                    .unlockWithRecoveryKey(recoveryPhrase.trim())
                    .onSuccess {
                        _hasDeviceCredential.value = vaultApi.hasCachedDeviceCredential()
                    }.onFailure { err ->
                        _errorMessage.value = err.message ?: "Invalid recovery phrase"
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // APIs contractually return Result, but a throwing impl must surface an
                // error instead of crashing the scope or sticking the busy state (#642).
                _errorMessage.value = e.message ?: "Vault operation failed"
            } finally {
                _isBusy.value = false
            }
        }
    }

    fun unlockWithDeviceCredential() {
        viewModelScope.launch {
            _isBusy.value = true
            _errorMessage.value = null
            try {
                vaultApi
                    .unlockWithDeviceCredential()
                    .onFailure { err ->
                        _errorMessage.value = err.message ?: "Device unlock unavailable"
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // APIs contractually return Result, but a throwing impl must surface an
                // error instead of crashing the scope or sticking the busy state (#642).
                _errorMessage.value = e.message ?: "Vault operation failed"
            } finally {
                _isBusy.value = false
            }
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

        /**
         * Two distinct spot-check word indices for recovery confirmation (#642). Randomized
         * per setup so the checked words are not predictable from the UI alone; falls back to
         * (0, 0) for degenerate word counts, which cannot occur for a real 24-word phrase.
         */
        fun pickSpotCheckIndices(
            wordCount: Int,
            random: kotlin.random.Random = kotlin.random.Random,
        ): Pair<Int, Int> {
            if (wordCount < 2) return 0 to 0
            val picked = (0 until wordCount).shuffled(random).take(2)
            return picked[0] to picked[1]
        }

        fun evaluatePassphraseStrength(passphrase: String): PassphraseStrength {
            if (passphrase.length < MIN_PASSPHRASE_LENGTH) return PassphraseStrength.TOO_SHORT
            var score = 0
            if (passphrase.length >= 12) score++
            if (passphrase.length >= 16) score++
            if (passphrase.any { it.isLowerCase() } && passphrase.any { it.isUpperCase() }) score++
            if (passphrase.any { it.isDigit() }) score++
            if (passphrase.any { !it.isLetterOrDigit() }) score++
            return when {
                score <= 1 -> PassphraseStrength.WEAK
                score == 2 -> PassphraseStrength.FAIR
                score == 3 -> PassphraseStrength.STRONG
                else -> PassphraseStrength.VERY_STRONG
            }
        }
    }
}