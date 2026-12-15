package com.streamify.vault.data

import com.streamify.vault.api.VaultCapabilities
import com.streamify.vault.api.VaultUnlockState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Acyclic session holder storing the unwrapped 32-byte UMK in memory so both
 * [DefaultVaultApi] and background transfers access key material without circular DI refs.
 */
class VaultSessionKeyHolder(
    private val vaultCapabilities: VaultCapabilities,
) {
    private val mutex = Mutex()
    private var umkInMemory: ByteArray? = null

    private val unlockStateFlow =
        MutableStateFlow(
            if (vaultCapabilities.supported) VaultUnlockState.LOCKED else VaultUnlockState.UNSUPPORTED,
        )

    fun observeState(): StateFlow<VaultUnlockState> = unlockStateFlow.asStateFlow()

    fun setState(state: VaultUnlockState) {
        if (!vaultCapabilities.supported) return
        unlockStateFlow.value = state
    }

    suspend fun setUmk(umk: ByteArray) {
        mutex.withLock {
            umkInMemory?.fill(0)
            umkInMemory = umk.copyOf()
            if (vaultCapabilities.supported) {
                unlockStateFlow.value = VaultUnlockState.UNLOCKED
            }
        }
    }

    suspend fun clearUmk() {
        mutex.withLock {
            umkInMemory?.fill(0)
            umkInMemory = null
            if (vaultCapabilities.supported) {
                unlockStateFlow.value = VaultUnlockState.LOCKED
            }
        }
    }

    /**
     * Synchronously flips unlock state to [VaultUnlockState.LOCKED] and wipes UMK bytes
     * immediately when uncontended so synchronous foreground/background lifecycle callbacks
     * never expose a stale [VaultUnlockState.UNLOCKED] frame.
     */
    fun lockImmediatelyBestEffort() {
        if (vaultCapabilities.supported && unlockStateFlow.value == VaultUnlockState.UNLOCKED) {
            unlockStateFlow.value = VaultUnlockState.LOCKED
        }
        if (mutex.tryLock()) {
            try {
                umkInMemory?.fill(0)
                umkInMemory = null
            } finally {
                mutex.unlock()
            }
        }
    }

    fun umkSnapshot(): ByteArray? = umkInMemory?.copyOf()
}