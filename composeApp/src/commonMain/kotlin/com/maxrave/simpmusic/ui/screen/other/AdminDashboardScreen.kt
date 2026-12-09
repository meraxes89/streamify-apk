package com.maxrave.simpmusic.ui.screen.other

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.maxrave.simpmusic.expect.copyToClipboard
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.CheckCircle
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.ContentCopy
import com.maxrave.simpmusic.ui.icon.Error
import com.maxrave.simpmusic.ui.icon.Groups
import com.maxrave.simpmusic.ui.icon.Headphones
import com.maxrave.simpmusic.ui.icon.History
import com.maxrave.simpmusic.ui.icon.Info
import com.maxrave.simpmusic.ui.icon.MusicNote
import com.maxrave.simpmusic.ui.icon.PeopleAlt
import com.maxrave.simpmusic.ui.icon.Person
import com.maxrave.simpmusic.ui.icon.PersonAdd
import com.maxrave.simpmusic.ui.icon.Refresh
import com.maxrave.simpmusic.ui.icon.Search
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.TrendingUp
import com.maxrave.simpmusic.ui.screen.home.analytics.formatChartDay
import com.maxrave.simpmusic.ui.screen.home.analytics.formatListeningTime
import com.maxrave.simpmusic.ui.screen.home.wrapped.formatCount
import com.maxrave.simpmusic.ui.theme.motionSpec
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.AdminErrorKind
import com.maxrave.simpmusic.viewModel.AdminEvent
import com.maxrave.simpmusic.viewModel.AdminSectionState
import com.maxrave.simpmusic.viewModel.AdminUiState
import com.maxrave.simpmusic.viewModel.AdminViewModel
import com.maxrave.simpmusic.viewModel.ListenersContent
import com.maxrave.simpmusic.viewModel.PendingRoleChange
import com.streamify.supabase.UserProfile
import com.streamify.supabase.v5.AdminDashboardStatsDto
import com.streamify.supabase.v5.AdminTopTrackDto
import kotlinx.coroutines.launch
import multiplatform.network.cmptoast.ToastGravity
import multiplatform.network.cmptoast.showToast
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import simpmusic.composeapp.generated.resources.*
import kotlin.time.Clock

private val AdminCardShape = RoundedCornerShape(24.dp)
private val AdminInnerShape = RoundedCornerShape(8.dp)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminDashboardScreen(
    paddingValues: PaddingValues,
    navController: NavController,
    viewModel: AdminViewModel = koinViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    val snackbarHostState = remember { SnackbarHostState() }
    var announcement by remember { mutableStateOf<AdminEvent?>(null) }
    val announcementText = when (val event = announcement) {
        is AdminEvent.RolePromoted -> stringResource(Res.string.admin_promoted, event.name)
        is AdminEvent.RoleRemoved -> stringResource(Res.string.admin_removed)
        is AdminEvent.RoleChangeFailed -> stringResource(Res.string.admin_role_failed, event.name)
        null -> ""
    }
    val undoLabel = stringResource(Res.string.admin_undo)
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event -> announcement = event }
    }
    LaunchedEffect(announcement) {
        val event = announcement ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = announcementText,
            actionLabel = if (event is AdminEvent.RolePromoted) undoLabel else null,
            duration = SnackbarDuration.Short,
        )
        if (result == SnackbarResult.ActionPerformed && event is AdminEvent.RolePromoted) {
            viewModel.undoRoleChange(event.userId, event.name)
        }
    }

    if (state.forbidden) {
        AdminForbiddenContent(
            paddingValues = paddingValues,
            onBack = { navController.popBackStack() },
        )
        return
    }

    val tabs = listOf(
        stringResource(Res.string.admin_tab_overview),
        stringResource(Res.string.admin_tab_top_tracks),
        stringResource(Res.string.admin_tab_listeners),
        stringResource(Res.string.admin_tab_sdui),
        stringResource(Res.string.admin_tab_brain),
    )

    Scaffold(
        modifier = Modifier.fillMaxSize().padding(paddingValues),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(Res.string.admin_title),
                            style = typo().titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = adminFreshnessSubtitle(state.overview),
                            style = typo().bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { navController.popBackStack() }) {
                        Icon(
                            imageVector = SimpIcons.ArrowBackIosNew,
                            contentDescription = stringResource(Res.string.back),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { viewModel.refresh() },
                        enabled = !state.isRefreshing,
                    ) {
                        if (state.isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = SimpIcons.Refresh,
                                contentDescription = stringResource(Res.string.admin_refresh),
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            ScrollableTabRow(
                selectedTabIndex = selectedTab,
                containerColor = MaterialTheme.colorScheme.background,
                contentColor = MaterialTheme.colorScheme.primary,
                edgePadding = 16.dp,
                divider = {},
            ) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = {
                            Text(
                                text = title,
                                style = typo().labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (selectedTab == index) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        },
                    )
                }
            }

            Crossfade(
                targetState = selectedTab,
                animationSpec = motionSpec(tween(150)),
                label = "admin_tab",
                modifier = Modifier.fillMaxSize(),
            ) { tab ->
                when (tab) {
                    0 -> AdminOverviewTab(
                        overview = state.overview,
                        onRetry = viewModel::retryOverview,
                    )
                    1 -> AdminTopTracksTab(
                        topTracks = state.topTracks,
                        windowDays = state.topWindowDays,
                        onWindowChange = viewModel::setTopWindowDays,
                        onRetry = viewModel::retryTopTracks,
                    )
                    2 -> AdminListenersTab(
                        listeners = state.listeners,
                        query = state.listenersQuery,
                        loadingMore = state.listenersLoadingMore,
                        loadMoreFailed = state.listenersLoadMoreFailed,
                        onQueryChange = viewModel::onListenersQueryChange,
                        onRetry = viewModel::retryListeners,
                        onLoadMore = viewModel::loadMoreListeners,
                        onOpenDetail = viewModel::openListenerDetail,
                    )
                    3 -> AdminSduiTab()
                    else -> AdminBrainAffectTab()
                }
            }

            // Stable Polite live region for action results; the snackbar carries the visible copy.
            Box(
                modifier = Modifier
                    .graphicsLayer { alpha = 0f }
                    .semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Text(text = announcementText)
            }
        }
    }

    state.detailUser?.let { user ->
        AdminListenerDetailSheet(
            user = user,
            isSelf = state.detailIsSelf,
            roleActionInFlight = state.roleActionInFlight,
            onDismiss = viewModel::closeListenerDetail,
            onRequestRoleChange = viewModel::requestRoleChange,
        )
    }
    state.pendingRoleChange?.let { pending ->
        AdminRoleConfirmDialog(
            pending = pending,
            inFlight = state.roleActionInFlight,
            onConfirm = viewModel::confirmRoleChange,
            onCancel = viewModel::cancelRoleChange,
        )
    }
}

@Composable
private fun AdminForbiddenContent(
    paddingValues: PaddingValues,
    onBack: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(paddingValues)
            .padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = SimpIcons.Error,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(48.dp),
            )
            Text(
                text = stringResource(Res.string.admin_forbidden_title),
                style = typo().titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(Res.string.admin_forbidden_body),
                style = typo().bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onBack) {
                Text(text = stringResource(Res.string.back))
            }
        }
    }
}

@Composable
private fun adminFreshnessSubtitle(overview: AdminSectionState<AdminDashboardStatsDto>): String =
    when (overview) {
        is AdminSectionState.Loading -> stringResource(Res.string.admin_loading)
        is AdminSectionState.Error -> stringResource(Res.string.admin_error_generic)
        is AdminSectionState.Content -> {
            val updated = overview.data.computedAt?.let { formatTimeOfDay(it) }.orEmpty()
            if (overview.isStaleRefresh) {
                stringResource(Res.string.admin_showing_stale_from, updated)
            } else {
                stringResource(
                    Res.string.admin_updated_at,
                    updated,
                    overview.requestDurationMs ?: 0L,
                )
            }
        }
    }

private fun formatTimeOfDay(isoInstant: String): String = runCatching {
    val local = Instant.parse(isoInstant).toLocalDateTime(TimeZone.currentSystemDefault())
    local.hour.toString().padStart(2, '0') + ":" + local.minute.toString().padStart(2, '0')
}.getOrDefault("")

private fun computedAtAgeMinutes(isoInstant: String?): Long? {
    if (isoInstant == null) return null
    val computedMs = runCatching { Instant.parse(isoInstant).toEpochMilliseconds() }.getOrNull() ?: return null
    val ageMs = Clock.System.now().toEpochMilliseconds() - computedMs
    return if (ageMs < 0) 0L else ageMs / 60_000L
}

@Composable
private fun AdminOverviewTab(
    overview: AdminSectionState<AdminDashboardStatsDto>,
    onRetry: () -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 880.dp)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(32.dp),
            contentPadding = PaddingValues(top = 16.dp, bottom = 32.dp),
        ) {
            when (overview) {
                is AdminSectionState.Loading -> {
                    item {
                        AdminSkeletonCards()
                    }
                }
                is AdminSectionState.Error -> {
                    item {
                        AdminSectionErrorCard(
                            title = stringResource(Res.string.admin_error_listener_stats),
                            kind = overview.kind,
                            retryLabel = stringResource(Res.string.admin_retry_listener_stats),
                            onRetry = onRetry,
                        )
                    }
                }
                is AdminSectionState.Content -> {
                    val data = overview.data
                    val ageMinutes = computedAtAgeMinutes(data.computedAt)
                    if (overview.isStaleRefresh || (ageMinutes != null && ageMinutes > 5)) {
                        item {
                            AdminStaleBanner(
                                updatedAt = data.computedAt?.let { formatTimeOfDay(it) }.orEmpty(),
                                onRetry = onRetry,
                            )
                        }
                    }

                    item {
                        AdminSectionHeading(stringResource(Res.string.admin_section_audience))
                        Spacer(modifier = Modifier.height(12.dp))
                        AdminMetricGrid(
                            cards = listOf(
                                AdminMetric(
                                    label = stringResource(Res.string.admin_metric_listeners_now),
                                    value = formatCount(data.users.online5m.toLong()),
                                    caption = stringResource(
                                        Res.string.admin_caption_playing_now,
                                        formatCount(data.users.playingNow.toLong()),
                                    ),
                                    icon = SimpIcons.PeopleAlt,
                                ),
                                AdminMetric(
                                    label = stringResource(Res.string.admin_metric_active_24h),
                                    value = formatCount(data.users.dau24h.toLong()),
                                    caption = stringResource(Res.string.admin_caption_last_day),
                                    icon = SimpIcons.Person,
                                ),
                                AdminMetric(
                                    label = stringResource(Res.string.admin_metric_active_7d),
                                    value = formatCount(data.users.wau7d.toLong()),
                                    caption = stringResource(Res.string.admin_caption_last_week),
                                    icon = SimpIcons.Person,
                                ),
                                AdminMetric(
                                    label = stringResource(Res.string.admin_metric_active_30d),
                                    value = formatCount(data.users.mau30d.toLong()),
                                    caption = stringResource(Res.string.admin_caption_last_month),
                                    icon = SimpIcons.Person,
                                ),
                                AdminMetric(
                                    label = stringResource(Res.string.admin_metric_stickiness),
                                    value = formatPercent(data.users.stickinessDauMauPct),
                                    caption = stringResource(Res.string.admin_caption_dau_mau),
                                    icon = SimpIcons.TrendingUp,
                                ),
                                AdminMetric(
                                    label = stringResource(Res.string.admin_metric_total_listeners),
                                    value = formatCount(data.users.totalProfiles),
                                    caption = stringResource(Res.string.admin_caption_all_registered),
                                    icon = SimpIcons.Groups,
                                ),
                            ),
                        )
                    }

                    item {
                        AdminSectionHeading(stringResource(Res.string.admin_section_playback))
                        Spacer(modifier = Modifier.height(12.dp))
                        AdminMetricGrid(
                            cards = listOf(
                                AdminMetric(
                                    label = stringResource(Res.string.admin_metric_plays_24h),
                                    value = formatCount(data.playback.plays24h),
                                    caption = stringResource(
                                        Res.string.admin_caption_listened_time,
                                        formatListeningTime(data.playback.listeningSeconds24h),
                                    ),
                                    icon = SimpIcons.Headphones,
                                ),
                                AdminMetric(
                                    label = stringResource(Res.string.admin_metric_plays_7d),
                                    value = formatCount(data.playback.plays7d),
                                    caption = stringResource(
                                        Res.string.admin_caption_listened_time,
                                        formatListeningTime(data.playback.listeningSeconds7d),
                                    ),
                                    icon = SimpIcons.Headphones,
                                ),
                                AdminMetric(
                                    label = stringResource(Res.string.admin_metric_plays_30d),
                                    value = formatCount(data.playback.plays30d),
                                    caption = stringResource(
                                        Res.string.admin_caption_listened_time,
                                        formatListeningTime(data.playback.listeningSeconds30d),
                                    ),
                                    icon = SimpIcons.Headphones,
                                ),
                                AdminMetric(
                                    label = stringResource(Res.string.admin_metric_lifetime_plays),
                                    value = formatCount(data.playback.lifetimePlays),
                                    caption = stringResource(
                                        Res.string.admin_caption_listened_time,
                                        formatListeningTime(data.playback.lifetimeListeningSeconds),
                                    ),
                                    icon = SimpIcons.History,
                                ),
                            ),
                        )
                    }

                    item {
                        AdminSectionHeading(stringResource(Res.string.admin_section_catalog))
                        Spacer(modifier = Modifier.height(12.dp))
                        AdminMetricGrid(
                            cards = listOf(
                                AdminMetric(
                                    label = stringResource(Res.string.admin_metric_catalog_tracks),
                                    value = formatCount(data.catalog.totalTracks),
                                    caption = stringResource(Res.string.admin_caption_indexed),
                                    icon = SimpIcons.MusicNote,
                                ),
                                AdminMetric(
                                    label = stringResource(Res.string.admin_metric_verified),
                                    value = formatCount(data.catalog.verifiedTracks),
                                    caption = stringResource(
                                        Res.string.admin_caption_verified_tracks,
                                        formatCount(data.catalog.verifiedTracks),
                                        formatCount(data.catalog.totalTracks),
                                    ),
                                    icon = SimpIcons.CheckCircle,
                                ),
                                AdminMetric(
                                    label = stringResource(Res.string.admin_metric_zero_duration),
                                    value = formatCount(data.catalog.zeroDurationTracks),
                                    caption = stringResource(Res.string.admin_caption_zero_duration_needs_metadata),
                                    icon = SimpIcons.Error,
                                    warning = true,
                                ),
                                AdminMetric(
                                    label = stringResource(Res.string.admin_metric_avg_quality),
                                    value = formatOneDecimal(data.catalog.avgQualityScore),
                                    caption = stringResource(Res.string.admin_caption_metadata_quality),
                                    icon = SimpIcons.Info,
                                ),
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminSectionHeading(text: String) {
    Text(
        text = text,
        style = typo().titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { heading() },
    )
}

@Composable
private fun AdminStaleBanner(
    updatedAt: String,
    onRetry: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AdminCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = SimpIcons.History,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = stringResource(Res.string.admin_showing_stale_from, updatedAt),
                style = typo().bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRetry) {
                Text(text = stringResource(Res.string.admin_retry))
            }
        }
    }
}

@Composable
private fun AdminSectionErrorCard(
    title: String,
    kind: AdminErrorKind,
    retryLabel: String,
    onRetry: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AdminCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = SimpIcons.Error,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = title,
                    style = typo().titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = when (kind) {
                    AdminErrorKind.Offline -> stringResource(Res.string.admin_error_offline)
                    AdminErrorKind.RateLimited -> stringResource(Res.string.admin_error_rate_limited)
                    AdminErrorKind.Server -> stringResource(Res.string.admin_error_server)
                    AdminErrorKind.Unknown -> stringResource(Res.string.admin_error_generic)
                },
                style = typo().bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onRetry) {
                Text(text = retryLabel)
            }
        }
    }
}

private data class AdminMetric(
    val label: String,
    val value: String,
    val caption: String,
    val icon: ImageVector,
    val warning: Boolean = false,
)

@Composable
private fun AdminMetricGrid(cards: List<AdminMetric>) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 340.dp) 1 else 2
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            cards.chunked(columns).forEach { rowCards ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    rowCards.forEach { card ->
                        AdminMetricCard(
                            metric = card,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (rowCards.size < columns) {
                        Spacer(modifier = Modifier.weight((columns - rowCards.size).toFloat()))
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminMetricCard(
    metric: AdminMetric,
    modifier: Modifier = Modifier,
) {
    val accent = if (metric.warning) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        modifier = modifier,
        shape = AdminCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = metric.label,
                    style = typo().labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = metric.icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = metric.value,
                style = typo().headlineMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = metric.caption,
                style = typo().bodySmall,
                color = accent,
            )
        }
    }
}

private fun formatPercent(value: Double): String {
    val rounded = kotlin.math.round(value * 10) / 10.0
    return if (rounded % 1.0 == 0.0) "${rounded.toLong()}%" else "$rounded%"
}

private fun formatOneDecimal(value: Double): String {
    val rounded = kotlin.math.round(value * 10) / 10.0
    return if (rounded % 1.0 == 0.0) rounded.toLong().toString() else rounded.toString()
}

@Composable
private fun AdminSkeletonCards() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(3) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                repeat(2) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(112.dp)
                            .clip(AdminCardShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    )
                }
            }
        }
    }
}

@Composable
private fun AdminTopTracksTab(
    topTracks: AdminSectionState<com.streamify.supabase.v5.AdminTopTracksResponseDto>,
    windowDays: Int,
    onWindowChange: (Int) -> Unit,
    onRetry: () -> Unit,
) {
    val options = listOf(7, 30, 90)
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 16.dp, bottom = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Column(modifier = Modifier.widthIn(max = 880.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    options.forEach { days ->
                        val selected = days == windowDays
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = { onWindowChange(days) },
                                ),
                        ) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(Res.string.admin_window_days, days),
                                    style = typo().labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        when (topTracks) {
            is AdminSectionState.Loading -> {
                item {
                    Column(
                        modifier = Modifier.widthIn(max = 880.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        repeat(5) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(72.dp)
                                    .clip(AdminCardShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            )
                        }
                    }
                }
            }
            is AdminSectionState.Error -> {
                item {
                    Column(modifier = Modifier.widthIn(max = 880.dp)) {
                        AdminSectionErrorCard(
                            title = stringResource(Res.string.admin_error_top_tracks),
                            kind = topTracks.kind,
                            retryLabel = stringResource(Res.string.admin_retry_top_tracks),
                            onRetry = onRetry,
                        )
                    }
                }
            }
            is AdminSectionState.Content -> {
                val items = topTracks.data.items
                if (items.isEmpty()) {
                    item {
                        Text(
                            text = stringResource(Res.string.admin_top_tracks_empty, windowDays),
                            style = typo().bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 32.dp),
                        )
                    }
                } else {
                    item {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 880.dp),
                            shape = AdminCardShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Column {
                                items.forEachIndexed { index, track ->
                                    AdminTopTrackRow(track = track)
                                    if (index < items.lastIndex) {
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminTopTrackRow(track: AdminTopTrackDto) {
    val context = LocalPlatformContext.current
    val density = LocalDensity.current
    val coverPx = with(density) { 48.dp.roundToPx() }
    val request = remember(track.trackId, track.thumbUrl, coverPx, context) {
        ImageRequest.Builder(context)
            .data(track.thumbUrl)
            .size(coverPx, coverPx)
            .diskCachePolicy(CachePolicy.ENABLED)
            .diskCacheKey(track.thumbUrl)
            .crossfade(true)
            .build()
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!track.thumbUrl.isNullOrBlank()) {
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(48.dp)
                    .clip(AdminInnerShape),
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = typo().titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artistName,
                style = typo().bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 4.dp),
            ) {
                if (track.metadataAuthority >= 50) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = SimpIcons.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = stringResource(Res.string.admin_verified),
                            style = typo().labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (track.durationSec == null || track.durationSec <= 0) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = SimpIcons.Error,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = stringResource(Res.string.admin_no_duration),
                            style = typo().labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                val lastPlayed = track.lastPlayedAt?.let { relativeAgoLabel(it) }
                if (lastPlayed != null) {
                    Text(
                        text = stringResource(Res.string.admin_last_played, lastPlayed),
                        style = typo().labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = pluralStringResource(
                    Res.plurals.admin_plays_count,
                    track.playCount.toInt(),
                    formatCount(track.playCount),
                ),
                style = typo().titleSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = pluralStringResource(
                    Res.plurals.admin_listeners_count,
                    track.uniqueListeners,
                    formatCount(track.uniqueListeners.toLong()),
                ),
                style = typo().bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = formatListeningTime(track.totalListenedSec),
                style = typo().bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun relativeAgoLabel(isoInstant: String): String {
    val thenMs = runCatching { Instant.parse(isoInstant).toEpochMilliseconds() }.getOrNull()
        ?: return ""
    val diffMs = (Clock.System.now().toEpochMilliseconds() - thenMs).coerceAtLeast(0L)
    val minutes = diffMs / 60_000L
    return when {
        minutes < 1 -> stringResource(Res.string.admin_just_now)
        minutes < 60 -> pluralStringResource(Res.plurals.admin_minutes_ago, minutes.toInt(), minutes)
        minutes < 60 * 24 -> pluralStringResource(
            Res.plurals.admin_hours_ago,
            (minutes / 60).toInt(),
            minutes / 60,
        )
        else -> pluralStringResource(
            Res.plurals.admin_days_ago,
            (minutes / (60 * 24)).toInt(),
            minutes / (60 * 24),
        )
    }
}

@Composable
private fun AdminListenersTab(
    listeners: AdminSectionState<ListenersContent>,
    query: String,
    loadingMore: Boolean,
    loadMoreFailed: Boolean,
    onQueryChange: (String) -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onOpenDetail: (UserProfile) -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 880.dp)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(top = 16.dp, bottom = 32.dp),
        ) {
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    label = { Text(stringResource(Res.string.admin_search_label)) },
                    placeholder = { Text(stringResource(Res.string.admin_search_hint)) },
                    leadingIcon = {
                        Icon(
                            SimpIcons.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    trailingIcon =
                        if (query.isNotEmpty()) {
                            {
                                IconButton(onClick = { onQueryChange("") }) {
                                    Icon(
                                        SimpIcons.Close,
                                        contentDescription = stringResource(Res.string.admin_clear_search),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            when (listeners) {
                is AdminSectionState.Loading -> {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            repeat(5) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(72.dp)
                                        .clip(AdminCardShape)
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                )
                            }
                        }
                    }
                }
                is AdminSectionState.Error -> {
                    item {
                        AdminSectionErrorCard(
                            title = stringResource(Res.string.admin_error_listeners),
                            kind = listeners.kind,
                            retryLabel = stringResource(Res.string.admin_retry_listeners),
                            onRetry = onRetry,
                        )
                    }
                }
                is AdminSectionState.Content -> {
                    val content = listeners.data
                    item {
                        Text(
                            text = stringResource(
                                Res.string.admin_registered_listeners_count,
                                formatCount(content.totalCount),
                            ),
                            style = typo().titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.semantics { heading() },
                        )
                    }

                    if (content.users.isEmpty()) {
                        item {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 32.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (query.isBlank()) {
                                    Text(
                                        text = stringResource(Res.string.admin_empty_listeners),
                                        style = typo().bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    Text(
                                        text = stringResource(Res.string.admin_empty_search, query),
                                        style = typo().bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    TextButton(onClick = { onQueryChange("") }) {
                                        Text(text = stringResource(Res.string.admin_clear_search))
                                    }
                                }
                            }
                        }
                    } else {
                        item {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = AdminCardShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                Column {
                                    content.users.forEachIndexed { index, user ->
                                        AdminListenerRow(
                                            user = user,
                                            onClick = { onOpenDetail(user) },
                                        )
                                        if (index < content.users.lastIndex) {
                                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                        }
                                    }
                                }
                            }
                        }

                        if (content.users.size < content.totalCount) {
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (loadMoreFailed) {
                                        Text(
                                            text = stringResource(Res.string.admin_error_load_more),
                                            style = typo().bodySmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                    FilledTonalButton(
                                        onClick = onLoadMore,
                                        enabled = !loadingMore,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(48.dp),
                                    ) {
                                        if (loadingMore) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.dp,
                                            )
                                        } else {
                                            Text(
                                                text = if (loadMoreFailed) {
                                                    stringResource(Res.string.admin_retry)
                                                } else {
                                                    stringResource(Res.string.admin_load_more)
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminListenerRow(
    user: UserProfile,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AdminAvatar(user = user, size = 42.dp)

        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = user.displayName.ifBlank { stringResource(Res.string.admin_anonymous_listener) },
                    style = typo().titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (user.isAdmin) {
                    AdminBadge()
                }
            }
            Text(
                text = user.email.ifBlank { stringResource(Res.string.admin_anonymous_listener) },
                style = typo().bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Column(horizontalAlignment = Alignment.End) {
            val lastActive = user.lastActiveAt.takeIf { it.isNotBlank() }?.let { relativeAgoLabel(it) }
            if (!lastActive.isNullOrBlank()) {
                Text(
                    text = lastActive,
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = pluralStringResource(
                    Res.plurals.admin_plays_count,
                    user.totalPlays,
                    formatCount(user.totalPlays.toLong()),
                ),
                style = typo().bodySmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AdminAvatar(user: UserProfile, size: androidx.compose.ui.unit.Dp) {
    if (user.avatarUrl.isNotBlank()) {
        val context = LocalPlatformContext.current
        val density = LocalDensity.current
        val sizePx = with(density) { size.roundToPx() }
        val request = remember(user.avatarUrl, sizePx, context) {
            ImageRequest.Builder(context)
                .data(user.avatarUrl)
                .size(sizePx, sizePx)
                .diskCachePolicy(CachePolicy.ENABLED)
                .diskCacheKey(user.avatarUrl)
                .crossfade(true)
                .build()
        }
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size).clip(CircleShape),
        )
    } else {
        val initials = user.displayName.trim().split(Regex("\\s+"))
            .take(2)
            .mapNotNull { it.firstOrNull()?.uppercaseChar()?.toString() }
            .joinToString("")
            .ifBlank { user.email.firstOrNull()?.uppercaseChar()?.toString() ?: "?" }
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initials,
                style = typo().labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

@Composable
private fun AdminBadge() {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Text(
            text = stringResource(Res.string.admin_badge_admin),
            style = typo().labelSmall.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AdminListenerDetailSheet(
    user: UserProfile,
    isSelf: Boolean,
    roleActionInFlight: Boolean,
    onDismiss: () -> Unit,
    onRequestRoleChange: (UserProfile, Boolean) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val copied = stringResource(Res.string.copied_to_clipboard)

    ModalBottomSheet(
        onDismissRequest = { if (!roleActionInFlight) onDismiss() },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 32.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(vertical = 8.dp),
            ) {
                AdminAvatar(user = user, size = 48.dp)
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = user.displayName.ifBlank { stringResource(Res.string.admin_anonymous_listener) },
                            style = typo().titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (user.isAdmin) {
                            AdminBadge()
                        }
                    }
                    Text(
                        text = user.email.ifBlank { stringResource(Res.string.admin_anonymous_listener) },
                        style = typo().bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            AdminDetailRow(
                label = stringResource(Res.string.admin_email_label),
                value = user.email.ifBlank { stringResource(Res.string.admin_anonymous_listener) },
                copyable = user.email.isNotBlank(),
                copiedMessage = copied,
            )
            AdminDetailRow(
                label = stringResource(Res.string.admin_member_since),
                value = formatJoinedDate(user.createdAt),
            )
            val lastActive = user.lastActiveAt.takeIf { it.isNotBlank() }?.let { relativeAgoLabel(it) }
            if (!lastActive.isNullOrBlank()) {
                AdminDetailRow(
                    label = stringResource(Res.string.admin_last_active),
                    value = lastActive,
                )
            }
            AdminDetailRow(
                label = stringResource(Res.string.admin_listening_time_label),
                value = formatListeningTime(user.listeningSeconds),
            )
            AdminDetailRow(
                label = stringResource(Res.string.admin_total_plays_label),
                value = formatCount(user.totalPlays.toLong()),
            )
            AdminDetailRow(
                label = stringResource(Res.string.admin_favorite_genre),
                value = user.favoriteGenre,
            )
            if (!user.topTrack.isNullOrBlank()) {
                AdminDetailRow(
                    label = stringResource(Res.string.admin_top_track_label),
                    value = user.topTrack,
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (user.isAdmin) {
                if (isSelf) {
                    Text(
                        text = stringResource(Res.string.admin_this_is_your_account),
                        style = typo().bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                Button(
                    onClick = { onRequestRoleChange(user, false) },
                    enabled = !roleActionInFlight && !isSelf,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    if (roleActionInFlight) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onError,
                        )
                    } else {
                        Icon(
                            SimpIcons.Person,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(Res.string.admin_remove_admin_access))
                    }
                }
            } else {
                Button(
                    onClick = { onRequestRoleChange(user, true) },
                    enabled = !roleActionInFlight,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    if (roleActionInFlight) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(
                            SimpIcons.PersonAdd,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(Res.string.admin_promote_to_admin))
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminDetailRow(
    label: String,
    value: String,
    copyable: Boolean = false,
    copiedMessage: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            style = typo().bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(132.dp),
        )
        Text(
            text = value,
            style = typo().bodyMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (copyable) {
            IconButton(
                onClick = {
                    copyToClipboard(label, value)
                    if (copiedMessage != null) showToast(copiedMessage, ToastGravity.Bottom)
                },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    SimpIcons.ContentCopy,
                    contentDescription = stringResource(Res.string.admin_copy_field, label),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun formatJoinedDate(createdAt: String): String {
    if (createdAt.isBlank()) return "—"
    val datePart = createdAt.take(10)
    return runCatching { formatChartDay(kotlinx.datetime.LocalDate.parse(datePart)) }
        .getOrDefault(datePart)
}

@Composable
private fun AdminRoleConfirmDialog(
    pending: PendingRoleChange,
    inFlight: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val user = pending.user
    val promoting = pending.newIsAdmin
    AlertDialog(
        onDismissRequest = { if (!inFlight) onCancel() },
        title = {
            Text(
                text = stringResource(
                    if (promoting) Res.string.admin_promote_title else Res.string.admin_remove_title,
                    user.displayName,
                ),
            )
        },
        text = {
            Text(
                text = stringResource(
                    if (promoting) Res.string.admin_promote_body else Res.string.admin_remove_body,
                ),
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !inFlight,
                colors = if (promoting) {
                    ButtonDefaults.textButtonColors()
                } else {
                    ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                },
            ) {
                Text(
                    text = stringResource(
                        if (promoting) Res.string.admin_promote_action else Res.string.admin_remove_action,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onCancel,
                enabled = !inFlight,
            ) {
                Text(text = stringResource(Res.string.cancel))
            }
        },
    )
}

@Composable
private fun AdminSduiTab() {
    val scope = rememberCoroutineScope()
    val koin = remember { org.koin.mp.KoinPlatform.getKoin() }
    val collector = remember { koin.getOrNull<com.streamify.sdui.core.diagnostics.SduiDiagnosticsCollector>() }
    val coordinator = remember { koin.getOrNull<com.streamify.sdui.SduiScreenCoordinator>() }
    var snapshot by remember { mutableStateOf<com.streamify.sdui.core.diagnostics.SduiDiagnosticsSnapshot?>(null) }
    var activeRuntimes by remember { mutableIntStateOf(0) }
    var refreshTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(collector, coordinator, refreshTick) {
        snapshot = collector?.snapshot()
        activeRuntimes = coordinator?.activeRuntimeCount() ?: 0
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val current = snapshot
        if (current != null) {
            item(key = "sdui_diagnostics_card") {
                com.streamify.sdui.compose.diagnostics.SduiDiagnosticsCard(
                    snapshot = current,
                    onResetSduiCache = {
                        scope.launch {
                            coordinator?.resetCache()
                            refreshTick++
                        }
                    },
                    onResetPromosAndNudges = {
                        scope.launch {
                            coordinator?.resetTriggers()
                            refreshTick++
                        }
                    },
                )
            }
        } else {
            item(key = "sdui_diagnostics_unavailable") {
                Text(
                    text = "SDUI diagnostics unavailable.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (coordinator != null) {
            item(key = "sdui_runtime_meta") {
                Text(
                    text = "Active LRU runtimes: $activeRuntimes / ${com.streamify.sdui.contract.SduiLimits.MAX_ACTIVE_RUNTIMES}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(
                items = com.streamify.sdui.SduiRuntimeConfig.SCREEN_SPECS,
                key = { it.screenId },
            ) { spec ->
                var enabled by remember(spec.screenId, refreshTick) {
                    mutableStateOf(coordinator.isScreenEnabled(spec.screenId))
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = spec.screenId,
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = "Preload tier: ${spec.preloadTier.name}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = { next ->
                            enabled = next
                            coordinator.setScreenEnabled(spec.screenId, next)
                            refreshTick++
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AdminBrainAffectTab() {
    val koin = remember { org.koin.mp.KoinPlatform.getKoin() }
    val homeBrain = remember { koin.getOrNull<com.streamify.brain.api.HomeBrain>() }
    var snapshot by remember { mutableStateOf<com.streamify.brain.affect.AffectDiagnosticsSnapshot?>(null) }
    var brainDiag by remember { mutableStateOf<com.streamify.brain.api.BrainDiagnosticsSnapshot?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(homeBrain, refreshTick) {
        snapshot = homeBrain?.affectDiagnostics()
        brainDiag = homeBrain?.brainDiagnostics()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "brain_ope_diagnostics") {
            val diag = brainDiag
            var localForceStatic by remember(diag?.forceStaticPolicyV1) {
                mutableStateOf(diag?.forceStaticPolicyV1 ?: false)
            }
            val headerSummary = remember(diag) {
                if (diag == null) {
                    null
                } else {
                    "Prior v${diag.priorVersion} (${diag.priorLoadMs} ms, ${diag.priorRamBytes / 1024} KB) · " +
                        "dropped signals: ${diag.droppedSignalCount}"
                }
            }
            val policySummary = remember(diag) {
                if (diag == null) {
                    null
                } else {
                    "Active arm: ${diag.activePolicyArm} · ESS(30d): ${diag.rollingEss30d.toInt()} · " +
                        "DR lift: ${((diag.drEstimateVsBaseline * 1000).toInt() / 1000.0)} · " +
                        "examined: ${(diag.examinedImpressionRate * 100).toInt()}%"
                }
            }
            val onForceStaticToggle: (Boolean) -> Unit = remember(homeBrain) {
                { forced ->
                    localForceStatic = forced
                    homeBrain?.updateConfig { cfg ->
                        cfg.copy(adaptation = cfg.adaptation.copy(forceStaticPolicyV1 = forced))
                    }
                    refreshTick++
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "HomeBrain OPE & Prior Forensics",
                    style = MaterialTheme.typography.titleSmall,
                )
                if (headerSummary != null && policySummary != null) {
                    Text(
                        text = headerSummary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = policySummary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Force static-v1 kill switch",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Switch(
                            checked = localForceStatic,
                            onCheckedChange = onForceStaticToggle,
                        )
                    }
                }
            }
        }
        item(key = "brain_affect_header") {
            Text(
                text = "HomeBrain affect layer (on-device, shadow by default)",
                style = MaterialTheme.typography.titleSmall,
            )
        }
        val current = snapshot
        if (current == null) {
            item(key = "brain_affect_unavailable") {
                Text(
                    text = "Affect diagnostics unavailable.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            item(key = "brain_affect_weights") {
                Text(
                    text = "Psychology weight: ${current.psychologyWeight} · " +
                        "mood-aware: ${current.moodAwareRankingEnabled} · " +
                        "anti-rumination: ${current.antiRuminationActive}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            item(key = "brain_affect_goals") {
                val goals = current.goalPosterior.distribution.entries
                    .sortedByDescending { it.value }
                    .joinToString { "${it.key}=${(it.value * 100).toInt()}%" }
                Text(
                    text = "Goal posterior: $goals " +
                        "(confidence ${(current.goalPosterior.confidence * 100).toInt()}%)",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            item(key = "brain_affect_iso") {
                Text(
                    text = "Iso phase: ${current.isoPhase} · dormant nostalgia: ${current.dormantNostalgiaCount}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            item(key = "brain_affect_session") {
                val session = current.lastSession
                Text(
                    text = if (session == null) {
                        "No session appraisal yet."
                    } else {
                        "Last session: peak-end ${(session.peakEndScore * 100).toInt()}% · " +
                            "tracks ${session.trackCount} · goal ${session.dominantGoal} · " +
                            "skip-storm ${session.endedInSkipStorm}"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            item(key = "brain_affect_traps") {
                Text(
                    text = "Craving traps: ${current.cravingTraps.joinToString { it.trackKey.value }}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            item(key = "brain_affect_safe") {
                Text(
                    text = "Safe harbors: ${current.safeHarbors.joinToString { it.trackKey.value }}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item(key = "brain_affect_kill") {
            ElevatedButton(onClick = {
                homeBrain?.updateConfig { cfg ->
                    cfg.copy(affect = cfg.affect.copy(psychologyWeight = 0.0, moodAwareRankingEnabled = false))
                }
                refreshTick++
            }) {
                Text("Kill switch (λ = 0, mood-aware off)")
            }
        }
        item(key = "brain_affect_enable") {
            ElevatedButton(onClick = {
                homeBrain?.updateConfig { cfg ->
                    cfg.copy(affect = cfg.affect.copy(psychologyWeight = cfg.affect.maxPsychologyWeight))
                }
                refreshTick++
            }) {
                Text("Enable affect scoring (λ = max)")
            }
        }
    }
}
