package com.streamify.notifications.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.streamify.notifications.DeviceContext
import com.streamify.notifications.EvaluationPlan
import com.streamify.notifications.NotificationDiagnosticsSnapshot
import com.streamify.notifications.NotificationEvaluator
import com.streamify.notifications.NotificationPayload
import com.streamify.notifications.NotificationStore
import com.streamify.notifications.readNotificationPlatformHealth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
@Composable
fun NotificationDiagnosticsDialog(
    store: NotificationStore,
    deviceContext: DeviceContext,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf(NotificationDiagnosticsSnapshot()) }
    val health = remember { readNotificationPlatformHealth() }
    var draftJson by remember { mutableStateOf("") }
    var dryRunPlan by remember { mutableStateOf<EvaluationPlan?>(null) }
    var dryRunError by remember { mutableStateOf<String?>(null) }
    val json = remember { Json { ignoreUnknownKeys = true } }

    LaunchedEffect(store) {
        snapshot = store.getDiagnostics()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Notification Diagnostics (RFC-007)") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Sync & Trust",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                Text("Last Sync: ${snapshot.lastSyncAtEpochMs}", style = MaterialTheme.typography.bodySmall)
                Text("Origin: ${snapshot.lastSyncOrigin ?: "—"}", style = MaterialTheme.typography.bodySmall)
                Text("HTTP Status: ${snapshot.lastHttpStatus ?: "—"} | keyId: ${snapshot.verifiedKeyId ?: "—"}", style = MaterialTheme.typography.bodySmall)
                Text("Seq: ${snapshot.currentSeq} | Poll: ${snapshot.pollIntervalHours}h", style = MaterialTheme.typography.bodySmall)
                if (!snapshot.lastError.isNullOrBlank()) {
                    Text("Last Error: ${snapshot.lastError}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                HorizontalDivider()
                Text(
                    "OS Health",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                Text("Platform: ${health.platform} | OS Enabled: ${health.osPermissionGranted}", style = MaterialTheme.typography.bodySmall)
                Text("Standby Bucket: ${health.standbyBucket}", style = MaterialTheme.typography.bodySmall)
                Text("Muted Channels: ${health.mutedChannels.ifEmpty { setOf("none") }.joinToString()}", style = MaterialTheme.typography.bodySmall)

                HorizontalDivider()
                Text(
                    "Last AuditLog (${snapshot.lastAuditLog.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                if (snapshot.lastAuditLog.isEmpty()) {
                    Text("No audit entries recorded yet.", style = MaterialTheme.typography.bodySmall)
                } else {
                    snapshot.lastAuditLog.forEach { entry ->
                        val status = if (entry.accepted) "ACCEPTED" else "DROPPED"
                        Text(
                            "• ${entry.id}: $status (${entry.reason ?: "FIRE_NOW"})",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }

                HorizontalDivider()
                Text(
                    "Load Local Draft JSON (Dry-Run)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                OutlinedTextField(
                    value = draftJson,
                    onValueChange = { draftJson = it },
                    modifier = Modifier.fillMaxWidth().height(110.dp),
                    label = { Text("Notification payload JSON") },
                    placeholder = { Text("Paste NotificationPayload JSON...") },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            dryRunError = null
                            dryRunPlan = null
                            scope.launch {
                                runCatching {
                                    val payload = json.decodeFromString<NotificationPayload>(draftJson)
                                    val now = Clock.System.now()
                                    val nowMs = now.toEpochMilliseconds()
                                    val localNow = now.toLocalDateTime(TimeZone.currentSystemDefault())
                                    val todayEpochDay = localNow.date.toEpochDays().toLong()
                                    val currentState = store.getState(todayEpochDay)
                                    NotificationEvaluator.evaluate(
                                        manifest = payload,
                                        state = currentState,
                                        ctx = deviceContext.copy(
                                            notificationsEnabledByOs = health.osPermissionGranted,
                                            mutedChannels = health.mutedChannels,
                                        ),
                                        nowEpochMs = nowMs,
                                        localHour = localNow.hour,
                                    )
                                }.onSuccess { dryRunPlan = it }
                                    .onFailure {
                                        if (it is CancellationException) throw it
                                        dryRunError = it.message ?: "Invalid JSON"
                                    }
                            }
                        },
                    ) {
                        Text("Run Dry-Run")
                    }
                }

                if (dryRunError != null) {
                    Text("Parse Error: $dryRunError", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                dryRunPlan?.let { plan ->
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Dry-Run Result: fireNow=${plan.fireNow.map { it.id }}, deferTo=${plan.deferTo.map { it.item.id }}, cancel=${plan.cancelScheduledIds}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    plan.auditLog.forEach { entry ->
                        Text("  - ${entry.id}: accepted=${entry.accepted} reason=${entry.reason ?: "FIRE_NOW"}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        },
    )
}
