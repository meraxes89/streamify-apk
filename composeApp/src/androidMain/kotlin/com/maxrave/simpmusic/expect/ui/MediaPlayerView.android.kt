package com.maxrave.simpmusic.expect.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.domain.data.model.metadata.Lyrics
import com.maxrave.domain.data.model.streams.TimeLine
import com.maxrave.domain.mediaservice.version.SurfacePriority
import com.maxrave.media3.ui.DefaultSurfaceRegistry
import com.maxrave.media3.ui.MediaPlayerView
import com.maxrave.media3.ui.MediaPlayerViewWithSubtitle
import com.maxrave.media3.video.VideoCompanionEngine
import com.maxrave.simpmusic.extension.findActivity
import com.maxrave.simpmusic.extension.getScreenSizeInfo
import com.maxrave.simpmusic.ui.theme.typo

/** Process-shared surface registry coordinating INLINE < FULLSCREEN < PIP ownership. */
private val sharedSurfaceRegistry = DefaultSurfaceRegistry()

@Composable
actual fun MediaPlayerView(
    url: String,
    modifier: Modifier,
    cropToBounds: Boolean,
    onFirstFrame: () -> Unit,
) {
    MediaPlayerView(
        modifier = modifier,
        context = LocalContext.current,
        density = LocalDensity.current,
        url = url,
        screenSize = getScreenSizeInfo(),
        cropToBounds = cropToBounds,
        onFirstFrame = onFirstFrame,
    )
}

// Fully qualified: the media3-ui helper shares this function's name and signature.
@Composable
actual fun rememberVideoAspectRatio(playerName: String): Float? = com.maxrave.media3.ui.rememberVideoAspectRatio(playerName)

@Composable
actual fun MediaPlayerViewWithSubtitle(
    modifier: Modifier,
    playerName: String,
    shouldPip: Boolean,
    shouldShowSubtitle: Boolean,
    shouldScaleDownSubtitle: Boolean,
    isInPipMode: Boolean,
    timelineState: TimeLine,
    lyricsData: Lyrics?,
    translatedLyricsData: Lyrics?,
    mainTextStyle: TextStyle,
    translatedTextStyle: TextStyle,
    useTextureView: Boolean,
    onFirstFrame: () -> Unit,
    surfacePriority: SurfacePriority,
    showVideoShutter: Boolean?,
    useCompanionVideoEngine: Boolean,
) {
    val engineRegistered by VideoCompanionEngine.isEngineRegistered.collectAsStateWithLifecycle()
    val useCompanion = useCompanionVideoEngine && engineRegistered
    val companionVideoSize by VideoCompanionEngine.sharedVideoSize.collectAsStateWithLifecycle()
    LaunchedEffect(useCompanion) {
        if (!useCompanion) return@LaunchedEffect
        VideoCompanionEngine.sharedActivePlayer.collect { player ->
            sharedSurfaceRegistry.bindPlayer(player)
        }
    }
    val surfaceRegistry = if (useCompanion) sharedSurfaceRegistry else null
    MediaPlayerViewWithSubtitle(
        playerName = playerName,
        modifier = modifier,
        shouldShowSubtitle = shouldShowSubtitle,
        shouldPip = shouldPip,
        shouldScaleDownSubtitle = shouldScaleDownSubtitle,
        timelineState = timelineState,
        lyricsData = lyricsData,
        translatedLyricsData = translatedLyricsData,
        context = LocalContext.current,
        activity = LocalActivity.current as? ComponentActivity ?: LocalContext.current.findActivity(),
        isInPipMode = isInPipMode,
        mainTextStyle = typo().bodyLarge,
        translatedTextStyle = typo().bodyMedium,
        useTextureView = useTextureView,
        onFirstFrame = onFirstFrame,
        surfaceRegistry = surfaceRegistry,
        surfacePriority = surfacePriority,
        showVideoShutter = showVideoShutter,
        companionVideoSize = if (useCompanion) companionVideoSize else null,
    )
}