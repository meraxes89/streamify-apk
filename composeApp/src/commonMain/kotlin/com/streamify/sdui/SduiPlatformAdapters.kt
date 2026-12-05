package com.streamify.sdui

import com.streamify.announcements.PinnedManifestSignatureVerifier
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.core.bundle.SduiBundleSource
import com.streamify.sdui.core.ports.SduiClockPort
import com.streamify.sdui.core.ports.SduiStringResPort

/**
 * Wall-clock adapter delegating to [sduiCurrentEpochMs] across Android, JVM, iOS, and WasmJS.
 */
class SystemSduiClockAdapter : SduiClockPort {
    override fun nowMs(): Long = sduiCurrentEpochMs()
}

/**
 * String-resource adapter mapping server-referenced resource keys to app-local strings.
 * Returns null when a key is unknown so [SduiTextResolver] falls back to server-provided text.
 */
class ComposeStringResAdapter(
    private val lookup: Map<String, String> = emptyMap(),
) : SduiStringResPort {
    override fun resolve(key: String, locale: String, args: List<String>): String? {
        val template = lookup[key] ?: return null
        if (args.isEmpty()) return template
        var resolved = template
        for (i in args.indices) {
            resolved = resolved.replace("%${i + 1}\$s", args[i])
        }
        return resolved
    }
}

/**
 * Static delivery and verification configuration for Streamify SDUI bundles, mirroring
 * [com.streamify.notifications.NotificationRuntimeConfig] (Edge CDN primary + GitHub raw
 * static fallback, pinned Ed25519 release public key).
 */
object SduiRuntimeConfig {
    const val HOME_SCREEN_ID: String = "home"
    const val DEFAULT_KEY_ID: String = "sdui-2026-primary"

    val DEFAULT_TRUSTED_KEYS: Map<String, ByteArray> by lazy {
        val raw = hexToBytesOrNull(PinnedManifestSignatureVerifier.PINNED_STREAMIFY_RELEASE_PUBKEY_HEX)
        if (raw != null && raw.size == 32) {
            mapOf(DEFAULT_KEY_ID to raw)
        } else {
            emptyMap()
        }
    }

    val DEFAULT_SOURCES: List<SduiBundleSource> = listOf(
        sourceFor(HOME_SCREEN_ID),
    )

    val DEFAULT_SHELL_CONFIG: ShellConfig = ShellConfig(
        schemaVersion = 1,
        deepLinkAllowlist = listOf(
            "home",
            "search",
            "library",
            "settings",
            "notifications",
            "analytics",
            "wrapped",
            "mix_for_you",
            "taste_calibration",
            "mood/*",
            "playlist/*",
            "album/*",
            "artist/*",
            "podcast/*",
            "browse/*",
        ),
        httpsOnly = true,
        circuitBreakerFailureThreshold = 3,
        telemetryCapacityPerMinute = 60,
    )

    fun sourceFor(screenId: String): SduiBundleSource = SduiBundleSource(
        screenId = screenId,
        primaryUrl = "https://sdui.streamify.app/v1/screens/$screenId.json",
        fallbackUrl = "https://raw.githubusercontent.com/meraxes89/streamify-apk/main/docs/sdui/screens/$screenId.json",
    )
}
