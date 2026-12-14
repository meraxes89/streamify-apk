package com.maxrave.simpmusic.ui.navigation.destination.vault

import kotlinx.serialization.Serializable

@Serializable
data class VaultGateDestination(
    val targetFolderId: String? = null,
)

@Serializable
data class VaultWorkspaceDestination(
    val folderId: String? = null,
)

@Serializable
data class VaultPreviewDestination(
    val fileId: String,
)

@Serializable
data object VaultStorageSettingsDestination