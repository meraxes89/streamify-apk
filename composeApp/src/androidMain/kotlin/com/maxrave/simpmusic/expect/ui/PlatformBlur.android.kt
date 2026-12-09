package com.maxrave.simpmusic.expect.ui

import android.os.Build

// Modifier.blur is backed by RenderEffect, added in API 31 (Android 12, VERSION_CODES.S). Below
// that the modifier is a documented no-op — but every lyrics/backdrop surface now has a
// pre-blurred fallback for API 26-30 (#538 P2/P4), so the style itself is supported on all
// of Android 8+; only the live pass is gated (see isLiveRenderEffectBlurSupported).
actual fun isLyricsBlurSupported(): Boolean = true

actual fun isLiveRenderEffectBlurSupported(): Boolean = isLiveRenderEffectBlurSupportedForSdk(Build.VERSION.SDK_INT)