package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.simpmusic.ui.theme.AppTheme
import com.maxrave.simpmusic.viewModel.vault.VaultWorkspaceSection
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultFile
import com.streamify.vault.api.VaultFolder
import com.streamify.vault.api.VaultItem
import com.streamify.vault.api.VaultItemState
import com.streamify.vault.api.VaultQuotaSnapshot
import kotlinx.datetime.Instant

@Composable
private fun VaultPreviewHost(
    themeMode: String = DataStoreManager.THEME_MODE_DARK,
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    AppTheme(
        themeMode = themeMode,
        liquidGlassEnabled = false,
    ) {
        CompositionLocalProvider(
            LocalDensity provides Density(LocalDensity.current.density, fontScale = fontScale),
        ) {
            content()
        }
    }
}

private fun vaultPreviewEpoch(isoUtc: String): Long = Instant.parse(isoUtc).toEpochMilliseconds()

private fun vaultPreviewQuota() =
    VaultQuotaSnapshot(
        activeByCategoryBytes =
            mapOf(
                MediaCategory.VIDEO to 4_294_967_296L,
                MediaCategory.AUDIO to 1_073_741_824L,
                MediaCategory.IMAGE to 536_870_912L,
            ),
        usedBytes = 6_442_450_944L,
        inFlightBytes = 268_435_456L,
        trashedBytes = 536_870_912L,
        freeBytes = 4_294_967_296L,
        quotaBytes = 10_737_418_240L,
        offlineCachedBytes = 2_147_483_648L,
    )

private fun vaultPreviewFullQuota() =
    vaultPreviewQuota().copy(
        usedBytes = 10_200_000_000L,
        trashedBytes = 3_221_225_472L,
        freeBytes = 100_000_000L,
    )

private fun vaultPreviewFile() =
    VaultFile(
        fileId = "preview-file-1",
        folderId = "preview-folder-1",
        name = "Family Holiday 2026.mp4",
        sizeBytes = 1_500_000_000L,
        mimeType = "video/mp4",
        mediaCategory = MediaCategory.VIDEO,
        chunkCount = 23,
        blake3Hex = "9f2c41ab90d44c0d8e77b1a02f6c5d93e81247aa05b39c771d20f4a9385bc6e012",
        version = 3,
        isOfflineCached = true,
        lastOpenedAtEpochMs = vaultPreviewEpoch("2026-12-14T21:05:00Z"),
        createdAtEpochMs = vaultPreviewEpoch("2026-03-12T10:24:00Z"),
        updatedAtEpochMs = vaultPreviewEpoch("2026-04-01T18:40:00Z"),
    )

private fun vaultPreviewFolder() =
    VaultFolder(
        folderId = "preview-folder-1",
        parentId = null,
        name = "Tax Documents",
        colorHex = "#FBBC04",
        createdAtEpochMs = vaultPreviewEpoch("2025-11-02T09:00:00Z"),
        updatedAtEpochMs = vaultPreviewEpoch("2026-10-19T08:15:00Z"),
    )

@Preview(name = "Quota - populated (dark)", widthDp = 360, heightDp = 340, showBackground = true)
@Composable
private fun PreviewVaultQuotaPopulated() {
    VaultPreviewHost {
        Box(modifier = Modifier.fillMaxSize().width(340.dp)) {
            VaultSegmentedQuotaCard(quota = vaultPreviewQuota())
        }
    }
}

@Preview(name = "Quota - loading (light)", widthDp = 360, heightDp = 160, showBackground = true)
@Composable
private fun PreviewVaultQuotaLoading() {
    VaultPreviewHost(themeMode = DataStoreManager.THEME_MODE_LIGHT) {
        Box(modifier = Modifier.fillMaxSize().width(340.dp)) {
            VaultSegmentedQuotaCard(quota = null)
        }
    }
}

@Preview(name = "Quota - almost full (dark)", widthDp = 360, heightDp = 440, showBackground = true)
@Composable
private fun PreviewVaultQuotaAlmostFull() {
    VaultPreviewHost {
        Box(modifier = Modifier.fillMaxSize().width(340.dp)) {
            VaultSegmentedQuotaCard(quota = vaultPreviewFullQuota())
        }
    }
}

@Preview(name = "Rail - dark", widthDp = 260, heightDp = 640, showBackground = true)
@Composable
private fun PreviewVaultRail() {
    VaultPreviewHost {
        Box(modifier = Modifier.fillMaxSize()) {
            VaultQuickAccessRail(
                activeSection = VaultWorkspaceSection.HOME,
                quotaSnapshot = vaultPreviewQuota(),
                onSelectSection = {},
                onOpenStorageSettings = {},
            )
        }
    }
}

@Preview(name = "Inspector - offline video (dark)", widthDp = 400, heightDp = 760, showBackground = true)
@Composable
private fun PreviewVaultInspectorFile() {
    VaultPreviewHost {
        Box(modifier = Modifier.fillMaxSize()) {
            VaultInspectorContent(
                item = VaultItem.File(vaultPreviewFile()),
                onClose = {},
                onOpenFolder = {},
                onPlayOfflineMedia = {},
                onOpenInlinePreview = {},
                onDownloadOffline = {},
                onEvictOfflineCopy = {},
                onExport = {},
                onRename = {},
                onMove = {},
                onTrash = {},
                onRestore = {},
            )
        }
    }
}

@Preview(name = "Inspector - trashed folder (light, 130% font)", widthDp = 400, heightDp = 640, showBackground = true)
@Composable
private fun PreviewVaultInspectorFolderTrashed() {
    VaultPreviewHost(themeMode = DataStoreManager.THEME_MODE_LIGHT, fontScale = 1.3f) {
        Box(modifier = Modifier.fillMaxSize()) {
            VaultInspectorContent(
                item =
                    VaultItem.Folder(
                        vaultPreviewFolder().copy(
                            state = VaultItemState.TRASHED,
                            trashedAtEpochMs = vaultPreviewEpoch("2026-12-10T12:00:00Z"),
                        ),
                    ),
                onClose = {},
                onOpenFolder = {},
                onPlayOfflineMedia = {},
                onOpenInlinePreview = {},
                onDownloadOffline = {},
                onEvictOfflineCopy = {},
                onExport = {},
                onRename = {},
                onMove = {},
                onTrash = {},
                onRestore = {},
            )
        }
    }
}