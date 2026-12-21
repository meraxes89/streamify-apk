package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.simpmusic.expect.ui.DeviceVolumeController
import com.maxrave.simpmusic.expect.ui.isLyricsBlurSupported
import com.maxrave.simpmusic.expect.ui.isSovereignBlurAllowed
import com.maxrave.simpmusic.ui.component.AppleMusicLyricPaddingX
import com.maxrave.simpmusic.ui.component.LyricsOffsetFloatingControl
import com.maxrave.simpmusic.ui.component.LyricsPromoLine
import com.maxrave.simpmusic.ui.component.LyricsView
import com.maxrave.simpmusic.ui.component.hasTiming
import com.maxrave.simpmusic.ui.component.rememberLyricsControlsOnScroll
import com.maxrave.simpmusic.ui.component.lyrics.ShareLyricsSheet
import com.maxrave.simpmusic.ui.component.lyrics.toShareLyricsLines
import com.maxrave.simpmusic.ui.icon.OpenInFull
import com.maxrave.simpmusic.ui.icon.Share
import com.maxrave.simpmusic.ui.icon.AvTimer
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.ThumbsUpDown
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentActions
import com.maxrave.simpmusic.ui.screen.player.content.NowPlayingContentState
import com.maxrave.simpmusic.ui.screen.player.content.canVote
import com.maxrave.simpmusic.viewModel.LyricsProvider
import com.maxrave.simpmusic.viewModel.NowPlayingScreenData
import com.maxrave.simpmusic.viewModel.UIEvent
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.ai_translated
import simpmusic.composeapp.generated.resources.line_synced
import simpmusic.composeapp.generated.resources.lyrics
import simpmusic.composeapp.generated.resources.lyrics_offset
import simpmusic.composeapp.generated.resources.lyrics_provider_betterlyrics
import simpmusic.composeapp.generated.resources.lyrics_provider_lrc
import simpmusic.composeapp.generated.resources.lyrics_provider_simpmusic
import simpmusic.composeapp.generated.resources.lyrics_provider_youtube
import simpmusic.composeapp.generated.resources.offline_mode
import simpmusic.composeapp.generated.resources.rich_synced
import simpmusic.composeapp.generated.resources.share_lyrics
import simpmusic.composeapp.generated.resources.spotify_lyrics_provider
import simpmusic.composeapp.generated.resources.unsynced
import simpmusic.composeapp.generated.resources.vote_for_lyrics

/**
 * The LYRICS body: compact header, the app's own [LyricsView] — the SAME renderer the other
 * styles' lyrics card embeds (owner's rule: reuse the existing component, never rebuild it) —
 * two floating action buttons, the sync-type and provider caption lines, and the shared bottom cluster.
 * The top-level composable falls back to MAIN when lyrics disappear mid-session.
 */
@Composable
internal fun AppleMusicLyricsView(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    typography: AppleMusicTypography,
    viewState: AppleMusicView,
    onSelectView: (AppleMusicView) -> Unit,
    activePillContainer: Color,
    activePillContent: Color,
    deviceVolumeController: DeviceVolumeController?,
    outputName: String?,
    onOpenOutput: () -> Unit,
    modifier: Modifier = Modifier,
    // The SoundCloud style borrows this page without the bottom cluster (owner's call): it has its
    // own transport on its card, so it returns there through a back button in the header instead of
    // the Lyrics pill.
    showBottomCluster: Boolean = true,
    onBack: (() -> Unit)? = null,
    bottomDeckOverlayPadding: Dp = 0.dp,
    externalControlsVisible: Boolean? = null,
    onExternalControlsToggle: (() -> Unit)? = null,
    onExternalControlsReveal: (() -> Unit)? = null,
    onExternalControlsHide: (() -> Unit)? = null,
    dataStoreManager: DataStoreManager = koinInject(),
) {
    val localDensity = LocalDensity.current
    val usesExternalControls = externalControlsVisible != null
    var showCluster by rememberSaveable { mutableStateOf(true) }
    var interactionTick by remember { mutableIntStateOf(0) }
    val controlsVisible = externalControlsVisible ?: showCluster
    LaunchedEffect(showCluster, interactionTick, usesExternalControls) {
        if (!usesExternalControls && showCluster) {
            delay(CLUSTER_AUTO_HIDE_MS)
            showCluster = false
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // statusBars + 20dp, not a bare status-bar offset: the grabber that
        // NowPlayingContentAppleMusic draws above the view Crossfade floats over this column, and
        // without the extra room the header's title slides underneath it.
        Spacer(
            modifier =
                Modifier.height(
                    with(localDensity) { WindowInsets.statusBars.getTop(localDensity).toDp() } + 20.dp,
                ),
        )
        AppleMusicCompactHeader(state = state, actions = actions, typography = typography, onBack = onBack)

        AppleMusicLyricsBody(
            state = state,
            actions = actions,
            typography = typography,
            controlsVisible = controlsVisible,
            onToggleControls = {
                if (usesExternalControls) {
                    onExternalControlsToggle?.invoke()
                } else {
                    showCluster = !showCluster
                    interactionTick++
                }
            },
            onRevealControls = {
                if (usesExternalControls) {
                    onExternalControlsReveal?.invoke()
                } else {
                    showCluster = true
                    interactionTick++
                }
            },
            onHideControls = {
                if (usesExternalControls) {
                    onExternalControlsHide?.invoke()
                } else {
                    showCluster = false
                }
            },
            onControlsInteraction = {
                if (usesExternalControls) {
                    onExternalControlsReveal?.invoke()
                } else {
                    interactionTick++
                }
            },
            bottomDeckOverlayPadding = bottomDeckOverlayPadding,
            dataStoreManager = dataStoreManager,
            modifier = Modifier.weight(1f),
        )

        // Without the internal cluster, keep only the gesture bar's room (the overlay deck owns
        // its own padding via bottomDeckOverlayPadding when hosted inside the unified shell).
        if (!showBottomCluster && !usesExternalControls) {
            Spacer(modifier = Modifier.height(with(localDensity) { WindowInsets.systemBars.getBottom(localDensity).toDp() }))
        }
        // expand/shrink, not just fade: the Box above holds weight(1f), so removing the cluster
        // from the layout is what lets the lyrics grow into the freed space — a fade alone would
        // leave an empty band where the transport used to be.
        androidx.compose.animation.AnimatedVisibility(
            visible = showCluster && showBottomCluster,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            AppleMusicBottomCluster(
                state = state,
                actions = actions,
                typography = typography,
                viewState = viewState,
                onSelectView = onSelectView,
                activePillContainer = activePillContainer,
                activePillContent = activePillContent,
                deviceVolumeController = deviceVolumeController,
                outputName = outputName,
                onOpenOutput = onOpenOutput,
            )
        }
    }
}

/**
 * Pure lyrics body with no compact header and no bottom cluster.
 *
 * Consumed directly by `NowPlayingContentAppleMusic`'s Unified Chrome Shell, and wrapped by
 * [AppleMusicLyricsView] for standalone callers (such as SoundCloud's borrowed lyrics view).
 */
@Composable
internal fun AppleMusicLyricsBody(
    state: NowPlayingContentState,
    actions: NowPlayingContentActions,
    typography: AppleMusicTypography,
    controlsVisible: Boolean,
    onToggleControls: () -> Unit,
    onRevealControls: () -> Unit,
    onHideControls: () -> Unit,
    onControlsInteraction: () -> Unit,
    modifier: Modifier = Modifier,
    bottomDeckOverlayPadding: Dp = 0.dp,
    measuredDeckHeightPx: () -> Float = { 0f },
    deckVisibility: () -> Float = { 1f },
    dataStoreManager: DataStoreManager = koinInject(),
) {
    val lyricsData = state.screenData.lyricsData

    // LyricsView applies AppleMusicLyricPaddingX ITSELF, but only on its Apple Music branch — its
    // Classic branch insets nothing of its own (PanelVoice rows carry only the 12dp row padding).
    // So this tab, which contributes no gutter, left Classic lyrics flush against the screen edge
    // while the header right above them sits at 20dp. Same split the fullscreen sheet already
    // does: the caller contributes whatever the renderer does not, so the TOTAL is the same
    // either way.
    val lyricsStyle by dataStoreManager.lyricsStyle.collectAsStateWithLifecycle(DataStoreManager.LYRICS_STYLE_CLASSIC)
    val rendererOwnsGutter = lyricsStyle == DataStoreManager.LYRICS_STYLE_APPLE_MUSIC &&
        isLyricsBlurSupported() &&
        isSovereignBlurAllowed()

    var showShareSheet by rememberSaveable { mutableStateOf(false) }

    // Scrolling the lyrics hides/reveals the cluster by direction (#538 P3,
    // BitChord's controls-on-scroll): forward travel past the slop hides,
    // backward reveals and restarts the auto-hide countdown. The panel owns
    // the connection; this host only supplies the show/hide intents.
    val controlsScroll =
        rememberLyricsControlsOnScroll(
            onReveal = onRevealControls,
            onHide = onHideControls,
        )

    Box(
        modifier =
            modifier
                // The lyric LINES consume their own taps to seek, so this only ever fires on
                // the gutter and the gaps between lines — which is exactly the "tap the page,
                // not a lyric" gesture. No ripple: this is a whole page, not a button.
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = onToggleControls,
                ),
    ) {
        val looking = lyricsData == null && !state.screenData.lyricsNotFound
        if (lyricsData != null || looking) {
            LyricsView(
                lyricsData = lyricsData,
                timeLine = state.timelineFlow,
                onLineClick = { f ->
                    actions.onUIEvent(UIEvent.UpdateProgress(f))
                    onControlsInteraction()
                },
                isPlaying = state.controllerState.isPlaying,
                looking = looking,
                controlsScrollConnection = controlsScroll,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .appleMusicDeckAwareFadeMask(
                            topFadeDp = 28.dp,
                            baseBottomFadeDp = 18.dp,
                            measuredDeckHeightPx = measuredDeckHeightPx,
                            deckVisibility = deckVisibility,
                        )
                        .padding(horizontal = if (rendererOwnsGutter) 0.dp else AppleMusicLyricPaddingX),
                backgroundColor = Color.Transparent,
                footerContent = {
                    Column(
                        horizontalAlignment = Alignment.End,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 20.dp, bottom = bottomDeckOverlayPadding + 8.dp)
                                .additiveChrome(LocalPlayerChrome.current),
                    ) {
                        if (lyricsData?.translatedLyrics?.second == LyricsProvider.AI) {
                            Text(
                                text = stringResource(Res.string.ai_translated),
                                style = typography.footer,
                                textAlign = TextAlign.End,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Text(
                            text = lyricsData?.let { appleMusicLyricsSyncText(it) }.orEmpty(),
                            style = typography.footer.copy(color = chromeWhite(0.55f)),
                            textAlign = TextAlign.End,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val provider = lyricsData?.let { appleMusicLyricsProviderText(it) }.orEmpty()
                        if (provider.isNotBlank()) {
                            Text(
                                text = provider,
                                style = typography.footer.copy(color = chromeWhite(0.55f)),
                                textAlign = TextAlign.End,
                                textDecoration = TextDecoration.Underline,
                                modifier =
                                    Modifier.fillMaxWidth().clickable { actions.onShowLyricsProviders() },
                            )
                        }
                    }
                },
            )
            androidx.compose.animation.AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomStart),
            ) {
                LyricsPromoLine(
                    backdrop = null,
                    height = 38.dp,
                    modifier =
                        Modifier.padding(
                            start = 20.dp,
                            end = 70.dp,
                            bottom = bottomDeckOverlayPadding + 16.dp,
                        ),
                )
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomEnd),
            ) {
                Column(
                    modifier = Modifier.padding(end = 20.dp, bottom = bottomDeckOverlayPadding + 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    if (lyricsData.hasTiming()) {
                        LyricsOffsetFloatingControl(
                            offsetMs = state.lyricsOffsetMs.toInt(),
                            onOffsetChange = actions.onLyricsOffsetChange,
                            backdrop = null,
                            onInteraction = onControlsInteraction,
                        ) { onClick ->
                            AppleMusicFloatingCircleButton(
                                icon = SimpIcons.AvTimer,
                                contentDescription = stringResource(Res.string.lyrics_offset),
                                onClick = onClick,
                            )
                        }
                    }
                    if (lyricsData.canVote()) {
                        AppleMusicFloatingCircleButton(
                            icon = SimpIcons.ThumbsUpDown,
                            contentDescription = stringResource(Res.string.vote_for_lyrics),
                            onClick = { actions.onShowVoteDialog() },
                        )
                    }
                    AppleMusicFloatingCircleButton(
                        icon = SimpIcons.Share,
                        contentDescription = stringResource(Res.string.share_lyrics),
                        onClick = { showShareSheet = true },
                    )
                    AppleMusicFloatingCircleButton(
                        icon = SimpIcons.OpenInFull,
                        contentDescription = stringResource(Res.string.lyrics),
                        onClick = { actions.onShowFullscreenLyrics() },
                    )
                }
            }
        }
    }

    if (showShareSheet && lyricsData != null) {
        ShareLyricsSheet(
            lines = lyricsData.toShareLyricsLines(),
            songTitle = state.screenData.nowPlayingTitle,
            artistName = state.screenData.artistName,
            artwork = state.screenData.bitmap,
            seedColor = state.startColor.value,
            initialLineIndex = state.currentLyricLineIndexFlow.collectAsStateWithLifecycle().value,
            onDismiss = { showShareSheet = false },
        )
    }
}

// Long enough to read a line or two and reach for a control, short enough that the page clears
// itself while you are just listening.
private const val CLUSTER_AUTO_HIDE_MS = 8_000L

/** The sync-type half of the caption: "Word by word", "Line Synced" or "Unsynced". Its own line. */
@Composable
private fun appleMusicLyricsSyncText(lyricsData: NowPlayingScreenData.LyricsData): String {
    val syncTypeText =
        when (lyricsData.lyrics.syncType) {
            "LINE_SYNCED" -> stringResource(Res.string.line_synced)
            "RICH_SYNCED" -> stringResource(Res.string.rich_synced)
            else -> stringResource(Res.string.unsynced)
        }
    return syncTypeText
}

/** The provider half of the caption. Its own line — see the footer for why. */
@Composable
private fun appleMusicLyricsProviderText(lyricsData: NowPlayingScreenData.LyricsData): String =
    when (lyricsData.lyricsProvider) {
        LyricsProvider.SIMPMUSIC -> stringResource(Res.string.lyrics_provider_simpmusic)
        LyricsProvider.LRCLIB -> stringResource(Res.string.lyrics_provider_lrc)
        LyricsProvider.YOUTUBE -> stringResource(Res.string.lyrics_provider_youtube)
        LyricsProvider.YTM_ATV -> "YouTube Music (SLYR)"
        LyricsProvider.SPOTIFY -> stringResource(Res.string.spotify_lyrics_provider)
        LyricsProvider.OFFLINE -> stringResource(Res.string.offline_mode)
        LyricsProvider.BETTER_LYRICS -> stringResource(Res.string.lyrics_provider_betterlyrics)
        LyricsProvider.AI -> ""
    }