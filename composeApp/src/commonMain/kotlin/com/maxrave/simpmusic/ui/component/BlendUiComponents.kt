package com.maxrave.simpmusic.ui.component

import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.ArrowForwardIos
import com.maxrave.simpmusic.ui.icon.AutoGraph
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.ContentCopy
import com.maxrave.simpmusic.ui.icon.PlayArrow
import com.maxrave.simpmusic.ui.icon.Share
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.viewModel.BlendCandidateInviteUiState
import com.maxrave.simpmusic.viewModel.BlendInviteUiState
import com.maxrave.simpmusic.viewModel.BlendJoinStep
import com.maxrave.simpmusic.viewModel.BlendScreenUiState
import com.maxrave.simpmusic.viewModel.BlendTrackWhyUi
import com.maxrave.simpmusic.viewModel.ContributorBadgeUi
import com.streamify.blend.contract.BlendOverlayV1
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.blend_filter_all
import simpmusic.composeapp.generated.resources.blend_filter_warming_up
import simpmusic.composeapp.generated.resources.blend_hide_track
import simpmusic.composeapp.generated.resources.blend_invite_copy
import simpmusic.composeapp.generated.resources.blend_invite_creating
import simpmusic.composeapp.generated.resources.blend_invite_share
import simpmusic.composeapp.generated.resources.blend_invite_subtitle
import simpmusic.composeapp.generated.resources.blend_invite_syncing_capsule
import simpmusic.composeapp.generated.resources.blend_invite_title
import simpmusic.composeapp.generated.resources.blend_join_generic
import simpmusic.composeapp.generated.resources.blend_join_named
import simpmusic.composeapp.generated.resources.blend_provisional_subtitle
import simpmusic.composeapp.generated.resources.blend_retry
import simpmusic.composeapp.generated.resources.blend_shared_artists
import simpmusic.composeapp.generated.resources.blend_story_button
import simpmusic.composeapp.generated.resources.blend_story_close
import simpmusic.composeapp.generated.resources.blend_story_next
import simpmusic.composeapp.generated.resources.blend_story_previous
import simpmusic.composeapp.generated.resources.blend_taste_match
import simpmusic.composeapp.generated.resources.blend_updated_daily
import simpmusic.composeapp.generated.resources.blend_warming_up_subtitle
import simpmusic.composeapp.generated.resources.blend_why_mutual_favorite
import simpmusic.composeapp.generated.resources.blend_why_taste_bridge
import simpmusic.composeapp.generated.resources.blend_why_title
import simpmusic.composeapp.generated.resources.blend_you_and_friend
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun BlendProceduralCover(
    seedHex: String?,
    memberCount: Int,
    matchPct: Int?,
    modifier: Modifier = Modifier,
) {
    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val container = MaterialTheme.colorScheme.primaryContainer
    val surfaceVariant = MaterialTheme.colorScheme.surfaceContainerHighest

    val seedHash =
        remember(seedHex) {
            (seedHex ?: "blend_default").fold(0x9E3779B9.toInt()) { acc, ch ->
                acc * 31 + ch.code
            }
        }
    val angleOffset = remember(seedHash) { ((seedHash and 0xFF) / 255f) * (2f * PI.toFloat()) }

    Box(
        modifier =
            modifier
                .aspectRatio(1f)
                .clip(RoundedCornerShape(20.dp))
                .background(surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val minDim = minOf(w, h)

            drawRect(
                brush =
                    Brush.linearGradient(
                        colors = listOf(container.copy(alpha = 0.85f), surfaceVariant),
                    ),
            )

            val orb1Center =
                Offset(
                    x = w * (0.38f + 0.12f * cos(angleOffset)),
                    y = h * (0.42f + 0.12f * sin(angleOffset)),
                )
            val orb2Center =
                Offset(
                    x = w * (0.62f - 0.12f * cos(angleOffset)),
                    y = h * (0.58f - 0.12f * sin(angleOffset)),
                )

            drawCircle(
                brush =
                    Brush.radialGradient(
                        colors = listOf(primary.copy(alpha = 0.72f), Color.Transparent),
                        center = orb1Center,
                        radius = minDim * 0.52f,
                    ),
                radius = minDim * 0.52f,
                center = orb1Center,
            )
            drawCircle(
                brush =
                    Brush.radialGradient(
                        colors = listOf(tertiary.copy(alpha = 0.68f), Color.Transparent),
                        center = orb2Center,
                        radius = minDim * 0.52f,
                    ),
                radius = minDim * 0.52f,
                center = orb2Center,
            )

            val ringCount = memberCount.coerceIn(2, 5)
            for (i in 0 until ringCount) {
                val theta = angleOffset + (i * (2f * PI.toFloat() / ringCount))
                val ringCenter =
                    Offset(
                        x = w * 0.5f + cos(theta) * minDim * 0.14f,
                        y = h * 0.5f + sin(theta) * minDim * 0.14f,
                    )
                drawCircle(
                    color = Color.White.copy(alpha = 0.28f),
                    radius = minDim * 0.26f,
                    center = ringCenter,
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        }

        if (matchPct != null) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.86f),
                shape = CircleShape,
            ) {
                Text(
                    text = "$matchPct%",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Composable
fun BlendMatchHeaderCard(
    blendState: BlendScreenUiState,
    totalTrackCount: Int,
    onSelectMember: (String?) -> Unit,
    onOpenStory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val overlay = blendState.overlay
    val targetPct = blendState.displayedMatchPct ?: blendState.matchPct ?: 0
    val animatedPct by animateIntAsState(targetValue = targetPct)
    val selectedMember = blendState.selectedMemberId?.let { blendState.memberDirectory[it] }
    val selectedStat = overlay?.memberStats?.firstOrNull { it.userId == blendState.selectedMemberId }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text =
                                if (selectedStat?.isWarmingUp == true || (blendState.displayedMatchPct == null && blendState.matchPct == null)) {
                                    "--%"
                                } else {
                                    "$animatedPct%"
                                },
                            style = MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text =
                                if (selectedMember != null) {
                                    stringResource(Res.string.blend_you_and_friend, selectedMember.firstName())
                                } else {
                                    stringResource(Res.string.blend_taste_match)
                                },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                    }

                    val subtitle =
                        when {
                            selectedStat?.isWarmingUp == true && selectedMember != null -> {
                                stringResource(Res.string.blend_warming_up_subtitle, selectedMember.firstName())
                            }
                            selectedMember != null && blendState.selectedPairSharedArtists.isNotEmpty() -> {
                                stringResource(
                                    Res.string.blend_shared_artists,
                                    blendState.selectedPairSharedArtists.take(3).joinToString(", "),
                                )
                            }
                            overlay?.isProvisional == true -> {
                                stringResource(Res.string.blend_provisional_subtitle)
                            }
                            else -> {
                                stringResource(Res.string.blend_updated_daily)
                            }
                        }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                FilledTonalButton(
                    onClick = onOpenStory,
                    shape = CircleShape,
                ) {
                    Icon(
                        imageVector = SimpIcons.AutoGraph,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(Res.string.blend_story_button))
                }
            }

            if (overlay != null && overlay.memberStats.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = blendState.selectedMemberId == null,
                        onClick = { onSelectMember(null) },
                        label = { Text(stringResource(Res.string.blend_filter_all, totalTrackCount)) },
                    )
                    overlay.memberStats.forEach { stat ->
                        val member = blendState.memberDirectory[stat.userId]
                        val firstName = member?.firstName() ?: "Friend"
                        val isSelected = blendState.selectedMemberId == stat.userId
                        FilterChip(
                            selected = isSelected,
                            onClick = { onSelectMember(stat.userId) },
                            leadingIcon = {
                                UserAvatar(
                                    avatarUrl = member?.avatarUrl,
                                    displayName = member?.displayName ?: firstName,
                                    size = 20.dp,
                                    decorative = true,
                                )
                            },
                            label = {
                                val countSuffix =
                                    if (stat.isWarmingUp) {
                                        stringResource(Res.string.blend_filter_warming_up)
                                    } else {
                                        "${stat.attributedTrackCount}"
                                    }
                                Text("$firstName · $countSuffix")
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun BlendStoryModal(
    overlay: BlendOverlayV1,
    memberDirectory: Map<String, ContributorBadgeUi>,
    onPlayAnchorTrack: ((String) -> Unit)?,
    onShareCard: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { 3 })
    val scope = rememberCoroutineScope()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                HorizontalPager(
                    state = pagerState,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .pointerInput(pagerState.currentPage) {
                                detectTapGestures { offset ->
                                    val goBack = offset.x < size.width * 0.32f
                                    scope.launch {
                                        if (goBack && pagerState.currentPage > 0) {
                                            pagerState.animateScrollToPage(pagerState.currentPage - 1)
                                        } else if (!goBack && pagerState.currentPage < 2) {
                                            pagerState.animateScrollToPage(pagerState.currentPage + 1)
                                        }
                                    }
                                }
                            },
                ) { page ->
                    when (page) {
                        0 -> StorySlideVibe(overlay = overlay)
                        1 -> StorySlideAnchor(overlay = overlay, memberDirectory = memberDirectory, onPlayAnchorTrack = onPlayAnchorTrack)
                        else -> StorySlideMembers(overlay = overlay, memberDirectory = memberDirectory, onShareCard = onShareCard)
                    }
                }

                // Segmented top progress + close button
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .padding(horizontal = 16.dp, vertical = 20.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        repeat(3) { index ->
                            LinearProgressIndicator(
                                progress = { if (index <= pagerState.currentPage) 1f else 0.25f },
                                modifier = Modifier.weight(1f).height(4.dp).clip(CircleShape),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(imageVector = SimpIcons.Close, contentDescription = stringResource(Res.string.blend_story_close))
                        }
                    }
                }

                // Single-pointer accessible Previous / Next controls mirroring tap zones (WCAG 2.5.7 / 2.1.1)
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 24.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = {
                            scope.launch {
                                if (pagerState.currentPage > 0) {
                                    pagerState.animateScrollToPage(pagerState.currentPage - 1)
                                }
                            }
                        },
                        enabled = pagerState.currentPage > 0,
                    ) {
                        Icon(
                            imageVector = SimpIcons.ArrowBackIosNew,
                            contentDescription = stringResource(Res.string.blend_story_previous),
                        )
                    }
                    IconButton(
                        onClick = {
                            scope.launch {
                                if (pagerState.currentPage < 2) {
                                    pagerState.animateScrollToPage(pagerState.currentPage + 1)
                                }
                            }
                        },
                        enabled = pagerState.currentPage < 2,
                    ) {
                        Icon(
                            imageVector = SimpIcons.ArrowForwardIos,
                            contentDescription = stringResource(Res.string.blend_story_next),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StorySlideVibe(overlay: BlendOverlayV1) {
    val (headline, description) =
        when (overlay.story.vibeArchetype) {
            "HIGH_OVERLAP_TWINS" -> "Sonic Twins" to "You live in the same headphones."
            "BRIDGE_BUILDERS" -> "Common Ground" to "Different worlds, connected by shared favorites."
            "GENRE_COLLISION" -> "Opposites Attract" to "Pure musical discovery territory."
            "FRESH_DISCOVERY_CREW" -> "Trendsetters" to "Driven by this week's newest obsessions."
            else -> "Your Blend Vibe" to "A daily mix built from everyone's rotation."
        }

    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BlendProceduralCover(
            seedHex = overlay.epochSeedHex,
            memberCount = overlay.memberStats.size.coerceAtLeast(2),
            matchPct = overlay.groupMatchPct,
            modifier = Modifier.size(180.dp),
        )
        Spacer(modifier = Modifier.height(28.dp))
        Text(
            text = "${overlay.groupMatchPct}% Taste Match",
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = headline,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun StorySlideAnchor(
    overlay: BlendOverlayV1,
    memberDirectory: Map<String, ContributorBadgeUi>,
    onPlayAnchorTrack: ((String) -> Unit)?,
) {
    val story = overlay.story
    val anchorId = story.anchorTrackId
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = if (anchorId != null) "The Song That Brings You Together" else "Your Sound Bridge",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(20.dp))
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = MaterialTheme.shapes.extraLarge,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (anchorId != null) {
                    Text(
                        text = story.anchorTrackTitle ?: "Shared Favorite",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    if (!story.anchorTrackArtist.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = story.anchorTrackArtist.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    if (story.anchorContributors.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                            story.anchorContributors.take(4).forEach { uid ->
                                val member = memberDirectory[uid]
                                UserAvatar(
                                    avatarUrl = member?.avatarUrl,
                                    displayName = member?.displayName ?: "Friend",
                                    size = 28.dp,
                                )
                            }
                        }
                    }
                    if (onPlayAnchorTrack != null) {
                        Spacer(modifier = Modifier.height(16.dp))
                        FilledTonalButton(onClick = { onPlayAnchorTrack(anchorId) }) {
                            Icon(imageVector = SimpIcons.PlayArrow, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Play Now")
                        }
                    }
                } else {
                    val sharedText =
                        story.topSharedArtists.takeIf { it.isNotEmpty() }?.joinToString(" • ")
                            ?: "Fresh tracks bridging everyone's rotation"
                    Text(
                        text = sharedText,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun StorySlideMembers(
    overlay: BlendOverlayV1,
    memberDirectory: Map<String, ContributorBadgeUi>,
    onShareCard: (() -> Unit)?,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 72.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "What Everyone Brings",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Spacer(modifier = Modifier.height(16.dp))
        overlay.memberStats.forEach { stat ->
            val member = memberDirectory[stat.userId]
            val signature = overlay.story.memberSignatures[stat.userId]
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    UserAvatar(
                        avatarUrl = member?.avatarUrl,
                        displayName = member?.displayName ?: "Friend",
                        size = 40.dp,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = member?.displayName ?: "Friend",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text =
                                when {
                                    stat.isWarmingUp -> "Warming up • Play a few songs to contribute"
                                    !signature.isNullOrBlank() -> "$signature • ${stat.attributedTrackCount} tracks"
                                    else -> "${stat.attributedTrackCount} tracks"
                                },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (onShareCard != null) {
            Spacer(modifier = Modifier.height(20.dp))
            Button(
                onClick = onShareCard,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(imageVector = SimpIcons.Share, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Share Blend Card")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlendTrackWhySheet(
    whyUi: BlendTrackWhyUi,
    onDismiss: () -> Unit,
    onHideFromBlend: (() -> Unit)? = null,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text(
                text = stringResource(Res.string.blend_why_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${whyUi.title} • ${whyUi.artistName}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = CircleShape,
            ) {
                Text(
                    text =
                        stringResource(
                            if (whyUi.isMutualFavorite) Res.string.blend_why_mutual_favorite else Res.string.blend_why_taste_bridge,
                        ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
            whyUi.contributors.forEach { contributor ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(vertical = 6.dp),
                ) {
                    UserAvatar(
                        avatarUrl = contributor.avatarUrl,
                        displayName = contributor.displayName,
                        size = 32.dp,
                    )
                    Text(
                        text = contributor.displayName,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
            if (onHideFromBlend != null) {
                Spacer(modifier = Modifier.height(16.dp))
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onHideFromBlend()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(Res.string.blend_hide_track))
                }
            }
            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlendInviteCreationSheet(
    state: BlendInviteUiState,
    onCopyLink: (String) -> Unit,
    onShareLink: (String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    candidateState: BlendCandidateInviteUiState = BlendCandidateInviteUiState(),
    onSearchCandidates: (String) -> Unit = {},
    onInviteCandidate: (String) -> Unit = {},
    onPasteInviteLink: (String) -> Unit = {},
    onRequestCopyLink: () -> Unit = onRetry,
    onRequestShareLink: () -> Unit = onRetry,
) {
    var showPasteInput by remember { mutableStateOf(false) }
    var pastedLink by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp)) {
            Text(
                text = stringResource(Res.string.blend_invite_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(Res.string.blend_invite_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(18.dp))

            when (state) {
                BlendInviteUiState.Idle -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = onRequestCopyLink,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(Res.string.blend_invite_copy))
                        }
                        Button(
                            onClick = onRequestShareLink,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(Res.string.blend_invite_share))
                        }
                    }
                }
                BlendInviteUiState.MintingLink -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        Text(stringResource(Res.string.blend_invite_creating))
                    }
                }
                is BlendInviteUiState.Ready -> {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth().clickable { onCopyLink(state.webUrl) },
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = state.webUrl,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(imageVector = SimpIcons.ContentCopy, contentDescription = stringResource(Res.string.blend_invite_copy))
                        }
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { onCopyLink(state.webUrl) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(Res.string.blend_invite_copy))
                        }
                        Button(
                            onClick = { onShareLink(state.webUrl) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(Res.string.blend_invite_share))
                        }
                    }
                    if (state.capsuleSyncingInBackground) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Text(
                                text = stringResource(Res.string.blend_invite_syncing_capsule),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                is BlendInviteUiState.Error -> {
                    Text(
                        text = state.reason,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = onRetry,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(Res.string.blend_retry))
                    }
                }
            }
            Spacer(modifier = Modifier.height(18.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Invite friends directly",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(8.dp))
            androidx.compose.material3.OutlinedTextField(
                value = candidateState.query,
                onValueChange = onSearchCandidates,
                singleLine = true,
                placeholder = { Text("Search by display name") },
                modifier = Modifier.fillMaxWidth(),
            )
            if (candidateState.isSearching) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Text(
                        text = "Searching…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (!candidateState.statusMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = candidateState.statusMessage,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (candidateState.candidates.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                androidx.compose.foundation.lazy.LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(
                        count = candidateState.candidates.size,
                        key = { candidateState.candidates[it].userId },
                    ) { idx ->
                        val candidate = candidateState.candidates[idx]
                        val isInviting = candidate.userId in candidateState.invitingUserIds
                        val isInvited = candidate.userId in candidateState.invitedUserIds
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            UserAvatar(
                                avatarUrl = candidate.avatarUrl,
                                displayName = candidate.displayName,
                                size = 34.dp,
                            )
                            Text(
                                text = candidate.displayName ?: "Streamify listener",
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            androidx.compose.material3.FilledTonalButton(
                                onClick = { onInviteCandidate(candidate.userId) },
                                enabled = !isInviting && !isInvited,
                            ) {
                                Text(
                                    when {
                                        isInvited -> "Invited"
                                        isInviting -> "Sending…"
                                        else -> "Invite"
                                    },
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            androidx.compose.material3.TextButton(
                onClick = { showPasteInput = !showPasteInput },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text("Have an invite link? Paste it here")
            }
            if (showPasteInput) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    androidx.compose.material3.OutlinedTextField(
                        value = pastedLink,
                        onValueChange = { pastedLink = it },
                        singleLine = true,
                        placeholder = { Text("https://streamify.app/blend#t=…") },
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            if (pastedLink.isNotBlank()) {
                                onPasteInviteLink(pastedLink.trim())
                            }
                        },
                        enabled = pastedLink.isNotBlank(),
                    ) {
                        Text("Join")
                    }
                }
            }
            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlendJoiningOverlaySheet(
    step: BlendJoinStep,
    inviterName: String?,
    inviterAvatarUrl: String?,
    errorMessage: String?,
    onConfirmJoin: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            UserAvatar(
                avatarUrl = inviterAvatarUrl,
                displayName = inviterName ?: "Friend",
                size = 64.dp,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text =
                    if (!inviterName.isNullOrBlank()) {
                        stringResource(Res.string.blend_join_named, inviterName)
                    } else {
                        stringResource(Res.string.blend_join_generic)
                    },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(8.dp))

            when (step) {
                BlendJoinStep.IDLE -> {
                    Text(
                        text = "Your private Taste Capsule will be combined into a 50-track daily playlist.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    Button(onClick = onConfirmJoin, modifier = Modifier.fillMaxWidth()) {
                        Text("Join Blend")
                    }
                }
                BlendJoinStep.SYNCING_TASTE,
                BlendJoinStep.JOINING_INVITE,
                BlendJoinStep.BLENDING_TASTES,
                -> {
                    val label =
                        when (step) {
                            BlendJoinStep.SYNCING_TASTE -> "Syncing your taste…"
                            BlendJoinStep.JOINING_INVITE -> "Joining Blend…"
                            BlendJoinStep.BLENDING_TASTES -> "Blending tastes…"
                            else -> ""
                        }
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(text = label, style = MaterialTheme.typography.bodyMedium)
                }
                BlendJoinStep.FAILED -> {
                    Text(
                        text = errorMessage ?: "Unable to join Blend",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(onClick = onDismiss) { Text("Close") }
                        Button(onClick = onConfirmJoin) { Text("Retry") }
                    }
                }
            }
            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

private fun ContributorBadgeUi.firstName(): String = displayName.trim().substringBefore(' ').ifBlank { displayName }