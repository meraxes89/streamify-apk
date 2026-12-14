package com.maxrave.simpmusic.expect.ui

import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.app_icon_amber
import simpmusic.composeapp.generated.resources.app_icon_crimson
import simpmusic.composeapp.generated.resources.app_icon_cyan
import simpmusic.composeapp.generated.resources.app_icon_default
import simpmusic.composeapp.generated.resources.app_icon_emerald
import simpmusic.composeapp.generated.resources.app_icon_monochrome
import simpmusic.composeapp.generated.resources.app_icon_obsidian
import simpmusic.composeapp.generated.resources.app_icon_preview_amber
import simpmusic.composeapp.generated.resources.app_icon_preview_crimson
import simpmusic.composeapp.generated.resources.app_icon_preview_cyan
import simpmusic.composeapp.generated.resources.app_icon_preview_default
import simpmusic.composeapp.generated.resources.app_icon_preview_emerald
import simpmusic.composeapp.generated.resources.app_icon_preview_monochrome
import simpmusic.composeapp.generated.resources.app_icon_preview_obsidian
import simpmusic.composeapp.generated.resources.app_icon_preview_violet
import simpmusic.composeapp.generated.resources.app_icon_violet

/**
 * Switchable home-screen launcher icon variants backed by `<activity-alias>`
 * entries on Android. [alias] matches the manifest alias suffix under
 * `com.maxrave.simpmusic`.
 */
enum class AppIconVariant(
    val alias: String,
    val labelRes: StringResource,
    val previewRes: DrawableResource,
) {
    Default("LauncherDefault", Res.string.app_icon_default, Res.drawable.app_icon_preview_default),
    Obsidian("LauncherObsidian", Res.string.app_icon_obsidian, Res.drawable.app_icon_preview_obsidian),
    Monochrome("LauncherMonochrome", Res.string.app_icon_monochrome, Res.drawable.app_icon_preview_monochrome),
    Cyan("LauncherCyan", Res.string.app_icon_cyan, Res.drawable.app_icon_preview_cyan),
    Violet("LauncherViolet", Res.string.app_icon_violet, Res.drawable.app_icon_preview_violet),
    Crimson("LauncherCrimson", Res.string.app_icon_crimson, Res.drawable.app_icon_preview_crimson),
    Emerald("LauncherEmerald", Res.string.app_icon_emerald, Res.drawable.app_icon_preview_emerald),
    Amber("LauncherAmber", Res.string.app_icon_amber, Res.drawable.app_icon_preview_amber),
}

internal data class AppIconComponentUpdate(
    val alias: String,
    val enable: Boolean,
)

/**
 * Plans component-enable updates so [selected] is enabled before any other
 * launcher alias is disabled, preventing a state with zero launcher entries.
 */
internal fun planAppIconUpdates(
    selected: AppIconVariant,
    variants: List<AppIconVariant> = AppIconVariant.entries,
): List<AppIconComponentUpdate> =
    buildList {
        add(AppIconComponentUpdate(alias = selected.alias, enable = true))
        variants.forEach { variant ->
            if (variant != selected) {
                add(AppIconComponentUpdate(alias = variant.alias, enable = false))
            }
        }
    }

expect object AppIconController {
    val isSupported: Boolean

    fun current(platformContext: Any?): AppIconVariant

    fun apply(
        platformContext: Any?,
        variant: AppIconVariant,
    )
}
