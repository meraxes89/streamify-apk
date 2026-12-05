/**
 * Shell configuration delivered alongside bundles: the shared runtime knobs (route allowlist,
 * transport security, kill switch, circuit breaker, telemetry capacity) the server can tune
 * without shipping an app update.
 */
package com.streamify.sdui.contract

import kotlinx.serialization.Serializable

/**
 * Runtime-wide configuration for the SDUI shell.
 *
 * [deepLinkAllowlist] entries are exact route ids (e.g. "home") or prefix patterns — a trailing
 * star segment (e.g. "playlist" + star) matches any route under that prefix. The allowlist is
 * closed: an empty list permits no routes, so the server must ship explicit entries for every
 * [SduiAction.Navigate] target a document may use (validator rule). [httpsOnly] restricts
 * [SduiAction.OpenUrl] targets to https URLs.
 */
/**
 * Parameterized route template for [ShellConfig.routeTemplates], e.g. `"artist/{id}"` or
 * `"streamify://artist/{id}"`. Every `{param}` placeholder must match [paramPattern].
 */
@Serializable
data class SduiRouteTemplate(
    val pattern: String,
    val paramPattern: String = """^[A-Za-z0-9_-]{1,64}$""",
)

@Serializable
data class ShellConfig(
    val schemaVersion: Int = 1,
    val deepLinkAllowlist: List<String> = emptyList(),
    val routeTemplates: List<SduiRouteTemplate> = emptyList(),
    val httpsOnly: Boolean = true,
    val killSwitch: SduiKillSwitch = SduiKillSwitch(),
    val circuitBreakerFailureThreshold: Int = 3,
    val telemetryCapacityPerMinute: Int = 60,
)
