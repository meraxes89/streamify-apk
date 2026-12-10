package com.maxrave.simpmusic.ui.component.lyrics

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.LocalPlayerChrome
import com.maxrave.simpmusic.ui.screen.player.content.applemusic.chromeWhite
import com.maxrave.simpmusic.data.lyrics.LyricsSource
import com.maxrave.simpmusic.viewModel.LyricsProvider
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.lyrics_by

/**
 * The label for the "Lyrics by …" caption: the ladder source that supplied
 * the showing lyrics when there is one, else the legacy provider that did.
 * Null when there is nothing to caption.
 */
internal fun lyricsCaptionLabel(
    source: LyricsSource?,
    provider: LyricsProvider?,
): String? =
    source?.label
        ?: when (provider) {
            LyricsProvider.SIMPMUSIC -> "SimpMusic"
            LyricsProvider.YOUTUBE -> "YouTube captions"
            LyricsProvider.YTM_ATV -> "YouTube Music (SLYR)"
            LyricsProvider.SPOTIFY -> "Spotify"
            LyricsProvider.LRCLIB -> "LRCLIB"
            LyricsProvider.BETTER_LYRICS -> "BetterLyrics"
            LyricsProvider.AI -> "Streamify AI"
            LyricsProvider.OFFLINE -> "Saved lyrics"
            null -> null
        }

/**
 * The quiet caption under the sung line naming where the lyrics came from.
 * Underlined and tappable where [onClick] opens the provider sheet; inert
 * text where nobody hosts one. Renders nothing without a [label].
 */
@Composable
internal fun LyricsByCaption(
    label: String?,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Start,
) {
    if (label.isNullOrBlank()) return
    val textModifier =
        if (onClick != null) {
            modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { onClick() }
        } else {
            modifier.fillMaxWidth()
        }
    Text(
        text = stringResource(Res.string.lyrics_by, label),
        style = MaterialTheme.typography.labelSmall,
        // Under PlayerChrome (#558) the caption takes the cover's hue like the other
        // secondary text; everywhere else it keeps the theme's variant colour.
        color =
            if (LocalPlayerChrome.current) {
                chromeWhite(0.55f)
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        textAlign = textAlign,
        textDecoration = if (onClick != null) TextDecoration.Underline else null,
        maxLines = 1,
        modifier = textModifier,
    )
}