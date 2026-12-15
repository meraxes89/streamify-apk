package com.streamify.vault.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.streamify.vault.api.MediaCategory

/** Stock M3 type scale (incl. expressive emphasized roles); font-scale handled by the platform. */
val VaultTypography = Typography()

/** TeleDrive shape scale: 4 / 8 / 12 / 16 / 28 dp. */
val VaultShapes =
    Shapes(
        extraSmall = RoundedCornerShape(4.dp),
        small = RoundedCornerShape(8.dp),
        medium = RoundedCornerShape(12.dp),
        large = RoundedCornerShape(16.dp),
        extraLarge = RoundedCornerShape(28.dp),
    )

/** 8dp spacing grid (Findex Dimens pattern). */
object VaultDimens {
    val xxs = 2.dp
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    val xxxl = 48.dp
    val gutter = 16.dp
    val contentMaxWidth = 840.dp
    val minTouchTarget = 48.dp
}

/**
 * Vault entry point for theming. Intentionally plain [MaterialTheme] for now:
 * `MaterialExpressiveTheme`/`MotionScheme.expressive()` availability on the JetBrains
 * CMP material3 artifact is verified in phase 2 before adopting (RFC-008 risk list).
 */
@Composable
fun VaultTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) VaultDarkColorScheme else VaultLightColorScheme,
        typography = VaultTypography,
        shapes = VaultShapes,
        content = content,
    )
}

data class VaultTone(
    val container: Color,
    val content: Color,
)

/** Per-category tonal pairs derived from color roles (no hardcoded category hues). */
fun vaultCategoryTone(
    category: MediaCategory,
    colorScheme: ColorScheme,
): VaultTone =
    when (category) {
        MediaCategory.VIDEO -> VaultTone(colorScheme.tertiaryContainer, colorScheme.onTertiaryContainer)
        MediaCategory.AUDIO -> VaultTone(colorScheme.primaryContainer, colorScheme.onPrimaryContainer)
        MediaCategory.IMAGE -> VaultTone(colorScheme.secondaryContainer, colorScheme.onSecondaryContainer)
        MediaCategory.DOCUMENT -> VaultTone(colorScheme.surfaceContainerHighest, colorScheme.onSurfaceVariant)
        MediaCategory.ARCHIVE -> VaultTone(colorScheme.surfaceContainerHigh, colorScheme.onSurface)
        // surfaceContainer, not surfaceVariant: the pinned ladder sets
        // surfaceVariant == surfaceContainerHighest in BOTH schemes, which
        // collided with DOCUMENT (VaultThemeTest caught it).
        MediaCategory.OTHER -> VaultTone(colorScheme.surfaceContainer, colorScheme.onSurfaceVariant)
    }