package com.streamify.sdui.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import com.maxrave.simpmusic.expect.openUrl
import com.maxrave.simpmusic.expect.ui.PlatformBackdrop
import com.maxrave.simpmusic.ui.component.liquidGlass
import com.maxrave.simpmusic.ui.icon.Album
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.ArrowForwardIos
import com.maxrave.simpmusic.ui.icon.Check
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.Download
import com.maxrave.simpmusic.ui.icon.Error
import com.maxrave.simpmusic.ui.icon.Favorite
import com.maxrave.simpmusic.ui.icon.Home
import com.maxrave.simpmusic.ui.icon.Info
import com.maxrave.simpmusic.ui.icon.Insights
import com.maxrave.simpmusic.ui.icon.Lyrics
import com.maxrave.simpmusic.ui.icon.MusicNote
import com.maxrave.simpmusic.ui.icon.Notifications
import com.maxrave.simpmusic.ui.icon.Pause
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.Refresh
import com.maxrave.simpmusic.ui.icon.Search
import com.maxrave.simpmusic.ui.icon.Sensors
import com.maxrave.simpmusic.ui.icon.Settings
import com.maxrave.simpmusic.ui.icon.Share
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.navigation.destination.home.AnalyticsDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.HomeDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.MoodDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.NotificationDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.SettingsDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.TasteCalibrationDestination
import com.maxrave.simpmusic.ui.navigation.destination.home.WrappedDestination
import com.maxrave.simpmusic.ui.navigation.destination.library.LibraryDestination
import com.maxrave.simpmusic.ui.navigation.destination.library.MixForYouDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.AlbumDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.ArtistDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.BrowseDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.PlaylistDestination
import com.maxrave.simpmusic.ui.navigation.destination.list.PodcastDestination
import com.maxrave.simpmusic.ui.navigation.destination.search.SearchDestination
import com.maxrave.simpmusic.ui.theme.ArtworkPaletteCache
import com.maxrave.simpmusic.ui.theme.LocalLiquidGlassEnabled
import com.maxrave.simpmusic.ui.theme.LocalSovereignGraphicsBeta
import com.streamify.navigation.DestinationSeed
import com.streamify.navigation.StreamifyNavigator
import com.streamify.navigation.navigateGuarded
import com.streamify.sdui.GraphicsCapabilityTier
import com.streamify.sdui.SduiMediaActionHandler
import com.streamify.sdui.SduiMediaContextRegistry
import com.streamify.sdui.SduiPlaybackStatePort
import com.streamify.sdui.compose.hero.heroArtworkRequestKey
import com.streamify.sdui.compose.ports.SduiComposePorts
import com.streamify.sdui.compose.render.SduiRenderContext
import com.streamify.sdui.compose.render.stateOf
import com.streamify.sdui.compose.tokens.color
import com.streamify.sdui.compose.tokens.dp
import com.streamify.sdui.compose.tokens.shape
import com.streamify.sdui.compose.tokens.toContentScale
import com.streamify.sdui.contract.ArtworkImage
import com.streamify.sdui.contract.ColorToken
import com.streamify.sdui.contract.GlassCard
import com.streamify.sdui.contract.LocalSlot
import com.streamify.sdui.contract.MediaCard
import com.streamify.sdui.contract.SduiAction
import com.streamify.sdui.contract.SduiMediaCardVariant
import com.streamify.sdui.contract.SduiNowPlayingSummary
import com.streamify.sdui.contract.TrackRow
import com.streamify.sdui.core.expr.SduiExprEvaluator
import com.streamify.sdui.core.expr.SduiValue
import com.streamify.sdui.core.pagination.SduiPageResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * Maps validated SDUI route strings to type-safe Navigation destinations in `composeApp`.
 */
object SduiRouteMapper {
    fun resolve(route: String): Any? {
        val trimmed = route.trim().trimStart('/')
        if (trimmed.isEmpty()) return null
        return when (trimmed) {
            "home" -> HomeDestination
            "search" -> SearchDestination
            "library" -> LibraryDestination
            "settings" -> SettingsDestination
            "notifications" -> NotificationDestination
            "analytics" -> AnalyticsDestination
            "wrapped" -> WrappedDestination
            "mix_for_you" -> MixForYouDestination
            "taste_calibration" -> TasteCalibrationDestination(isEditMode = true)
            else -> resolveParameterized(trimmed)
        }
    }

    private fun resolveParameterized(route: String): Any? {
        val slash = route.indexOf('/')
        if (slash <= 0 || slash == route.lastIndex) return null
        val prefix = route.substring(0, slash)
        val arg = route.substring(slash + 1)
        if (arg.isBlank()) return null
        return when (prefix) {
            "mood" -> MoodDestination(params = arg)
            "playlist" -> PlaylistDestination(playlistId = arg)
            "album" -> AlbumDestination(browseId = arg)
            "artist" -> ArtistDestination(channelId = arg)
            "podcast" -> PodcastDestination(podcastId = arg)
            "browse" -> BrowseDestination(browseId = arg)
            else -> null
        }
    }
}

/**
 * Maps wire icon names from SDUI documents to [SimpIcons] vectors.
 */
object SduiIconMapper {
    fun resolve(name: String): ImageVector? = when (name.trim().lowercase()) {
        "home" -> SimpIcons.Home
        "search" -> SimpIcons.Search
        "notifications", "bell" -> SimpIcons.Notifications
        "settings", "gear" -> SimpIcons.Settings
        "play", "play_arrow" -> SimpIcons.PlayArrow
        "pause" -> SimpIcons.Pause
        "refresh", "reload" -> SimpIcons.Refresh
        "sensors", "radio" -> SimpIcons.Sensors
        "music", "music_note", "track" -> SimpIcons.MusicNote
        "album" -> SimpIcons.Album
        "favorite", "heart" -> SimpIcons.Favorite
        "share" -> SimpIcons.Share
        "download" -> SimpIcons.Download
        "close", "dismiss" -> SimpIcons.Close
        "check", "done" -> SimpIcons.Check
        "info" -> SimpIcons.Info
        "warning", "error" -> SimpIcons.Error
        "arrow_forward", "chevron_right" -> SimpIcons.ArrowForwardIos
        "arrow_back", "chevron_left" -> SimpIcons.ArrowBackIosNew
        "insights", "analytics" -> SimpIcons.Insights
        "lyrics" -> SimpIcons.Lyrics
        else -> null
    }
}

/**
 * App-owned implementation of [SduiComposePorts] bridging `sdui-compose` to Coil3,
 * [ArtworkPaletteCache], [Modifier.liquidGlass], [SimpIcons], [StreamifyNavigator], and
 * app-registered [LocalSlot] / [loadPage] / [SduiAction.Custom] adapters.
 */
class StreamifySduiComposePorts(
    private val navigator: StreamifyNavigator? = null,
    private val navController: NavController? = null,
    private val backdrop: PlatformBackdrop? = null,
    private val slotContent: Map<String, @Composable (LocalSlot, SduiRenderContext) -> Unit> = emptyMap(),
    private val pageLoaders: Map<String, suspend (Int) -> SduiPageResult<Map<String, SduiValue>>?> = emptyMap(),
    private val customHandlers: Map<String, (JsonObject?, SduiRenderContext) -> Unit> = emptyMap(),
    private val mediaRegistry: SduiMediaContextRegistry? = null,
    private val mediaActionHandler: SduiMediaActionHandler? = null,
    private val playbackStatePort: SduiPlaybackStatePort? = null,
    private val onOpenUrl: (String) -> Unit = { openUrl(it) },
    private val onCopyText: (String) -> Unit = {},
    private val onEmitEvent: (String, JsonObject?) -> Unit = { _, _ -> },
    private val scope: CoroutineScope? = null,
) : SduiComposePorts {

    private val exprEvaluator = SduiExprEvaluator()
    private val fallbackIdleNowPlaying = MutableStateFlow(SduiNowPlayingSummary())

    override fun nowPlayingFlow(): StateFlow<SduiNowPlayingSummary> =
        playbackStatePort?.summary ?: fallbackIdleNowPlaying

    @Composable
    override fun SduiTrackRow(node: TrackRow, context: SduiRenderContext) {
        val title = (context.stateOf("item.title") as? SduiValue.Str)?.s ?: node.trackRef
        val subtitle = (context.stateOf("item.subtitle") as? SduiValue.Str)?.s
        val artworkUri = (context.stateOf("item.artworkUri") as? SduiValue.Str)?.s
        val indexLabel = (context.stateOf("item.index") as? SduiValue.IntNum)?.v?.toInt()

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (node.showIndex && indexLabel != null) {
                    Text(
                        text = indexLabel.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(24.dp),
                    )
                }
                if (node.showArtwork) {
                    val platformContext = LocalPlatformContext.current
                    val shape = RoundedCornerShape(8.dp)
                    if (!artworkUri.isNullOrBlank()) {
                        AsyncImage(
                            model = ImageRequest.Builder(platformContext)
                                .data(artworkUri)
                                .size(with(LocalDensity.current) { 48.dp.roundToPx() })
                                .precision(Precision.INEXACT)
                                .memoryCacheKey(heroArtworkRequestKey(artworkUri, node.heroKey, 48, 48))
                                .crossfade(true)
                                .build(),
                            contentDescription = title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(48.dp).clip(shape),
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(shape)
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = SimpIcons.MusicNote,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    @Composable
    override fun SduiMediaCard(node: MediaCard, context: SduiRenderContext) {
        val title = (context.stateOf("item.title") as? SduiValue.Str)?.s ?: node.mediaRef
        val subtitle = (context.stateOf("item.subtitle") as? SduiValue.Str)?.s
        val artworkUri = (context.stateOf("item.artworkUri") as? SduiValue.Str)?.s
        val widthDp = when (node.variant) {
            SduiMediaCardVariant.COMPACT -> 140
            SduiMediaCardVariant.WIDE -> 220
            SduiMediaCardVariant.HERO -> 280
        }
        val heightDp = when (node.variant) {
            SduiMediaCardVariant.COMPACT -> 140
            SduiMediaCardVariant.WIDE -> 124
            SduiMediaCardVariant.HERO -> 180
        }

        Column(modifier = Modifier.width(widthDp.dp)) {
            val platformContext = LocalPlatformContext.current
            val shape = RoundedCornerShape(12.dp)
            if (!artworkUri.isNullOrBlank()) {
                AsyncImage(
                    model = ImageRequest.Builder(platformContext)
                        .data(artworkUri)
                        .size(
                            with(LocalDensity.current) { widthDp.dp.roundToPx() },
                            with(LocalDensity.current) { heightDp.dp.roundToPx() },
                        )
                        .precision(Precision.INEXACT)
                        .memoryCacheKey(heroArtworkRequestKey(artworkUri, node.heroKey, widthDp, heightDp))
                        .crossfade(true)
                        .build(),
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(widthDp.dp, heightDp.dp).clip(shape),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(widthDp.dp, heightDp.dp)
                        .clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = SimpIcons.Album,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    @Composable
    override fun SduiGlassSurface(node: GlassCard, content: @Composable () -> Unit) {
        val shape = RoundedCornerShape((node.cornerRadiusDp ?: 16).dp)
        val tier = if (backdrop != null && LocalLiquidGlassEnabled.current && LocalSovereignGraphicsBeta.current) {
            GraphicsCapabilityTier.FULL_LIQUID_GLASS
        } else {
            GraphicsCapabilityTier.TRANSLUCENT_FALLBACK
        }
        if (tier == GraphicsCapabilityTier.FULL_LIQUID_GLASS && backdrop != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(
                        backdrop = backdrop,
                        shape = shape,
                        interactive = node.action != null,
                    ),
            ) {
                content()
            }
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = shape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f),
                tonalElevation = node.elevation.dp(),
            ) {
                content()
            }
        }
    }

    @Composable
    override fun SduiArtwork(node: ArtworkImage, context: SduiRenderContext) {
        val platformContext = LocalPlatformContext.current
        val description = if (node.decorative) null else node.contentDescription?.let { context.resolveText(it) }
        val shape = node.shape.shape()
        AsyncImage(
            model = ImageRequest.Builder(platformContext)
                .data(node.artworkUri)
                .precision(Precision.INEXACT)
                .memoryCacheKey(heroArtworkRequestKey(node.artworkUri, node.heroKey, 256, 256))
                .crossfade(true)
                .build(),
            contentDescription = description,
            contentScale = node.contentScale.toContentScale(),
            modifier = Modifier.fillMaxSize().clip(shape),
        )
    }

    @Composable
    override fun SduiLocalSlot(node: LocalSlot, context: SduiRenderContext): Boolean {
        val builder = slotContent[node.slotKey] ?: return false
        builder(node, context)
        return true
    }

    @Composable
    override fun SduiIcon(
        name: String,
        tint: ColorToken?,
        sizeDp: Int,
        context: SduiRenderContext,
    ) {
        val vector = SduiIconMapper.resolve(name)
        val color = tint?.color() ?: MaterialTheme.colorScheme.onSurfaceVariant
        if (vector != null) {
            Icon(
                imageVector = vector,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(sizeDp.dp),
            )
        } else {
            super.SduiIcon(name, tint, sizeDp, context)
        }
    }

    override suspend fun loadPage(
        sourceKey: String,
        page: Int,
    ): SduiPageResult<Map<String, SduiValue>>? {
        val loader = pageLoaders[sourceKey] ?: return null
        return loader(page)
    }

    override fun onAction(action: SduiAction, context: SduiRenderContext) {
        when (action) {
            is SduiAction.Navigate -> {
                val destination = SduiRouteMapper.resolve(action.route) ?: return
                val seed = DestinationSeed(
                    entityId = action.route,
                    title = action.route,
                )
                if (navigator != null) {
                    navigator.navigate(
                        route = destination,
                        routeKey = action.route,
                        seed = seed,
                    )
                } else {
                    navController?.navigateGuarded(
                        navigator = null,
                        route = destination,
                        routeKey = action.route,
                        seed = seed,
                    )
                }
            }
            is SduiAction.OpenUrl -> {
                if (isStrictHttpsUrl(action.url)) {
                    onOpenUrl(action.url)
                }
            }
            is SduiAction.Emit -> {
                onEmitEvent(action.name, action.payload)
            }
            is SduiAction.SetState -> {
                val evalScope = context.runtime.store().asEvalScope()
                val evaluated = exprEvaluator.evaluate(action.value, evalScope)
                scope?.launch {
                    context.runtime.store().set(action.ref, evaluated)
                }
            }
            is SduiAction.CopyToClipboard -> {
                val resolved = context.runtime.resolveText(action.text)
                if (!resolved.isNullOrEmpty()) {
                    onCopyText(resolved)
                }
            }
            is SduiAction.Custom -> {
                customHandlers[action.actionId]?.invoke(action.params, context)
            }
            is SduiAction.PlayMedia -> {
                val resolved = mediaRegistry?.resolve(action.listKey, action.index, action.mediaId)
                val queue = mediaRegistry?.listFor(action.listKey).orEmpty()
                mediaActionHandler?.onPlayMedia(action, resolved, queue)
            }
            is SduiAction.PlayCollection -> {
                mediaActionHandler?.onPlayCollection(action)
            }
            is SduiAction.EnqueueMedia -> {
                mediaActionHandler?.onEnqueueMedia(action)
            }
            is SduiAction.OpenMediaMenu -> {
                val resolved = mediaRegistry?.resolve(action.listKey, null, action.mediaId)
                mediaActionHandler?.onOpenMediaMenu(action, resolved)
            }
            is SduiAction.ToggleLibrarySave -> {
                mediaActionHandler?.onToggleLibrarySave(action)
            }
        }
    }

    private fun isStrictHttpsUrl(url: String): Boolean {
        if (!url.startsWith("https://")) return false
        if (url.any { it.isWhitespace() || it.code < 0x20 }) return false
        val afterScheme = url.removePrefix("https://")
        val slashIdx = afterScheme.indexOf('/')
        val authority = if (slashIdx == -1) afterScheme else afterScheme.substring(0, slashIdx)
        if (authority.isEmpty() || authority.contains('@')) return false
        val host = authority.substringBefore(':').trim()
        if (host.isEmpty() || host == "." || host == "..") return false
        if (slashIdx != -1) {
            val path = afterScheme.substring(slashIdx)
            if (path.split('/').any { it == ".." }) return false
        }
        return true
    }
}
