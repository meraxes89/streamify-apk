package com.maxrave.simpmusic.ui.screen.vault

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.simpmusic.di.VaultUiFeatureFlags
import com.maxrave.simpmusic.expect.ui.isTier4SoftwareRasterizer
import com.maxrave.simpmusic.extension.ultraThinBarStyle
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.ArrowForwardIos
import com.maxrave.simpmusic.ui.icon.CheckCircle
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.Delete
import com.maxrave.simpmusic.ui.icon.DownloadForOffline
import com.maxrave.simpmusic.ui.icon.Error
import com.maxrave.simpmusic.ui.icon.FormatListBulleted
import com.maxrave.simpmusic.ui.icon.GridView
import com.maxrave.simpmusic.ui.icon.History
import com.maxrave.simpmusic.ui.icon.Home
import com.maxrave.simpmusic.ui.icon.Search
import com.maxrave.simpmusic.ui.icon.Settings
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Sort
import com.maxrave.simpmusic.ui.icon.Star
import com.maxrave.simpmusic.ui.icon.Sync
import com.maxrave.simpmusic.ui.theme.LocalLiquidGlassEnabled
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.vault.VaultBreadcrumb
import com.maxrave.simpmusic.viewModel.vault.VaultWorkspaceSection
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.api.VaultQuotaSnapshot
import com.streamify.vault.api.VaultSort
import com.streamify.vault.api.VaultSyncStatus
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.hazeBlur

@Composable
internal fun VaultFloatingSearchHeader(
    hazeState: HazeState,
    searchQuery: String,
    selectedCategory: MediaCategory?,
    sort: VaultSort,
    isGridMode: Boolean,
    selectedCount: Int,
    inTrash: Boolean,
    breadcrumbs: List<VaultBreadcrumb>,
    showInlineSectionChips: Boolean,
    activeSection: VaultWorkspaceSection,
    syncStatus: VaultSyncStatus,
    onSelectSection: (VaultWorkspaceSection) -> Unit,
    onBack: () -> Unit,
    onSearchChange: (String) -> Unit,
    onCategorySelect: (MediaCategory?) -> Unit,
    onSortChange: (VaultSort) -> Unit,
    onToggleGrid: () -> Unit,
    onSyncNow: () -> Unit,
    onLockVault: () -> Unit,
    onClearSelection: () -> Unit,
    onTrashSelection: () -> Unit,
    onRestoreSelection: () -> Unit,
    onMoveSelection: () -> Unit,
    onBreadcrumbClick: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val glassFlag by VaultUiFeatureFlags.vaultGlassChromeEnabled.collectAsStateWithLifecycle()
    val useGlass = glassFlag && LocalLiquidGlassEnabled.current && !isTier4SoftwareRasterizer()
    var showSortMenu by remember { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val pillModifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .then(
                    if (useGlass) {
                        Modifier.hazeBlur(HazeInput.Sources(hazeState), ultraThinBarStyle())
                    } else {
                        Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    },
                )

        Surface(
            modifier = pillModifier,
            shape = RoundedCornerShape(28.dp),
            color = if (useGlass) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = if (useGlass) 0.dp else 3.dp,
        ) {
            if (selectedCount > 0) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClearSelection) {
                        Icon(SimpIcons.Close, contentDescription = "Clear selection")
                    }
                    Text(
                        text = "$selectedCount selected",
                        style = typo().titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.weight(1f),
                    )
                    if (inTrash) {
                        TextButton(onClick = onRestoreSelection) {
                            Text("Restore")
                        }
                    } else {
                        TextButton(onClick = onMoveSelection) {
                            Text("Move")
                        }
                        IconButton(onClick = onTrashSelection) {
                            Icon(SimpIcons.Delete, contentDescription = "Move to Trash")
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(SimpIcons.ArrowBackIosNew, contentDescription = "Back", modifier = Modifier.size(18.dp))
                    }
                    Icon(
                        SimpIcons.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "Search Vault offline (FTS5)...",
                                style = typo().bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = onSearchChange,
                            singleLine = true,
                            textStyle = typo().bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchChange("") }) {
                            Icon(SimpIcons.Close, contentDescription = "Clear search", modifier = Modifier.size(18.dp))
                        }
                    }
                    IconButton(onClick = onToggleGrid) {
                        Icon(
                            if (isGridMode) SimpIcons.FormatListBulleted else SimpIcons.GridView,
                            contentDescription = if (isGridMode) "Switch to list" else "Switch to grid",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Box {
                        IconButton(onClick = { showSortMenu = true }) {
                            Icon(SimpIcons.Sort, contentDescription = "Sort", modifier = Modifier.size(20.dp))
                        }
                        DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                            VaultSort.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            sortLabel(option),
                                            fontWeight = if (option == sort) FontWeight.Bold else FontWeight.Normal,
                                        )
                                    },
                                    onClick = {
                                        onSortChange(option)
                                        showSortMenu = false
                                    },
                                )
                            }
                        }
                    }
                    IconButton(onClick = onSyncNow) {
                        Icon(
                            SimpIcons.Sync,
                            contentDescription = "Sync Vault",
                            tint =
                                when (syncStatus) {
                                    is VaultSyncStatus.Failed -> MaterialTheme.colorScheme.error
                                    is VaultSyncStatus.Synced -> MaterialTheme.colorScheme.primary
                                    else -> Color.Unspecified
                                },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    TextButton(onClick = onLockVault) {
                        Text("Lock")
                    }
                }
            }
        }

        VaultSyncStatusRow(
            syncStatus = syncStatus,
            onRetry = onSyncNow,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
        )

        if (showInlineSectionChips) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaultWorkspaceSection.entries.forEach { sec ->
                    FilterChip(
                        selected = activeSection == sec && searchQuery.isEmpty() && selectedCategory == null,
                        onClick = { onSelectSection(sec) },
                        label = { Text(sectionLabel(sec)) },
                    )
                }
            }
        }

        AnimatedVisibility(visible = breadcrumbs.size > 1 && activeSection == VaultWorkspaceSection.HOME && searchQuery.isEmpty()) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                breadcrumbs.forEachIndexed { idx, crumb ->
                    if (idx > 0) {
                        Icon(
                            SimpIcons.ArrowForwardIos,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = crumb.label,
                        style =
                            typo().labelLarge.copy(
                                fontWeight = if (idx == breadcrumbs.lastIndex) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                        color =
                            if (idx == breadcrumbs.lastIndex) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onBreadcrumbClick(crumb.folderId) }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MediaCategory.entries.forEach { cat ->
                FilterChip(
                    selected = selectedCategory == cat,
                    onClick = { onCategorySelect(if (selectedCategory == cat) null else cat) },
                    label = { Text(categoryDisplayName(cat)) },
                )
            }
        }
    }
}

/**
 * Persistent sync visibility (issue #642 P0-1): spinner while syncing, "Synced HH:mm" after
 * success, and a typed error + Retry after failure. Idle renders nothing. The row is a polite
 * live region so TalkBack announces the outcome without stealing focus.
 */
@Composable
internal fun VaultSyncStatusRow(
    syncStatus: VaultSyncStatus,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (syncStatus == VaultSyncStatus.Idle) return
    Row(
        modifier =
            modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (syncStatus) {
            VaultSyncStatus.Syncing -> {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                Text(
                    text = "Syncing Vault…",
                    style = typo().labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is VaultSyncStatus.Synced -> {
                Icon(
                    SimpIcons.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Synced ${formatVaultSyncTime(syncStatus.syncedAtEpochMs)}",
                    style = typo().labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is VaultSyncStatus.Failed -> {
                Icon(
                    SimpIcons.Error,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Sync failed: ${syncStatus.error.message}",
                    style = typo().labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRetry) {
                    Text("Retry")
                }
            }
        }
    }
}

@Composable
internal fun VaultQuickAccessRail(
    activeSection: VaultWorkspaceSection,
    quotaSnapshot: VaultQuotaSnapshot?,
    onSelectSection: (VaultWorkspaceSection) -> Unit,
    onOpenStorageSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .width(236.dp)
                .fillMaxHeight()
                .padding(start = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        RailEntry(
            label = "My Vault",
            icon = SimpIcons.Home,
            selected = activeSection == VaultWorkspaceSection.HOME,
            onClick = { onSelectSection(VaultWorkspaceSection.HOME) },
        )
        RailEntry(
            label = "Recent",
            icon = SimpIcons.History,
            selected = activeSection == VaultWorkspaceSection.RECENT,
            onClick = { onSelectSection(VaultWorkspaceSection.RECENT) },
        )
        RailEntry(
            label = "Starred",
            icon = SimpIcons.Star,
            selected = activeSection == VaultWorkspaceSection.STARRED,
            onClick = { onSelectSection(VaultWorkspaceSection.STARRED) },
        )
        RailEntry(
            label = "Offline Ready",
            icon = SimpIcons.DownloadForOffline,
            selected = activeSection == VaultWorkspaceSection.OFFLINE,
            onClick = { onSelectSection(VaultWorkspaceSection.OFFLINE) },
        )
        RailEntry(
            label = "Trash",
            icon = SimpIcons.Delete,
            selected = activeSection == VaultWorkspaceSection.TRASH,
            onClick = { onSelectSection(VaultWorkspaceSection.TRASH) },
        )

        Spacer(Modifier.weight(1f))

        VaultSegmentedQuotaCard(quota = quotaSnapshot)

        Surface(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(onClick = onOpenStorageSettings),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(SimpIcons.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("Storage & Auto-Lock", style = typo().labelLarge)
            }
        }
    }
}

@Composable
private fun RailEntry(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style = typo().labelLarge.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
                color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
internal fun VaultSegmentedQuotaCard(
    quota: VaultQuotaSnapshot?,
    modifier: Modifier = Modifier,
) {
    if (quota == null) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                    text = "Loading storage…",
                    style = typo().labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    val total = quota.quotaBytes.coerceAtLeast(1L).toFloat()
    val videoFrac = ((quota.activeByCategoryBytes[MediaCategory.VIDEO] ?: 0L) / total).coerceIn(0f, 1f)
    val audioFrac = ((quota.activeByCategoryBytes[MediaCategory.AUDIO] ?: 0L) / total).coerceIn(0f, 1f)
    val imageFrac = ((quota.activeByCategoryBytes[MediaCategory.IMAGE] ?: 0L) / total).coerceIn(0f, 1f)
    val otherActive =
        (
            (quota.activeByCategoryBytes[MediaCategory.DOCUMENT] ?: 0L) +
                (quota.activeByCategoryBytes[MediaCategory.ARCHIVE] ?: 0L) +
                (quota.activeByCategoryBytes[MediaCategory.OTHER] ?: 0L)
        ) / total
    val trashFrac = (quota.trashedBytes / total).coerceIn(0f, 1f)
    val inFlightFrac = (quota.inFlightBytes / total).coerceIn(0f, 1f)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "${formatVaultBytes(quota.usedBytes)} of ${formatVaultBytes(quota.quotaBytes)}",
                style = typo().labelLarge.copy(fontWeight = FontWeight.SemiBold),
            )
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            ) {
                if (videoFrac > 0f) Box(Modifier.weight(videoFrac.coerceAtLeast(0.01f)).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
                if (audioFrac >
                    0f
                ) {
                    Box(Modifier.weight(audioFrac.coerceAtLeast(0.01f)).fillMaxHeight().background(MaterialTheme.colorScheme.secondary))
                }
                if (imageFrac >
                    0f
                ) {
                    Box(Modifier.weight(imageFrac.coerceAtLeast(0.01f)).fillMaxHeight().background(MaterialTheme.colorScheme.tertiary))
                }
                if (otherActive >
                    0f
                ) {
                    Box(Modifier.weight(otherActive.coerceAtLeast(0.01f)).fillMaxHeight().background(MaterialTheme.colorScheme.primaryContainer))
                }
                if (inFlightFrac >
                    0f
                ) {
                    Box(Modifier.weight(inFlightFrac.coerceAtLeast(0.01f)).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
                }
                if (trashFrac > 0f) Box(Modifier.weight(trashFrac.coerceAtLeast(0.01f)).fillMaxHeight().background(MaterialTheme.colorScheme.error))
                val usedRatio = (videoFrac + audioFrac + imageFrac + otherActive + inFlightFrac + trashFrac).coerceIn(0f, 1f)
                val freeRatio = (1f - usedRatio).coerceAtLeast(0.001f)
                Spacer(Modifier.weight(freeRatio))
            }
            Text(
                text = "${formatVaultBytes(quota.offlineCachedBytes)} offline · ${formatVaultBytes(quota.trashedBytes)} trash",
                style = typo().labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun sortLabel(sort: VaultSort): String =
    when (sort) {
        VaultSort.NAME_ASC -> "Name (A–Z)"
        VaultSort.NAME_DESC -> "Name (Z–A)"
        VaultSort.MODIFIED_DESC -> "Recently modified"
        VaultSort.SIZE_DESC -> "Largest first"
    }

private fun sectionLabel(section: VaultWorkspaceSection): String =
    when (section) {
        VaultWorkspaceSection.HOME -> "Home"
        VaultWorkspaceSection.RECENT -> "Recent"
        VaultWorkspaceSection.STARRED -> "Starred"
        VaultWorkspaceSection.OFFLINE -> "Offline"
        VaultWorkspaceSection.TRASH -> "Trash"
    }