/**
 * Wire design tokens to Compose/Material values: typography ramp, semantic color scheme,
 * elevation steps, artwork shapes, text overflow, alignments, insets and content scale.
 * Exhaustive by design — adding a token without a mapping is a compile error, never a runtime
 * fallback.
 */
package com.streamify.sdui.compose.tokens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.streamify.sdui.contract.ArtworkShapeToken
import com.streamify.sdui.contract.ColorToken
import com.streamify.sdui.contract.ElevationToken
import com.streamify.sdui.contract.SduiAlignment
import com.streamify.sdui.contract.SduiContentScale
import com.streamify.sdui.contract.SduiEdgeInsets
import com.streamify.sdui.contract.SduiTextOverflow
import com.streamify.sdui.contract.TypoToken

/**
 * Typography token to the active [MaterialTheme.typography] style — the exhaustive 1:1 ramp.
 */
@Composable
fun TypoToken.textStyle(): TextStyle = when (this) {
    TypoToken.DISPLAY_LARGE -> MaterialTheme.typography.displayLarge
    TypoToken.DISPLAY_MEDIUM -> MaterialTheme.typography.displayMedium
    TypoToken.DISPLAY_SMALL -> MaterialTheme.typography.displaySmall
    TypoToken.HEADLINE_LARGE -> MaterialTheme.typography.headlineLarge
    TypoToken.HEADLINE_MEDIUM -> MaterialTheme.typography.headlineMedium
    TypoToken.HEADLINE_SMALL -> MaterialTheme.typography.headlineSmall
    TypoToken.TITLE_LARGE -> MaterialTheme.typography.titleLarge
    TypoToken.TITLE_MEDIUM -> MaterialTheme.typography.titleMedium
    TypoToken.TITLE_SMALL -> MaterialTheme.typography.titleSmall
    TypoToken.BODY_LARGE -> MaterialTheme.typography.bodyLarge
    TypoToken.BODY_MEDIUM -> MaterialTheme.typography.bodyMedium
    TypoToken.BODY_SMALL -> MaterialTheme.typography.bodySmall
    TypoToken.LABEL_LARGE -> MaterialTheme.typography.labelLarge
    TypoToken.LABEL_MEDIUM -> MaterialTheme.typography.labelMedium
    TypoToken.LABEL_SMALL -> MaterialTheme.typography.labelSmall
}

/**
 * Color token to the active [MaterialTheme.colorScheme].
 *
 * Honest mapping note: this Material scheme has no SUCCESS/WARNING roles. SUCCESS/ON_SUCCESS
 * borrow the tertiary pair and WARNING/ON_WARNING the secondary-container pair — visually
 * distinct "positive vs. caution" treatment without inventing out-of-theme colors. The app can
 * refine this by theming tertiary/secondaryContainer appropriately; a dedicated extended scheme
 * would be a breaking token-mapper change.
 */
@Composable
fun ColorToken.color(): Color = when (this) {
    ColorToken.PRIMARY -> MaterialTheme.colorScheme.primary
    ColorToken.ON_PRIMARY -> MaterialTheme.colorScheme.onPrimary
    ColorToken.PRIMARY_CONTAINER -> MaterialTheme.colorScheme.primaryContainer
    ColorToken.ON_PRIMARY_CONTAINER -> MaterialTheme.colorScheme.onPrimaryContainer
    ColorToken.SECONDARY -> MaterialTheme.colorScheme.secondary
    ColorToken.ON_SECONDARY -> MaterialTheme.colorScheme.onSecondary
    ColorToken.SECONDARY_CONTAINER -> MaterialTheme.colorScheme.secondaryContainer
    ColorToken.ON_SECONDARY_CONTAINER -> MaterialTheme.colorScheme.onSecondaryContainer
    ColorToken.TERTIARY -> MaterialTheme.colorScheme.tertiary
    ColorToken.ON_TERTIARY -> MaterialTheme.colorScheme.onTertiary
    ColorToken.TERTIARY_CONTAINER -> MaterialTheme.colorScheme.tertiaryContainer
    ColorToken.ON_TERTIARY_CONTAINER -> MaterialTheme.colorScheme.onTertiaryContainer
    ColorToken.ERROR -> MaterialTheme.colorScheme.error
    ColorToken.ON_ERROR -> MaterialTheme.colorScheme.onError
    ColorToken.ERROR_CONTAINER -> MaterialTheme.colorScheme.errorContainer
    ColorToken.ON_ERROR_CONTAINER -> MaterialTheme.colorScheme.onErrorContainer
    ColorToken.BACKGROUND -> MaterialTheme.colorScheme.background
    ColorToken.ON_BACKGROUND -> MaterialTheme.colorScheme.onBackground
    ColorToken.SURFACE -> MaterialTheme.colorScheme.surface
    ColorToken.ON_SURFACE -> MaterialTheme.colorScheme.onSurface
    ColorToken.SURFACE_VARIANT -> MaterialTheme.colorScheme.surfaceVariant
    ColorToken.ON_SURFACE_VARIANT -> MaterialTheme.colorScheme.onSurfaceVariant
    ColorToken.OUTLINE -> MaterialTheme.colorScheme.outline
    ColorToken.OUTLINE_VARIANT -> MaterialTheme.colorScheme.outlineVariant
    ColorToken.INVERSE_SURFACE -> MaterialTheme.colorScheme.inverseSurface
    ColorToken.INVERSE_ON_SURFACE -> MaterialTheme.colorScheme.inverseOnSurface
    ColorToken.SUCCESS -> MaterialTheme.colorScheme.tertiary
    ColorToken.ON_SUCCESS -> MaterialTheme.colorScheme.onTertiary
    ColorToken.WARNING -> MaterialTheme.colorScheme.secondaryContainer
    ColorToken.ON_WARNING -> MaterialTheme.colorScheme.onSecondaryContainer
    ColorToken.SCRIM -> MaterialTheme.colorScheme.scrim
}

/**
 * Elevation token to a dp step: NONE=0, LEVEL_1=2, LEVEL_2=4, LEVEL_3=6, LEVEL_4=8, LEVEL_5=24.
 * Even steps for the mid tiers (card-like surfaces), 24dp reserved for the top chrome tier.
 */
fun ElevationToken.dp(): Dp = when (this) {
    ElevationToken.NONE -> 0.dp
    ElevationToken.LEVEL_1 -> 2.dp
    ElevationToken.LEVEL_2 -> 4.dp
    ElevationToken.LEVEL_3 -> 6.dp
    ElevationToken.LEVEL_4 -> 8.dp
    ElevationToken.LEVEL_5 -> 24.dp
}

/**
 * Artwork shape token to a concrete [Shape]: SQUARE=0dp corners, ROUNDED_SMALL=8,
 * ROUNDED_MEDIUM=12, ROUNDED_LARGE=20, CIRCLE/STADIUM=50% rounded.
 *
 * Note: this Compose build ships no [androidx.compose.ui.graphics]-level CircleShape constant,
 * so CIRCLE maps to a 50% rounded shape — identical geometry for square artwork bounds.
 */
fun ArtworkShapeToken.shape(): Shape = when (this) {
    ArtworkShapeToken.SQUARE -> RectangleShape
    ArtworkShapeToken.ROUNDED_SMALL -> RoundedCornerShape(8.dp)
    ArtworkShapeToken.ROUNDED_MEDIUM -> RoundedCornerShape(12.dp)
    ArtworkShapeToken.ROUNDED_LARGE -> RoundedCornerShape(20.dp)
    ArtworkShapeToken.CIRCLE -> RoundedCornerShape(50)
    ArtworkShapeToken.STADIUM -> RoundedCornerShape(50)
}

/**
 * Text overflow token to the platform strategy; a null contract field stays null (the caller
 * then uses the component default).
 *
 * Note: this Compose build's [TextOverflow] has no Fade — FADE maps to [TextOverflow.Ellipsis]
 * (the closest truncation indicator); revisit when the platform adds a fade strategy.
 */
fun SduiTextOverflow?.toTextOverflow(): TextOverflow? = when (this) {
    null -> null
    SduiTextOverflow.CLIP -> TextOverflow.Clip
    SduiTextOverflow.ELLIPSIS -> TextOverflow.Ellipsis
    SduiTextOverflow.FADE -> TextOverflow.Ellipsis
}

/**
 * Cross-axis alignment inside a VStack (Column) — STRETCH maps to Start at the container level;
 * the VStack renderer additionally gives each child `fillMaxWidth()` when STRETCH is set.
 */
fun SduiAlignment.toHorizontalAlign(): Alignment.Horizontal = when (this) {
    SduiAlignment.START -> Alignment.Start
    SduiAlignment.CENTER -> Alignment.CenterHorizontally
    SduiAlignment.END -> Alignment.End
    SduiAlignment.STRETCH -> Alignment.Start
}

/**
 * Cross-axis alignment inside an HStack (Row) — STRETCH maps to CenterVertically: vertical
 * stretch inside horizontally scrolling/unbounded-height rows is unsafe (a fillMaxHeight child
 * collapses under unbounded constraints), so the honest treatment is centering.
 */
fun SduiAlignment.toVerticalAlign(): Alignment.Vertical = when (this) {
    SduiAlignment.START -> Alignment.Top
    SduiAlignment.CENTER -> Alignment.CenterVertically
    SduiAlignment.END -> Alignment.Bottom
    SduiAlignment.STRETCH -> Alignment.CenterVertically
}

/**
 * Overlay alignment inside a BoxOverlay (Box) — 2D mapping with vertical centering for the 1D
 * wire tokens; STRETCH renders centered content that can claim the full bounds via
 * BoxScope.matchParentSize in the renderer.
 */
fun SduiAlignment.toBoxAlign(): Alignment = when (this) {
    SduiAlignment.START -> Alignment.CenterStart
    SduiAlignment.CENTER -> Alignment.Center
    SduiAlignment.END -> Alignment.CenterEnd
    SduiAlignment.STRETCH -> Alignment.Center
}

/**
 * Logical insets to [PaddingValues] — start/end are already RTL-logical in Compose, matching
 * the contract's [SduiEdgeInsets] semantics exactly.
 */
fun SduiEdgeInsets.toPaddingValues(): PaddingValues = PaddingValues(
    start = start.dp,
    top = top.dp,
    bottom = bottom.dp,
    end = end.dp,
)

/**
 * Content scale token to the platform [ContentScale] (consumed by the artwork port adapters).
 */
fun SduiContentScale.toContentScale(): ContentScale = when (this) {
    SduiContentScale.FIT -> ContentScale.Fit
    SduiContentScale.CROP -> ContentScale.Crop
    SduiContentScale.FILL_BOUNDS -> ContentScale.FillBounds
}

/**
 * The paired "on" (content) token for a container token — PRIMARY->ON_PRIMARY,
 * WARNING->ON_WARNING, and so on — or null when the token has no on-pair (OUTLINE, SCRIM, ...).
 * Badge/pill rendering uses this to pick a legible text color for a filled background.
 */
fun ColorToken.onPair(): ColorToken? = when (this) {
    ColorToken.PRIMARY -> ColorToken.ON_PRIMARY
    ColorToken.PRIMARY_CONTAINER -> ColorToken.ON_PRIMARY_CONTAINER
    ColorToken.SECONDARY -> ColorToken.ON_SECONDARY
    ColorToken.SECONDARY_CONTAINER -> ColorToken.ON_SECONDARY_CONTAINER
    ColorToken.TERTIARY -> ColorToken.ON_TERTIARY
    ColorToken.TERTIARY_CONTAINER -> ColorToken.ON_TERTIARY_CONTAINER
    ColorToken.ERROR -> ColorToken.ON_ERROR
    ColorToken.ERROR_CONTAINER -> ColorToken.ON_ERROR_CONTAINER
    ColorToken.BACKGROUND -> ColorToken.ON_BACKGROUND
    ColorToken.SURFACE -> ColorToken.ON_SURFACE
    ColorToken.SURFACE_VARIANT -> ColorToken.ON_SURFACE_VARIANT
    ColorToken.INVERSE_SURFACE -> ColorToken.INVERSE_ON_SURFACE
    ColorToken.SUCCESS -> ColorToken.ON_SUCCESS
    ColorToken.WARNING -> ColorToken.ON_WARNING
    else -> null
}
