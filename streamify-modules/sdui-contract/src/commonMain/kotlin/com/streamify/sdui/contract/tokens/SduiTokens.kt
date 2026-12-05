/**
 * Wire-stable design token enums and the shared [SduiEdgeInsets] inset model.
 * Every constant carries an explicit lowercase [kotlinx.serialization.SerialName] so the JSON
 * wire format never depends on Kotlin identifier spelling.
 */
package com.streamify.sdui.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Typography ramp tokens resolved against the app's native type scale by the renderer.
 */
@Serializable
enum class TypoToken {
    @SerialName("display_large") DISPLAY_LARGE,
    @SerialName("display_medium") DISPLAY_MEDIUM,
    @SerialName("display_small") DISPLAY_SMALL,
    @SerialName("headline_large") HEADLINE_LARGE,
    @SerialName("headline_medium") HEADLINE_MEDIUM,
    @SerialName("headline_small") HEADLINE_SMALL,
    @SerialName("title_large") TITLE_LARGE,
    @SerialName("title_medium") TITLE_MEDIUM,
    @SerialName("title_small") TITLE_SMALL,
    @SerialName("body_large") BODY_LARGE,
    @SerialName("body_medium") BODY_MEDIUM,
    @SerialName("body_small") BODY_SMALL,
    @SerialName("label_large") LABEL_LARGE,
    @SerialName("label_medium") LABEL_MEDIUM,
    @SerialName("label_small") LABEL_SMALL,
}

/**
 * Semantic color roles: the Material baseline set plus Streamify SUCCESS/WARNING extensions.
 * Resolved against the active theme by the renderer; never raw color values on the wire.
 */
@Serializable
enum class ColorToken {
    @SerialName("primary") PRIMARY,
    @SerialName("on_primary") ON_PRIMARY,
    @SerialName("primary_container") PRIMARY_CONTAINER,
    @SerialName("on_primary_container") ON_PRIMARY_CONTAINER,
    @SerialName("secondary") SECONDARY,
    @SerialName("on_secondary") ON_SECONDARY,
    @SerialName("secondary_container") SECONDARY_CONTAINER,
    @SerialName("on_secondary_container") ON_SECONDARY_CONTAINER,
    @SerialName("tertiary") TERTIARY,
    @SerialName("on_tertiary") ON_TERTIARY,
    @SerialName("tertiary_container") TERTIARY_CONTAINER,
    @SerialName("on_tertiary_container") ON_TERTIARY_CONTAINER,
    @SerialName("error") ERROR,
    @SerialName("on_error") ON_ERROR,
    @SerialName("error_container") ERROR_CONTAINER,
    @SerialName("on_error_container") ON_ERROR_CONTAINER,
    @SerialName("background") BACKGROUND,
    @SerialName("on_background") ON_BACKGROUND,
    @SerialName("surface") SURFACE,
    @SerialName("on_surface") ON_SURFACE,
    @SerialName("surface_variant") SURFACE_VARIANT,
    @SerialName("on_surface_variant") ON_SURFACE_VARIANT,
    @SerialName("outline") OUTLINE,
    @SerialName("outline_variant") OUTLINE_VARIANT,
    @SerialName("inverse_surface") INVERSE_SURFACE,
    @SerialName("inverse_on_surface") INVERSE_ON_SURFACE,
    @SerialName("success") SUCCESS,
    @SerialName("on_success") ON_SUCCESS,
    @SerialName("warning") WARNING,
    @SerialName("on_warning") ON_WARNING,
    @SerialName("scrim") SCRIM,
}

/**
 * Discrete elevation levels mapped by the renderer to theme-appropriate shadow/tint treatments.
 */
@Serializable
enum class ElevationToken {
    @SerialName("none") NONE,
    @SerialName("level_1") LEVEL_1,
    @SerialName("level_2") LEVEL_2,
    @SerialName("level_3") LEVEL_3,
    @SerialName("level_4") LEVEL_4,
    @SerialName("level_5") LEVEL_5,
}

/**
 * Artwork clipping shapes; the renderer resolves each token to concrete corner geometry.
 */
@Serializable
enum class ArtworkShapeToken {
    @SerialName("square") SQUARE,
    @SerialName("rounded_small") ROUNDED_SMALL,
    @SerialName("rounded_medium") ROUNDED_MEDIUM,
    @SerialName("rounded_large") ROUNDED_LARGE,
    @SerialName("circle") CIRCLE,
    @SerialName("stadium") STADIUM,
}

/**
 * Text truncation strategy applied once a bounded text's line limit is exceeded.
 */
@Serializable
enum class SduiTextOverflow {
    @SerialName("clip") CLIP,
    @SerialName("ellipsis") ELLIPSIS,
    @SerialName("fade") FADE,
}

/**
 * Cross-axis alignment of children inside a layout container.
 */
@Serializable
enum class SduiAlignment {
    @SerialName("start") START,
    @SerialName("center") CENTER,
    @SerialName("end") END,
    @SerialName("stretch") STRETCH,
}

/**
 * How artwork fills (or letterboxes) its layout bounds.
 */
@Serializable
enum class SduiContentScale {
    @SerialName("fit") FIT,
    @SerialName("crop") CROP,
    @SerialName("fill_bounds") FILL_BOUNDS,
}

/**
 * Direction of a linear gradient sweep for composite containers such as GradientBanner.
 */
@Serializable
enum class SduiGradientDirection {
    @SerialName("horizontal") HORIZONTAL,
    @SerialName("vertical") VERTICAL,
    @SerialName("diagonal") DIAGONAL,
}

/**
 * Logical (RTL-aware) dp insets: [start]/[end] mirror under right-to-left layouts while
 * [top]/[bottom] remain physical.
 */
@Serializable
data class SduiEdgeInsets(
    val start: Int = 0,
    val top: Int = 0,
    val end: Int = 0,
    val bottom: Int = 0,
)
