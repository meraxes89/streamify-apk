/**
 * Native diagnostics card: renders a [SduiDiagnosticsSnapshot] (module version, hot cache,
 * cached bundles, telemetry counters, poisoned revisions, recent events) with the two reset
 * actions. Dev-facing surface — labels are English literals by design.
 */
package com.streamify.sdui.compose.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.streamify.sdui.contract.SduiDiagnosticSeverity
import com.streamify.sdui.core.diagnostics.SduiDiagnosticsSnapshot

/**
 * In-app SDUI diagnostics card.
 *
 * Rows:
 * 1. Header ("SDUI Diagnostics") + module version.
 * 2. Status line: hot cache entries, cached bundle count, telemetry counters
 *    (emitted/dropped/deduped).
 * 3. Poisoned revisions (circuit-breaker keys at/above the failure threshold) as stadium badges.
 * 4. Recent events (oldest first) in a capped-height scrollable monospace list — one row per
 *    event as `TYPE severity screenId message`, error rows tinted with the theme error color.
 * 5. Actions: "Reset SDUI Cache" and "Reset Promos & Nudges" — the host wires them to the
 *    bundle-cache reset and the trigger-engine reset respectively.
 *
 * @param snapshot point-in-time diagnostics (from SduiDiagnosticsCollector.snapshot()).
 * @param onResetSduiCache resets the verified bundle cache (persisted blobs + hot cache).
 * @param onResetPromosAndNudges resets the trigger engine (promos/nudges rate-limit state).
 */
@Composable
fun SduiDiagnosticsCard(
    snapshot: SduiDiagnosticsSnapshot,
    onResetSduiCache: () -> Unit,
    onResetPromosAndNudges: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "SDUI Diagnostics",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "module ${snapshot.moduleVersion} · hot cache ${snapshot.hotCacheEntries}" +
                    " · bundles ${snapshot.cachedBundles.size}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val stats = snapshot.telemetryStats
            Text(
                text = "telemetry emitted=${stats.emitted} dropped=${stats.dropped} deduped=${stats.deduped}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (snapshot.poisonedRevisions.isNotEmpty()) {
                Text(
                    text = "Poisoned revisions",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                for (revisionIndex in snapshot.poisonedRevisions.indices) {
                    SduiPoisonBadge(snapshot.poisonedRevisions[revisionIndex])
                }
            }

            if (snapshot.recentEvents.isNotEmpty()) {
                Text(
                    text = "Recent events (${snapshot.recentEvents.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Column(
                    modifier = Modifier
                        .heightIn(max = 240.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (eventIndex in snapshot.recentEvents.indices) {
                        val event = snapshot.recentEvents[eventIndex]
                        Text(
                            text = buildString {
                                append(event.type.name)
                                append(' ')
                                append(event.severity.name.lowercase())
                                if (event.screenId != null) {
                                    append(' ')
                                    append(event.screenId)
                                }
                                if (!event.message.isNullOrEmpty()) {
                                    append(' ')
                                    append(event.message)
                                }
                            },
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = if (event.severity == SduiDiagnosticSeverity.ERROR) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onResetSduiCache) {
                    Text(text = "Reset SDUI Cache")
                }
                OutlinedButton(onClick = onResetPromosAndNudges) {
                    Text(text = "Reset Promos & Nudges")
                }
            }
        }
    }
}

/** One poisoned-revision badge: stadium pill in the error-container family. */
@Composable
private fun SduiPoisonBadge(revision: String) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Text(
            text = revision,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}
