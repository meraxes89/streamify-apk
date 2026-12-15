package com.streamify.vault.ui.shell

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.streamify.vault.api.MediaCategory
import com.streamify.vault.ui.model.VaultUiQuota
import com.streamify.vault.ui.model.VaultUiSection
import com.streamify.vault.ui.theme.VaultDimens
import com.streamify.vault.ui.theme.vaultCategoryTone
import com.streamify.vault.ui.util.formatVaultUiBytes
import com.streamify.vault.ui.util.vaultCategoryLabel
import com.streamify.vault.ui.util.vaultSectionGlyph
import com.streamify.vault.ui.util.vaultSectionLabel

/**
 * Collapsible quick-access rail (236dp ↔ 72dp, animated). Sits on its own
 * `surfaceContainerLow` container with a hairline divider — the tonal separation
 * the old transparent rail lacked. Collapse state is owned by the caller (VM);
 * persistence lands with the phase-2 settings adapter.
 */
@Composable
fun VaultSectionRail(
    section: VaultUiSection,
    collapsed: Boolean,
    quota: VaultUiQuota?,
    onSectionSelected: (VaultUiSection) -> Unit,
    onToggleCollapsed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val width by animateDpAsState(
        targetValue = if (collapsed) 72.dp else 236.dp,
        label = "vaultRailWidth",
    )
    Row(modifier = modifier.width(width).fillMaxHeight()) {
        Surface(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier.padding(VaultDimens.md),
                verticalArrangement = Arrangement.spacedBy(VaultDimens.xs),
            ) {
                RailHeader(collapsed = collapsed, onToggleCollapsed = onToggleCollapsed)
                Spacer(Modifier.height(VaultDimens.md))
                VaultUiSection.entries.forEach { entry ->
                    RailEntry(
                        section = entry,
                        selected = entry == section,
                        collapsed = collapsed,
                        onClick = { onSectionSelected(entry) },
                    )
                }
                Spacer(Modifier.weight(1f))
                if (!collapsed) {
                    VaultRailQuotaCard(quota = quota)
                }
            }
        }
        Box(
            modifier =
                Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.outlineVariant),
        )
    }
}

@Composable
private fun RailHeader(
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!collapsed) {
            Text(
                text = "Vault",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
        }
        Surface(
            onClick = onToggleCollapsed,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            modifier =
                Modifier
                    .size(VaultDimens.minTouchTarget)
                    .semantics {
                        contentDescription = if (collapsed) "Expand sidebar" else "Collapse sidebar"
                    },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = if (collapsed) "›" else "‹",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RailEntry(
    section: VaultUiSection,
    selected: Boolean,
    collapsed: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        tonalElevation = 0.dp,
        modifier =
            Modifier
                .fillMaxWidth()
                .semantics {
                    this.selected = selected
                    role = Role.Tab
                    contentDescription = vaultSectionLabel(section)
                },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = VaultDimens.md, vertical = VaultDimens.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(VaultDimens.md),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (selected) {
                                MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.12f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                        ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = vaultSectionGlyph(section),
                    style = MaterialTheme.typography.bodyMedium,
                    color =
                        if (selected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
            if (!collapsed) {
                Text(
                    text = vaultSectionLabel(section),
                    style =
                        MaterialTheme.typography.labelLarge.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                    color =
                        if (selected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun VaultRailQuotaCard(quota: VaultUiQuota?) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(VaultDimens.md),
            verticalArrangement = Arrangement.spacedBy(VaultDimens.sm),
        ) {
            if (quota == null) {
                Text(
                    text = "Loading storage…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }
            Text(
                text = "${formatVaultUiBytes(quota.usedBytes)} of ${formatVaultUiBytes(quota.totalBytes)}",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val fraction =
                if (quota.totalBytes > 0L) {
                    (quota.usedBytes.toFloat() / quota.totalBytes.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
            LinearProgressIndicator(
                progress = { fraction },
                color =
                    if (fraction >= 0.9f) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                modifier = Modifier.fillMaxWidth(),
            )
            if (fraction >= 0.9f) {
                Text(
                    text = "Almost full — free space or empty the trash",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            quota.byCategoryBytes.entries
                .filter { it.value > 0L }
                .forEach { (category, bytes) ->
                    QuotaLegendLine(category = category, bytes = bytes)
                }
            Text(
                text = "${formatVaultUiBytes(quota.offlineBytes)} offline · ${formatVaultUiBytes(quota.trashBytes)} trash",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun QuotaLegendLine(
    category: MediaCategory,
    bytes: Long,
) {
    val tone = vaultCategoryTone(category, MaterialTheme.colorScheme)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(VaultDimens.xs),
    ) {
        Box(
            modifier =
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(tone.container),
        )
        Text(
            text = "${vaultCategoryLabel(category)} ${formatVaultUiBytes(bytes)}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}