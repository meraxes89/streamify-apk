/**
 * In-module fallback rendering for app-owned widgets (ports without an app adapter): simple
 * Surface + text placeholders that keep any document renderable — previews, tests and
 * pre-integration development. Never used when the app overrides the corresponding
 * [com.streamify.sdui.compose.ports.SduiComposePorts] member.
 */
package com.streamify.sdui.compose.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.streamify.sdui.compose.tokens.shape
import com.streamify.sdui.contract.ArtworkImage
import com.streamify.sdui.contract.ArtworkShapeToken
import com.streamify.sdui.contract.MediaCard
import com.streamify.sdui.contract.SduiMediaCardVariant
import com.streamify.sdui.contract.TrackRow

/**
 * Fallback for [TrackRow]: a full-width row with a placeholder artwork thumb, the ref's last
 * two characters as a pseudo-index (when [TrackRow.showIndex]) and the raw track ref as label.
 */
@Composable
internal fun SduiFallbackRow(context: SduiRenderContext, node: TrackRow) {
    Surface(modifier = Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (node.showIndex) {
                Text(
                    text = node.trackRef.takeLast(2).padStart(2, '0'),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (node.showArtwork) {
                SduiFallbackArtwork(
                    ArtworkImage(
                        artworkUri = node.trackRef,
                        shape = ArtworkShapeToken.ROUNDED_SMALL,
                    ),
                    modifier = Modifier.size(44.dp),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = node.trackRef,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
                Text(
                    text = "track",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Fallback for [MediaCard]: a rounded card sized by [SduiMediaCardVariant] with a placeholder
 * artwork area and the raw media ref as the label.
 */
@Composable
internal fun SduiFallbackCard(node: MediaCard, context: SduiRenderContext) {
    val (cardWidth, artRatio) = when (node.variant) {
        SduiMediaCardVariant.COMPACT -> 140.dp to 1.15f
        SduiMediaCardVariant.WIDE -> 280.dp to 0.5f
        SduiMediaCardVariant.HERO -> 320.dp to 1.25f
    }
    Surface(
        modifier = Modifier.width(cardWidth),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column {
            SduiFallbackArtwork(
                ArtworkImage(artworkUri = node.mediaRef),
                modifier = Modifier.fillMaxWidth().aspectRatio(artRatio),
            )
            Text(
                text = node.mediaRef,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

/**
 * Fallback for [ArtworkImage]: a flat tinted placeholder clipped to the node's shape token.
 * [modifier] carries the caller's sizing — the fallback fills whatever the caller grants
 * (the atom renderer guarantees a 32dp minimum; fallback cards grant explicit sizes).
 */
@Composable
internal fun SduiFallbackArtwork(node: ArtworkImage, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceVariant, node.shape.shape()),
    )
}
