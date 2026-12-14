package com.maxrave.simpmusic.ui.screen.other

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import com.maxrave.simpmusic.ui.icon.UnfoldLess
import com.maxrave.simpmusic.ui.icon.UnfoldMore
import com.maxrave.simpmusic.ui.screen.home.analytics.formatChartDay
import com.maxrave.simpmusic.ui.screen.home.analytics.formatChartDayShort
import com.maxrave.simpmusic.ui.screen.home.analytics.formatListeningTime
import com.maxrave.simpmusic.ui.screen.home.wrapped.formatCount
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import com.maxrave.simpmusic.ui.theme.motionSpec
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.AdminErrorKind
import com.maxrave.simpmusic.viewModel.DiagnosticAnnouncementKind
import com.maxrave.simpmusic.viewModel.AdminEvent
import com.maxrave.simpmusic.viewModel.AdminSectionState
import com.maxrave.simpmusic.viewModel.AdminUiState
import com.maxrave.simpmusic.viewModel.AdminViewModel
import com.maxrave.simpmusic.viewModel.ListenersContent
import com.maxrave.simpmusic.viewModel.PendingRoleChange
import com.streamify.navigation.MotionResolver
import com.streamify.sdui.SduiRuntimeConfig
import com.streamify.supabase.UserProfile
import com.streamify.supabase.v5.AdminDashboardStatsDto
import com.streamify.supabase.v5.AdminFleetOverviewResponseDto
import com.streamify.supabase.v5.AdminFleetRowDto
import com.streamify.supabase.v5.AdminListenerDeviceDto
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
        is AdminEvent.DiagnosticAnnounced -> when (event.kind) {
            DiagnosticAnnouncementKind.ForceStaticOn -> stringResource(Res.string.admin_ann_force_static_on)
            DiagnosticAnnouncementKind.ForceStaticOff -> stringResource(Res.string.admin_ann_force_static_off)
            DiagnosticAnnouncementKind.AffectOn -> stringResource(Res.string.admin_ann_affect_on)
            DiagnosticAnnouncementKind.AffectOff -> stringResource(Res.string.admin_ann_affect_off)
            DiagnosticAnnouncementKind.SduiCacheReset -> stringResource(Res.string.admin_ann_sdui_cache_reset)
            DiagnosticAnnouncementKind.SduiTriggersReset -> stringResource(Res.string.admin_ann_sdui_triggers_reset)
        }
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
        stringResource(Res.string.admin_tab_diagnostics),
    )
    // Saved tab indices from the pre-redesign 8-tab layout (SDUI=6/Brain=7, interim 4-tab Brain=4)
    // clamp onto Diagnostics instead of indexing past the new row.
    val effectiveTab = minOf(selectedTab, tabs.lastIndex)
    LaunchedEffect(effectiveTab) {
        if (effectiveTab == 3) viewModel.refreshDiagnostics()
    }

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
                selectedTabIndex = effectiveTab,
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
                targetState = effectiveTab,
                animationSpec = motionSpec(tween(150)),
                label = "admin_tab",
                modifier = Modifier.fillMaxSize(),
            ) { tab ->
                when (tab) {
                    0 -> AdminOverviewTab(
                        overview = state.overview,
                        fleetOverview = state.fleetOverview,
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
                    else -> AdminDiagnosticsTab(
                        state = state,
                        onSduiScreenEnabled = viewModel::setSduiScreenEnabled,
                        onResetSduiCache = viewModel::resetSduiCache,
                        onResetSduiTriggers = viewModel::resetSduiTriggers,
                        onForceStaticChange = viewModel::setForceStaticPolicyV1,
                        onAffectEnabledChange = viewModel::setAffectEnabled,
                    )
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
            devices = state.detailDevices,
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
    fleetOverview: AdminSectionState<AdminFleetOverviewResponseDto>,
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

                    item {
                        AdminSectionHeading(stringResource(Res.string.admin_section_trend))
                        Spacer(modifier = Modifier.height(12.dp))
                        AdminTrendChart(trend = data.trend14d)
                    }

                    item {
                        AdminSectionHeading(stringResource(Res.string.admin_section_version_fleet))
                        Spacer(modifier = Modifier.height(12.dp))
                        AdminVersionFleetSection(fleetOverview = fleetOverview)
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminVersionFleetSection(
    fleetOverview: AdminSectionState<AdminFleetOverviewResponseDto>,
) {
    when (fleetOverview) {
        is AdminSectionState.Loading -> {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        is AdminSectionState.Error -> {
            Text(
                text = stringResource(Res.string.admin_fleet_error),
                style = typo().bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        is AdminSectionState.Content -> {
            val rows = fleetOverview.data.fleet
                .sortedWith(compareByDescending<AdminFleetRowDto> { it.versionCode }.thenByDescending { it.activeDevices24h })
            if (rows.isEmpty()) {
                Text(
                    text = stringResource(Res.string.admin_fleet_empty),
                    style = typo().bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return
            }
            val totalRegistered = rows.sumOf { it.totalRegisteredDevices }.coerceAtLeast(1L)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.take(15).forEach { row ->
                    val fraction = (row.totalRegisteredDevices.toFloat() / totalRegistered.toFloat()).coerceIn(0.02f, 1f)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(
                                        Res.string.admin_fleet_version_title,
                                        row.appVersion,
                                        row.versionCode,
                                    ),
                                    style = typo().titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = stringResource(
                                        Res.string.admin_fleet_platform_flavor,
                                        row.platform,
                                        row.buildFlavor,
                                    ),
                                    style = typo().labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                            )
                            Text(
                                text = stringResource(
                                    Res.string.admin_fleet_counts,
                                    formatCount(row.activeDevices24h.toLong()),
                                    formatCount(row.onlineUsers5m.toLong()),
                                    formatCount(row.totalRegisteredDevices),
                                ),
                                style = typo().bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminTrendChart(trend: List<com.streamify.supabase.v5.AdminTrendDayDto>) {
    if (trend.isEmpty() || trend.all { it.dau == 0 && it.plays == 0L }) {
        Text(
            text = stringResource(Res.string.admin_trend_empty),
            style = typo().bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    val maxDau = trend.maxOf { it.dau }.coerceAtLeast(1)
    val maxPlays = trend.maxOf { it.plays }.coerceAtLeast(1L)
    val reduceMotion = LocalReduceMotion.current
    val progress = remember { Animatable(if (reduceMotion) 1f else 0f) }
    LaunchedEffect(reduceMotion) {
        if (!reduceMotion) {
            progress.animateTo(1f, tween(300, easing = MotionResolver.DecelerateEasing))
        }
    }
    var expanded by rememberSaveable { mutableStateOf(false) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AdminCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                AdminTrendLegend(
                    dotColor = MaterialTheme.colorScheme.primary,
                    label = stringResource(Res.string.admin_trend_dau),
                    maxValue = formatCount(maxDau.toLong()),
                )
                AdminTrendLegend(
                    dotColor = MaterialTheme.colorScheme.tertiary,
                    label = stringResource(Res.string.admin_trend_plays),
                    maxValue = formatCount(maxPlays),
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            val trendSummary = stringResource(
                Res.string.admin_trend_summary,
                formatCount(maxDau.toLong()),
                formatCount(maxPlays),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(152.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = trendSummary
                    },
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    trend.forEach { day ->
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(9.dp)
                                    .height((144 * trendBarFraction(day.dau.toLong(), maxDau.toLong()) * progress.value).dp)
                                    .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                            Box(
                                modifier = Modifier
                                    .width(9.dp)
                                    .height((144 * trendBarFraction(day.plays, maxPlays) * progress.value).dp)
                                    .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                                    .background(MaterialTheme.colorScheme.tertiary),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = trendDateShort(trend.first().date),
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = trendDateShort(trend[trend.size / 2].date),
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = trendDateShort(trend.last().date),
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (expanded) SimpIcons.UnfoldLess else SimpIcons.UnfoldMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(
                        if (expanded) Res.string.admin_hide_daily_values else Res.string.admin_show_daily_values,
                    ),
                    style = typo().titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            if (expanded) {
                trend.forEachIndexed { index, day ->
                    if (index > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = trendDateFull(day.date),
                            style = typo().bodyMedium.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = formatCount(day.dau.toLong()),
                            style = typo().bodyMedium.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = formatCount(day.plays),
                            style = typo().bodyMedium.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminTrendLegend(
    dotColor: androidx.compose.ui.graphics.Color,
    label: String,
    maxValue: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Text(
            text = label,
            style = typo().bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = maxValue,
            style = typo().bodySmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

internal fun trendBarFraction(value: Long, max: Long): Float {
    if (max <= 0L) return 0f
    return (value.toFloat() / max.toFloat()).coerceIn(0f, 1f)
}

private fun parseTrendDate(raw: String): kotlinx.datetime.LocalDate? =
    runCatching { kotlinx.datetime.LocalDate.parse(raw) }.getOrNull()

@Composable
private fun trendDateShort(raw: String): String {
    val parsed = parseTrendDate(raw) ?: return raw
    return formatChartDayShort(parsed)
}

@Composable
private fun trendDateFull(raw: String): String {
    val parsed = parseTrendDate(raw) ?: return raw
    return formatChartDay(parsed)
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
                val durationSec = track.durationSec
                if (durationSec == null || durationSec <= 0) {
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
    devices: AdminSectionState<List<AdminListenerDeviceDto>>,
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
            val topTrack = user.topTrack
            if (!topTrack.isNullOrBlank()) {
                AdminDetailRow(
                    label = stringResource(Res.string.admin_top_track_label),
                    value = topTrack,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            AdminSectionHeading(stringResource(Res.string.admin_listener_devices_heading))
            Spacer(modifier = Modifier.height(8.dp))
            AdminListenerDevicesSection(devices = devices)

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
private fun AdminListenerDevicesSection(
    devices: AdminSectionState<List<AdminListenerDeviceDto>>,
) {
    when (devices) {
        is AdminSectionState.Loading -> {
            Text(
                text = stringResource(Res.string.admin_listener_devices_loading),
                style = typo().bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        is AdminSectionState.Error -> {
            Text(
                text = stringResource(Res.string.admin_listener_devices_error),
                style = typo().bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        is AdminSectionState.Content -> {
            val list = devices.data
            if (list.isEmpty()) {
                Text(
                    text = stringResource(Res.string.admin_listener_devices_empty),
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                list.take(5).forEach { device ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(
                                        Res.string.admin_fleet_version_title,
                                        device.appVersion,
                                        device.versionCode,
                                    ),
                                    style = typo().labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (device.isRevoked) {
                                    Text(
                                        text = stringResource(Res.string.admin_listener_device_revoked),
                                        style = typo().labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            val lastSeen = device.lastActiveAt?.takeIf { it.isNotBlank() }?.let { relativeAgoLabel(it) }
                            val subtitle = buildString {
                                append(
                                    stringResource(
                                        Res.string.admin_fleet_platform_flavor,
                                        device.platform,
                                        device.buildFlavor,
                                    ),
                                )
                                if (!lastSeen.isNullOrBlank()) {
                                    append(" · ")
                                    append(lastSeen)
                                }
                            }
                            Text(
                                text = subtitle,
                                style = typo().bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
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
    val parsed = runCatching { kotlinx.datetime.LocalDate.parse(datePart) }.getOrNull() ?: return datePart
    return formatChartDay(parsed)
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

private enum class AdminDiagConfirm {
    ResetCache,
    ResetTriggers,
    AffectOff,
}

@Composable
private fun AdminDiagnosticsTab(
    state: AdminUiState,
    onSduiScreenEnabled: (String, Boolean) -> Unit,
    onResetSduiCache: () -> Unit,
    onResetSduiTriggers: () -> Unit,
    onForceStaticChange: (Boolean) -> Unit,
    onAffectEnabledChange: (Boolean) -> Unit,
) {
    var pendingConfirm by remember { mutableStateOf<AdminDiagConfirm?>(null) }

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
            item {
                Column {
                    AdminSectionHeading(stringResource(Res.string.admin_section_sdui))
                    Spacer(modifier = Modifier.height(12.dp))
                    if (!state.diagnosticsLoaded) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp)
                                .clip(AdminCardShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        )
                    } else if (state.sduiSnapshot != null) {
                        com.streamify.sdui.compose.diagnostics.SduiDiagnosticsCard(
                            snapshot = state.sduiSnapshot,
                            onResetSduiCache = { pendingConfirm = AdminDiagConfirm.ResetCache },
                            onResetPromosAndNudges = { pendingConfirm = AdminDiagConfirm.ResetTriggers },
                        )
                    } else {
                        Text(
                            text = stringResource(Res.string.admin_diag_unavailable),
                            style = typo().bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = AdminCardShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        AdminDetailRow(
                            label = stringResource(Res.string.admin_active_runtimes),
                            value = "${formatCount(state.sduiActiveRuntimes.toLong())} / " +
                                formatCount(SduiRuntimeConfig.SCREEN_SPECS.size.toLong()),
                        )
                        SduiRuntimeConfig.SCREEN_SPECS.forEachIndexed { index, spec ->
                            if (index > 0) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                            AdminSwitchRow(
                                label = spec.screenId,
                                caption = stringResource(Res.string.admin_preload_tier, spec.preloadTier.name),
                                checked = state.sduiScreenEnabled[spec.screenId] ?: true,
                                onCheckedChange = { enabled -> onSduiScreenEnabled(spec.screenId, enabled) },
                            )
                        }
                    }
                }
            }

            item {
                Column {
                    AdminSectionHeading(stringResource(Res.string.admin_section_brain))
                    Spacer(modifier = Modifier.height(12.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = AdminCardShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            if (!state.diagnosticsLoaded) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(120.dp)
                                        .clip(AdminInnerShape)
                                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                )
                            } else if (state.brainDiagnostics == null && state.affectDiagnostics == null) {
                                Text(
                                    text = stringResource(Res.string.admin_diag_unavailable),
                                    style = typo().bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                val brain = state.brainDiagnostics
                                if (brain != null) {
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_prior_version),
                                        value = formatCount(brain.priorVersion),
                                    )
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_prior_load_time),
                                        value = stringResource(Res.string.admin_diag_ms, formatCount(brain.priorLoadMs)),
                                    )
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_prior_memory),
                                        value = stringResource(Res.string.admin_diag_kb, formatCount(brain.priorRamBytes / 1024)),
                                    )
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_dropped_signals),
                                        value = formatCount(brain.droppedSignalCount),
                                    )
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_active_arm),
                                        value = brain.activePolicyArm,
                                    )
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_ess),
                                        value = formatCount(brain.rollingEss30d.toLong()),
                                    )
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_dr_estimate),
                                        value = ((brain.drEstimateVsBaseline * 1000).toInt() / 1000.0).toString(),
                                    )
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_examined),
                                        value = formatPercent(brain.examinedImpressionRate * 100),
                                    )
                                    AdminSwitchRow(
                                        label = stringResource(Res.string.admin_force_static_label),
                                        checked = state.forceStaticPolicyV1,
                                        onCheckedChange = onForceStaticChange,
                                    )
                                }

                                val affect = state.affectDiagnostics
                                if (affect != null) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant,
                                        modifier = Modifier.padding(vertical = 12.dp),
                                    )
                                    Text(
                                        text = stringResource(Res.string.admin_section_affect),
                                        style = typo().titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier
                                            .padding(bottom = 4.dp)
                                            .semantics { heading() },
                                    )
                                    AdminSwitchRow(
                                        label = stringResource(Res.string.admin_affect_scoring_label),
                                        checked = state.affectEnabled,
                                        onCheckedChange = { enabled ->
                                            if (enabled) {
                                                onAffectEnabledChange(true)
                                            } else {
                                                pendingConfirm = AdminDiagConfirm.AffectOff
                                            }
                                        },
                                    )
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_psychology_weight),
                                        value = affect.psychologyWeight.toString(),
                                    )
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_mood_aware),
                                        value = stringResource(
                                            if (affect.moodAwareRankingEnabled) Res.string.admin_on else Res.string.admin_off,
                                        ),
                                    )
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_anti_rumination),
                                        value = stringResource(
                                            if (affect.antiRuminationActive) Res.string.admin_on else Res.string.admin_off,
                                        ),
                                    )
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_iso_phase),
                                        value = affect.isoPhase.name,
                                    )
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_dormant_nostalgia),
                                        value = formatCount(affect.dormantNostalgiaCount.toLong()),
                                    )

                                    Text(
                                        text = stringResource(Res.string.admin_diag_goal_posterior),
                                        style = typo().bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                                    )
                                    affect.goalPosterior.distribution.entries
                                        .sortedByDescending { it.value }
                                        .forEach { (goal, probability) ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            ) {
                                                Text(
                                                    text = goal.name,
                                                    style = typo().bodyMedium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.width(132.dp),
                                                )
                                                Box(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .height(8.dp)
                                                        .clip(RoundedCornerShape(4.dp))
                                                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxHeight()
                                                            .fillMaxWidth(probability.toFloat().coerceIn(0f, 1f))
                                                            .clip(RoundedCornerShape(4.dp))
                                                            .background(MaterialTheme.colorScheme.primary),
                                                    )
                                                }
                                                Text(
                                                    text = formatPercent(probability * 100),
                                                    style = typo().bodyMedium.copy(fontFeatureSettings = "tnum"),
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                )
                                            }
                                        }
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_confidence),
                                        value = formatPercent(affect.goalPosterior.confidence * 100),
                                    )

                                    val session = affect.lastSession
                                    if (session == null) {
                                        AdminDetailRow(
                                            label = stringResource(Res.string.admin_diag_last_session),
                                            value = stringResource(Res.string.admin_diag_no_session),
                                        )
                                    } else {
                                        AdminDetailRow(
                                            label = stringResource(Res.string.admin_diag_peak_end),
                                            value = formatPercent(session.peakEndScore * 100),
                                        )
                                        AdminDetailRow(
                                            label = stringResource(Res.string.admin_diag_tracks),
                                            value = formatCount(session.trackCount.toLong()),
                                        )
                                        AdminDetailRow(
                                            label = stringResource(Res.string.admin_diag_dominant_goal),
                                            value = session.dominantGoal.name,
                                        )
                                        AdminDetailRow(
                                            label = stringResource(Res.string.admin_diag_skip_storm),
                                            value = stringResource(
                                                if (session.endedInSkipStorm) Res.string.admin_on else Res.string.admin_off,
                                            ),
                                        )
                                    }

                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_craving_traps),
                                        value = formatCount(affect.cravingTraps.size.toLong()),
                                    )
                                    if (affect.cravingTraps.isNotEmpty()) {
                                        Text(
                                            text = affect.cravingTraps.joinToString { it.trackKey.value },
                                            style = typo().bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(start = 144.dp, bottom = 4.dp),
                                        )
                                    }
                                    AdminDetailRow(
                                        label = stringResource(Res.string.admin_diag_safe_harbors),
                                        value = formatCount(affect.safeHarbors.size.toLong()),
                                    )
                                    if (affect.safeHarbors.isNotEmpty()) {
                                        Text(
                                            text = affect.safeHarbors.joinToString { it.trackKey.value },
                                            style = typo().bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(start = 144.dp),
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

    when (pendingConfirm) {
        AdminDiagConfirm.ResetCache -> AdminDiagnosticsConfirmDialog(
            title = stringResource(Res.string.admin_reset_cache_title),
            body = stringResource(Res.string.admin_reset_cache_body),
            confirmLabel = stringResource(Res.string.admin_reset_action),
            destructive = false,
            onConfirm = {
                pendingConfirm = null
                onResetSduiCache()
            },
            onCancel = { pendingConfirm = null },
        )
        AdminDiagConfirm.ResetTriggers -> AdminDiagnosticsConfirmDialog(
            title = stringResource(Res.string.admin_reset_triggers_title),
            body = stringResource(Res.string.admin_reset_triggers_body),
            confirmLabel = stringResource(Res.string.admin_reset_action),
            destructive = false,
            onConfirm = {
                pendingConfirm = null
                onResetSduiTriggers()
            },
            onCancel = { pendingConfirm = null },
        )
        AdminDiagConfirm.AffectOff -> AdminDiagnosticsConfirmDialog(
            title = stringResource(Res.string.admin_affect_off_title),
            body = stringResource(Res.string.admin_affect_off_body),
            confirmLabel = stringResource(Res.string.admin_affect_off_action),
            destructive = true,
            onConfirm = {
                pendingConfirm = null
                onAffectEnabledChange(false)
            },
            onCancel = { pendingConfirm = null },
        )
        null -> Unit
    }
}

@Composable
private fun AdminSwitchRow(
    label: String,
    caption: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val onText = stringResource(Res.string.admin_on)
    val offText = stringResource(Res.string.admin_off)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .semantics { stateDescription = if (checked) onText else offText }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = typo().bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (caption != null) {
                Text(
                    text = caption,
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

@Composable
private fun AdminDiagnosticsConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    destructive: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(text = title) },
        text = { Text(text = body) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = if (destructive) {
                    ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.textButtonColors()
                },
            ) {
                Text(text = confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(text = stringResource(Res.string.cancel))
            }
        },
    )
}
