package com.maxrave.simpmusic.di

import com.streamify.sync.synchronizedLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Runtime blast-radius switches and privacy-safe diagnostic breadcrumbs for Vault V3 UI.
 */
object VaultUiFeatureFlags {
    private val _vaultUiEntryEnabled = MutableStateFlow(true)
    val vaultUiEntryEnabled: StateFlow<Boolean> = _vaultUiEntryEnabled.asStateFlow()

    private val _vaultGlassChromeEnabled = MutableStateFlow(true)
    val vaultGlassChromeEnabled: StateFlow<Boolean> = _vaultGlassChromeEnabled.asStateFlow()

    private val _vaultThumbHydrationEnabled = MutableStateFlow(true)
    val vaultThumbHydrationEnabled: StateFlow<Boolean> = _vaultThumbHydrationEnabled.asStateFlow()

    /**
     * RFC-008 TeleDrive-based UI: default since phase 3.4 cutover. Setting false
     * falls back to the pre-TeleDrive workspace (kept intact for one release as
     * the rollback path; deletion is a follow-up after device QA).
     */
    private val _vaultNewUiEnabled = MutableStateFlow(true)
    val vaultNewUiEnabled: StateFlow<Boolean> = _vaultNewUiEnabled.asStateFlow()

    fun updateFlags(
        uiEntryEnabled: Boolean? = null,
        glassChromeEnabled: Boolean? = null,
        thumbHydrationEnabled: Boolean? = null,
        newUiEnabled: Boolean? = null,
    ) {
        uiEntryEnabled?.let { _vaultUiEntryEnabled.value = it }
        glassChromeEnabled?.let { _vaultGlassChromeEnabled.value = it }
        thumbHydrationEnabled?.let { _vaultThumbHydrationEnabled.value = it }
        newUiEnabled?.let { _vaultNewUiEnabled.value = it }
    }
}

/**
 * Privacy-safe ring buffer logging structural Vault UI & quarantine state transitions
 * without filenames, folder names, or local filesystem paths.
 */
object VaultDiagnosticBreadcrumbs {
    data class Entry(
        val screenRoute: String,
        val windowSizeClass: String,
        val vaultLockState: String,
        val activeUploadCount: Int,
        val activeDownloadCount: Int,
        val hydratedThumbBatchSize: Int,
        val previewLeaseActive: Boolean,
        val telemetryQuarantineAsserted: Boolean,
    )

    private const val CAPACITY = 64
    private val lock = Any()
    private val ring = ArrayDeque<Entry>(CAPACITY)

    fun record(entry: Entry) {
        synchronizedLock(lock) {
            if (ring.size >= CAPACITY) {
                ring.removeFirst()
            }
            ring.addLast(entry)
        }
    }

    fun snapshot(): List<Entry> = synchronizedLock(lock) { ring.toList() }

    fun clear() {
        synchronizedLock(lock) { ring.clear() }
    }
}