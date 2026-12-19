package com.maxrave.simpmusic.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage

internal fun avatarInitial(displayName: String?): String =
    displayName?.trim()?.firstOrNull()?.uppercaseChar()?.toString() ?: "?"

/**
 * Unified user avatar composable reusing [MaterialTheme] dynamic tokens.
 *
 * Automatically falls back to the initial-letter disc when [avatarUrl] is blank
 * or fails to load (offline / 403).
 */
@Composable
fun UserAvatar(
    avatarUrl: String?,
    displayName: String?,
    size: Dp = 24.dp,
    modifier: Modifier = Modifier,
    decorative: Boolean = false,
) {
    val initial = avatarInitial(displayName)
    var imageFailed by remember(avatarUrl) { mutableStateOf(false) }
    val showImage = !avatarUrl.isNullOrBlank() && !imageFailed
    if (showImage) {
        AsyncImage(
            model = avatarUrl,
            contentDescription = if (decorative) null else displayName,
            contentScale = ContentScale.Crop,
            onError = { imageFailed = true },
            modifier =
                modifier
                    .size(size)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        )
    } else {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                modifier
                    .size(size)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
        ) {
            Text(
                text = initial,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}
