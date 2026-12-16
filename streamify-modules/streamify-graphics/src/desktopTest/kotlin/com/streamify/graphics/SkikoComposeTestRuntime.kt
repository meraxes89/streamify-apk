package com.streamify.graphics

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import org.junit.BeforeClass

/**
 * Registers the Skiko Compose implementations (graphics + text) that the
 * desktop runtime installs when a Compose window starts.
 *
 * Compose 1.13 resolves Path/Paint/Canvas/... through PlatformGraphicsRegistry
 * on non-Android targets. Plain JVM tests never start a Compose window, so
 * without this any test touching a graphics-backed class (for example the
 * engines' static/instance Path fields) fails with ExceptionInInitializerError
 * followed by NoClassDefFoundError for the poisoned class.
 *
 * Registration is idempotent, so inheriting this from several test classes is
 * safe.
 */
@OptIn(InternalComposeUiApi::class)
internal open class SkikoComposeTestRuntime {
    companion object {
        @JvmStatic
        @BeforeClass
        fun registerSkikoComposeImplementationForTests() {
            registerSkikoComposeImplementation()
        }
    }
}
