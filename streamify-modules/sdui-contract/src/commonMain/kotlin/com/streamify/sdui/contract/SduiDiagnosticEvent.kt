/**
 * Structured runtime diagnostics emitted through the telemetry port: what went wrong (or
 * right) while fetching, validating, patching and rendering server-driven screens.
 */
package com.streamify.sdui.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Diagnostic importance; ERROR entries indicate user-visible fallbacks or dropped payloads.
 */
@Serializable
enum class SduiDiagnosticSeverity {
    @SerialName("info") INFO,
    @SerialName("warn") WARN,
    @SerialName("error") ERROR,
}

/**
 * Closed diagnostic taxonomy: validation and signature rejections, bundle lifecycle (expiry,
 * replay, fetch), patch and pagination failures, render fallbacks, circuit-breaker state
 * transitions (CIRCUIT_OPENED/CIRCUIT_RESET), kill-switch engagement (KILL_SWITCH_ENGAGED),
 * preloader warmth (PRELOADER_WARMED), experiment assignment (EXPERIMENT_ASSIGNED) and
 * trigger rate limiting (TRIGGER_SUPPRESSED).
 */
@Serializable
enum class SduiDiagnosticEventType {
    @SerialName("validation_failed") VALIDATION_FAILED,
    @SerialName("signature_rejected") SIGNATURE_REJECTED,
    @SerialName("expired_bundle") EXPIRED_BUNDLE,
    @SerialName("replay_detected") REPLAY_DETECTED,
    @SerialName("fetch_failed") FETCH_FAILED,
    @SerialName("patch_rejected") PATCH_REJECTED,
    @SerialName("render_fallback") RENDER_FALLBACK,
    @SerialName("pagination_failed") PAGINATION_FAILED,
    @SerialName("circuit_opened") CIRCUIT_OPENED,
    @SerialName("circuit_reset") CIRCUIT_RESET,
    @SerialName("kill_switch_engaged") KILL_SWITCH_ENGAGED,
    @SerialName("preloader_warmed") PRELOADER_WARMED,
    @SerialName("experiment_assigned") EXPERIMENT_ASSIGNED,
    @SerialName("trigger_suppressed") TRIGGER_SUPPRESSED,
}

/**
 * One diagnostic occurrence. Deliberately carries no timestamp — stamping is the telemetry
 * port's job so the contract stays clock-free.
 *
 * @property type what happened.
 * @property severity importance tier.
 * @property screenId affected screen when known.
 * @property message human-readable summary for logs.
 * @property details flat string context (ids, revisions, error classes).
 */
@Serializable
data class SduiDiagnosticEvent(
    val type: SduiDiagnosticEventType,
    val severity: SduiDiagnosticSeverity = SduiDiagnosticSeverity.WARN,
    val screenId: String? = null,
    val message: String? = null,
    val details: Map<String, String> = emptyMap(),
)
