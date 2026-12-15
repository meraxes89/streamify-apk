package com.streamify.vault.ui.files

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.ui.VaultUiState
import com.streamify.vault.ui.model.VaultUiItem
import com.streamify.vault.ui.model.VaultUiSection
import com.streamify.vault.ui.theme.VaultDimens
import com.streamify.vault.ui.theme.vaultCategoryTone
import com.streamify.vault.ui.util.formatVaultUiBytes
import com.streamify.vault.ui.util.vaultCategoryLabel
import com.streamify.vault.ui.util.vaultSectionLabel

/**
 * Phase-1 files browser: sticky opaque header (search placeholder + sync line +
 * breadcrumb + category chips in ONE `surfaceContainerHigh` surface, in layout
 * flow — never overlaying content) above a tonal grid. Category filtering is
 * local screen state until the phase-2 repository adapter owns queries.
 */
@Composable
fun VaultFilesScreen(
    state: VaultUiState,
    onToggleStarred: (VaultUiItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedCategory by remember { mutableStateOf<MediaCategory?>(null) }
    val visibleItems =
        remember(state.items, selectedCategory) {
            if (selectedCategory == null) {
                state.items
            } else {
                state.items.filter { it.isFolder || it.category == selectedCategory }
            }
        }

    Column(modifier = modifier.fillMaxSize()) {
        VaultFilesHeader(
            section = state.section,
            syncLabel = state.syncLabel,
            selectedCategory = selectedCategory,
            onCategorySelected = { selectedCategory = it },
        )
        when {
            state.isLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            visibleItems.isEmpty() -> {
                VaultFilesEmptyState(section = state.section)
            }
            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 120.dp),
                    contentPadding = PaddingValues(VaultDimens.lg),
                    horizontalArrangement = Arrangement.spacedBy(VaultDimens.md),
                    verticalArrangement = Arrangement.spacedBy(VaultDimens.md),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(visibleItems, key = { it.id }) { item ->
                        VaultItemCell(
                            item = item,
                            onToggleStarred = { onToggleStarred(item) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultFilesHeader(
    section: VaultUiSection,
    syncLabel: String?,
    selectedCategory: MediaCategory?,
    onCategorySelected: (MediaCategory?) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        shadowElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = VaultDimens.lg, vertical = VaultDimens.sm),
            verticalArrangement = Arrangement.spacedBy(VaultDimens.sm),
        ) {
            // Search pill placeholder (query wiring lands in phase 2 slice 2.5).
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(VaultDimens.minTouchTarget)
                        .semantics { contentDescription = "Search Vault" },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = VaultDimens.lg),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Search Vault offline...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            if (syncLabel != null) {
                Text(
                    text = syncLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "My Vault",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "  ›  ",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = vaultSectionLabel(section),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(VaultDimens.sm),
            ) {
                MediaCategory.entries.forEach { category ->
                    FilterChip(
                        selected = selectedCategory == category,
                        onClick = { onCategorySelected(if (selectedCategory == category) null else category) },
                        label = { Text(vaultCategoryLabel(category)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultItemCell(
    item: VaultUiItem,
    onToggleStarred: () -> Unit,
) {
    val tone = vaultCategoryTone(item.category, MaterialTheme.colorScheme)
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(VaultDimens.md)) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1.4f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(tone.container),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = vaultItemMonogram(item),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = tone.content,
                )
            }
            Spacer(Modifier.height(VaultDimens.sm))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onToggleStarred) {
                    Text(
                        text = if (item.isStarred) "★" else "☆",
                        style = MaterialTheme.typography.titleMedium,
                        color =
                            if (item.isStarred) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                    )
                }
            }
            Text(
                text =
                    if (item.isFolder) {
                        vaultCategoryLabel(item.category)
                    } else {
                        "${formatVaultUiBytes(item.sizeBytes)} · ${vaultCategoryLabel(item.category)}"
                    },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun VaultFilesEmptyState(section: VaultUiSection) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier =
                    Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = vaultSectionLabel(section).take(1),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(VaultDimens.md))
            Text(
                text = "No files here yet",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(VaultDimens.xs))
            Text(
                text = "Upload files or create an encrypted folder to get started.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun vaultItemMonogram(item: VaultUiItem): String {
    if (item.isFolder) {
        return item.name
            .split(' ', '_', '-')
            .filter { it.isNotBlank() }
            .take(2)
            .joinToString("") { it.take(1) }
            .uppercase()
            .ifBlank { "▭" }
    }
    val ext = item.name.substringAfterLast('.', "").uppercase()
    return ext.ifBlank { vaultCategoryLabel(item.category).take(3).uppercase() }
}