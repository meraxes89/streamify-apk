package com.maxrave.simpmusic.ui.screen.other

import androidx.compose.foundation.BorderStroke
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import androidx.navigation.NavController
import com.maxrave.simpmusic.ui.icon.ArrowBackIosNew
import com.maxrave.simpmusic.ui.icon.CalendarToday
import com.maxrave.simpmusic.ui.icon.Error
import com.maxrave.simpmusic.ui.icon.Headphones
import com.maxrave.simpmusic.ui.icon.History
import com.maxrave.simpmusic.ui.icon.Person
import com.maxrave.simpmusic.ui.icon.PersonAdd
import com.maxrave.simpmusic.ui.icon.Refresh
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.ui.icon.Smartphone
import com.maxrave.simpmusic.ui.icon.UnfoldLess
import com.maxrave.simpmusic.ui.icon.UnfoldMore
import com.maxrave.simpmusic.ui.screen.home.analytics.formatChartDay
import com.maxrave.simpmusic.ui.screen.home.analytics.formatChartDayShort
import com.maxrave.simpmusic.ui.screen.home.analytics.formatPlayedAt
import com.maxrave.simpmusic.ui.screen.home.analytics.formatListeningTime
import com.maxrave.simpmusic.ui.screen.home.wrapped.formatCount
import com.maxrave.simpmusic.ui.theme.LocalReduceMotion
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.AdminEvent
import com.maxrave.simpmusic.viewModel.AdminListenerDetailUiState
import com.maxrave.simpmusic.viewModel.AdminListenerDetailViewModel
import com.maxrave.simpmusic.viewModel.AdminSectionState
import com.streamify.supabase.UserProfile
import com.streamify.navigation.MotionResolver
import com.streamify.supabase.v5.AdminListenerDeviceDto
import com.streamify.supabase.v5.AdminListenerActivityDayDto
import com.streamify.supabase.v5.AdminListenerHistoryRowDto
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.viewmodel.koinViewModel
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.admin_anonymous_listener
import simpmusic.composeapp.generated.resources.admin_email_label
import simpmusic.composeapp.generated.resources.admin_favorite_genre
import simpmusic.composeapp.generated.resources.admin_fleet_platform_flavor
import simpmusic.composeapp.generated.resources.admin_fleet_version_title
import simpmusic.composeapp.generated.resources.admin_last_active
import simpmusic.composeapp.generated.resources.admin_listener_account_age
import simpmusic.composeapp.generated.resources.admin_window_days
import simpmusic.composeapp.generated.resources.admin_trend_plays
import simpmusic.composeapp.generated.resources.admin_state_expanded
import simpmusic.composeapp.generated.resources.admin_state_collapsed
import simpmusic.composeapp.generated.resources.admin_show_daily_values
import simpmusic.composeapp.generated.resources.admin_load_more
import simpmusic.composeapp.generated.resources.admin_listener_skipped
import simpmusic.composeapp.generated.resources.admin_listener_history_load_more_failed
import simpmusic.composeapp.generated.resources.admin_listener_history_heading
import simpmusic.composeapp.generated.resources.admin_listener_history_empty
import simpmusic.composeapp.generated.resources.admin_listener_busiest_day
import simpmusic.composeapp.generated.resources.admin_listener_activity_summary
import simpmusic.composeapp.generated.resources.admin_listener_activity_listened_label
import simpmusic.composeapp.generated.resources.admin_listener_activity_heading
import simpmusic.composeapp.generated.resources.admin_listener_activity_empty
import simpmusic.composeapp.generated.resources.admin_hide_daily_values
import simpmusic.composeapp.generated.resources.admin_listener_account_section
import simpmusic.composeapp.generated.resources.admin_listener_bio_label
import simpmusic.composeapp.generated.resources.admin_listener_device_first_seen_label
import simpmusic.composeapp.generated.resources.admin_listener_device_git_sha_label
import simpmusic.composeapp.generated.resources.admin_listener_device_model_label
import simpmusic.composeapp.generated.resources.admin_listener_device_os_label
import simpmusic.composeapp.generated.resources.admin_listener_device_revoked
import simpmusic.composeapp.generated.resources.admin_listener_devices_empty
import simpmusic.composeapp.generated.resources.admin_listener_devices_heading
import simpmusic.composeapp.generated.resources.admin_listener_devices_loading
import simpmusic.composeapp.generated.resources.admin_listener_devices_showing
import simpmusic.composeapp.generated.resources.admin_listener_metric_devices
import simpmusic.composeapp.generated.resources.admin_listener_not_found_body
import simpmusic.composeapp.generated.resources.admin_listener_not_found_title
import simpmusic.composeapp.generated.resources.admin_listener_overview_section
import simpmusic.composeapp.generated.resources.admin_listener_private_account
import simpmusic.composeapp.generated.resources.admin_listener_profile_title
import simpmusic.composeapp.generated.resources.admin_listener_public_account
import simpmusic.composeapp.generated.resources.admin_listener_show_all_devices
import simpmusic.composeapp.generated.resources.admin_listener_show_fewer_devices
import simpmusic.composeapp.generated.resources.admin_listener_user_id_label
import simpmusic.composeapp.generated.resources.admin_listener_visibility_label
import simpmusic.composeapp.generated.resources.admin_listening_time_label
import simpmusic.composeapp.generated.resources.admin_member_since
import simpmusic.composeapp.generated.resources.admin_promoted
import simpmusic.composeapp.generated.resources.admin_promote_to_admin
import simpmusic.composeapp.generated.resources.admin_remove_admin_access
import simpmusic.composeapp.generated.resources.admin_removed
import simpmusic.composeapp.generated.resources.admin_retry
import simpmusic.composeapp.generated.resources.admin_role_failed
import simpmusic.composeapp.generated.resources.admin_this_is_your_account
import simpmusic.composeapp.generated.resources.admin_top_track_label
import simpmusic.composeapp.generated.resources.admin_total_plays_label
import simpmusic.composeapp.generated.resources.admin_undo
import simpmusic.composeapp.generated.resources.back
import simpmusic.composeapp.generated.resources.copied_to_clipboard
import kotlin.time.Clock

/**
 * Full-screen per-listener profile for the Admin Command Center.
 *
 * Replaces the old detail bottom sheet: header + at-a-glance metrics +
 * complete device list + account facts + promote/remove. Activity,
 * history, top tracks and library sections arrive in later phases on
 * their own gated RPCs; every section here already follows the same
 * per-section loading/error/stale contract as the dashboard.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminListenerProfileScreen(
    paddingValues: PaddingValues,
    navController: NavController,
    userId: String,
    viewModel: AdminListenerDetailViewModel = koinViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(userId) {
        viewModel.updateUserId(userId)
    }

    val snackbarHostState = remember { SnackbarHostState() }
    var announcement by remember { mutableStateOf<AdminEvent?>(null) }
    val announcementText = when (val event = announcement) {
        is AdminEvent.RolePromoted -> stringResource(Res.string.admin_promoted, event.name)
        is AdminEvent.RoleRemoved -> stringResource(Res.string.admin_removed)
        is AdminEvent.RoleChangeFailed -> stringResource(Res.string.admin_role_failed, event.name)
        else -> ""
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

    if (state.profileNotFound) {
        AdminListenerNotFoundContent(
            paddingValues = paddingValues,
            onBack = { navController.popBackStack() },
        )
        return
    }

    val profile = (state.profile as? AdminSectionState.Content)?.data
    Scaffold(
        modifier = Modifier.fillMaxSize().padding(paddingValues),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = profile?.displayName?.ifBlank { null }
                                ?: stringResource(Res.string.admin_listener_profile_title),
                            style = typo().titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = profile?.email?.ifBlank { null }
                                ?: stringResource(Res.string.admin_anonymous_listener),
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
                    when (val section = state.profile) {
                        is AdminSectionState.Loading -> {
                            item { AdminSkeletonCards() }
                        }
                        is AdminSectionState.Error -> {
                            item {
                                AdminSectionErrorCard(
                                    title = stringResource(Res.string.admin_listener_profile_title),
                                    kind = section.kind,
                                    retryLabel = stringResource(Res.string.admin_retry),
                                    onRetry = viewModel::retryProfile,
                                )
                            }
                        }
                        is AdminSectionState.Content -> {
                            val user = section.data
                            item { AdminListenerHeaderCard(user = user) }
                            item {
                                AdminSectionHeading(stringResource(Res.string.admin_listener_overview_section))
                                Spacer(modifier = Modifier.height(12.dp))
                                AdminListenerMetricGrid(user = user, devices = state.devices)
                            }
                            item {
                                AdminSectionHeading(stringResource(Res.string.admin_listener_activity_heading))
                                Spacer(modifier = Modifier.height(12.dp))
                                AdminListenerActivitySection(
                                    activity = state.activity,
                                    windowDays = state.activityWindowDays,
                                    onWindowChange = viewModel::setActivityWindowDays,
                                    onRetry = viewModel::retryActivity,
                                )
                            }
                            item {
                                AdminSectionHeading(stringResource(Res.string.admin_listener_history_heading))
                                Spacer(modifier = Modifier.height(12.dp))
                                AdminListenerHistorySection(
                                    history = state.history,
                                    loadingMore = state.historyLoadingMore,
                                    loadMoreFailed = state.historyLoadMoreFailed,
                                    onRetry = viewModel::retryHistory,
                                    onLoadMore = viewModel::loadMoreHistory,
                                )
                            }
                            item {
                                AdminSectionHeading(stringResource(Res.string.admin_listener_devices_heading))
                                Spacer(modifier = Modifier.height(12.dp))
                                AdminListenerDevicesSection(
                                    devices = state.devices,
                                    showAll = state.showAllDevices,
                                    onShowAllChange = viewModel::setShowAllDevices,
                                    onRetry = viewModel::retryDevices,
                                )
                            }
                            item {
                                AdminSectionHeading(stringResource(Res.string.admin_listener_account_section))
                                Spacer(modifier = Modifier.height(12.dp))
                                AdminListenerAccountCard(user = user)
                            }
                            item {
                                AdminListenerRoleActions(
                                    user = user,
                                    isSelf = state.isSelf,
                                    inFlight = state.roleActionInFlight,
                                    onRequestRoleChange = viewModel::requestRoleChange,
                                )
                            }
                        }
                    }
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
private fun AdminListenerNotFoundContent(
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
                text = stringResource(Res.string.admin_listener_not_found_title),
                style = typo().titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(Res.string.admin_listener_not_found_body),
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
private fun AdminListenerHeaderCard(user: UserProfile) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AdminCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AdminAvatar(user = user, size = 64.dp)
                Column(modifier = Modifier.weight(1f)) {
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
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(
                    if (user.isPrivate) {
                        Res.string.admin_listener_private_account
                    } else {
                        Res.string.admin_listener_public_account
                    },
                ),
                style = typo().labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AdminListenerMetricGrid(
    user: UserProfile,
    devices: AdminSectionState<List<AdminListenerDeviceDto>>,
) {
    val deviceCount = (devices as? AdminSectionState.Content)?.data?.size
    val lastActive = user.lastActiveAt.takeIf { it.isNotBlank() }?.let { relativeAgoLabel(it) }
    AdminMetricGrid(
        cards = listOf(
            AdminMetric(
                label = stringResource(Res.string.admin_total_plays_label),
                value = formatCount(user.totalPlays.toLong()),
                caption = user.favoriteGenre,
                icon = SimpIcons.History,
            ),
            AdminMetric(
                label = stringResource(Res.string.admin_listening_time_label),
                value = formatListeningTime(user.listeningSeconds),
                caption = user.topTrack?.takeIf { it.isNotBlank() } ?: user.favoriteGenre,
                icon = SimpIcons.Headphones,
            ),
            AdminMetric(
                label = stringResource(Res.string.admin_listener_account_age),
                value = accountAgeDays(user.createdAt)?.let { formatCount(it) } ?: "—",
                caption = formatJoinedDate(user.createdAt),
                icon = SimpIcons.CalendarToday,
            ),
            AdminMetric(
                label = stringResource(Res.string.admin_listener_metric_devices),
                value = deviceCount?.let { formatCount(it.toLong()) } ?: "—",
                caption = lastActive ?: "—",
                icon = SimpIcons.Smartphone,
            ),
        ),
    )
}

@Composable
private fun AdminListenerDevicesSection(
    devices: AdminSectionState<List<AdminListenerDeviceDto>>,
    showAll: Boolean,
    onShowAllChange: (Boolean) -> Unit,
    onRetry: () -> Unit,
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
            AdminSectionErrorCard(
                title = stringResource(Res.string.admin_listener_devices_heading),
                kind = devices.kind,
                retryLabel = stringResource(Res.string.admin_retry),
                onRetry = onRetry,
            )
        }
        is AdminSectionState.Content -> {
            val list = devices.data
            if (list.isEmpty()) {
                Text(
                    text = stringResource(Res.string.admin_listener_devices_empty),
                    style = typo().bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return
            }
            val previewCount = AdminListenerDetailUiState.DEVICES_PREVIEW_COUNT
            val shown = if (showAll) list else list.take(previewCount)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (list.size > previewCount) {
                    Text(
                        text = stringResource(Res.string.admin_listener_devices_showing, shown.size, list.size),
                        style = typo().bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                shown.forEach { device ->
                    AdminListenerDeviceCard(device = device)
                }
                if (list.size > previewCount) {
                    FilledTonalButton(
                        onClick = { onShowAllChange(!showAll) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (showAll) {
                                    Res.string.admin_listener_show_fewer_devices
                                } else {
                                    Res.string.admin_listener_show_all_devices
                                },
                                list.size,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AdminListenerDeviceCard(device: AdminListenerDeviceDto) {
    val copied = stringResource(Res.string.copied_to_clipboard)
    Surface(
        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = device.deviceName?.takeIf { it.isNotBlank() }
                        ?: stringResource(
                            Res.string.admin_fleet_version_title,
                            device.appVersion,
                            device.versionCode,
                        ),
                    style = typo().titleSmall,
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
            Text(
                text = stringResource(
                    Res.string.admin_fleet_version_title,
                    device.appVersion,
                    device.versionCode,
                ) + " · " + stringResource(
                    Res.string.admin_fleet_platform_flavor,
                    device.platform,
                    device.buildFlavor,
                ),
                style = typo().bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            device.deviceModel?.takeIf { it.isNotBlank() }?.let { model ->
                AdminDetailRow(
                    label = stringResource(Res.string.admin_listener_device_model_label),
                    value = model,
                )
            }
            device.osVersion?.takeIf { it.isNotBlank() }?.let { os ->
                AdminDetailRow(
                    label = stringResource(Res.string.admin_listener_device_os_label),
                    value = os,
                )
            }
            device.firstSeenAt?.takeIf { it.isNotBlank() }?.let { firstSeen ->
                AdminDetailRow(
                    label = stringResource(Res.string.admin_listener_device_first_seen_label),
                    value = formatJoinedDate(firstSeen),
                )
            }
            device.lastActiveAt?.takeIf { it.isNotBlank() }?.let { lastActive ->
                AdminDetailRow(
                    label = stringResource(Res.string.admin_last_active),
                    value = relativeAgoLabel(lastActive),
                )
            }
            device.gitSha.takeIf { it.isNotBlank() }?.let { gitSha ->
                AdminDetailRow(
                    label = stringResource(Res.string.admin_listener_device_git_sha_label),
                    value = gitSha,
                    copyable = true,
                    copiedMessage = copied,
                )
            }
            if (device.isRevoked) {
                device.revokeReason?.takeIf { it.isNotBlank() }?.let { reason ->
                    AdminDetailRow(
                        label = stringResource(Res.string.admin_listener_device_revoked),
                        value = reason,
                    )
                }
            }
        }
    }
}

@Composable
private fun AdminListenerAccountCard(user: UserProfile) {
    val copied = stringResource(Res.string.copied_to_clipboard)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AdminCardShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            AdminDetailRow(
                label = stringResource(Res.string.admin_email_label),
                value = user.email.ifBlank { stringResource(Res.string.admin_anonymous_listener) },
                copyable = user.email.isNotBlank(),
                copiedMessage = copied,
            )
            AdminDetailRow(
                label = stringResource(Res.string.admin_listener_user_id_label),
                value = user.id,
                copyable = user.id.isNotBlank(),
                copiedMessage = copied,
            )
            user.bio.takeIf { it.isNotBlank() }?.let { bio ->
                AdminDetailRow(
                    label = stringResource(Res.string.admin_listener_bio_label),
                    value = bio,
                )
            }
            AdminDetailRow(
                label = stringResource(Res.string.admin_member_since),
                value = formatJoinedDate(user.createdAt),
            )
            user.lastActiveAt.takeIf { it.isNotBlank() }?.let { lastActive ->
                AdminDetailRow(
                    label = stringResource(Res.string.admin_last_active),
                    value = relativeAgoLabel(lastActive),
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
            user.topTrack?.takeIf { it.isNotBlank() }?.let { topTrack ->
                AdminDetailRow(
                    label = stringResource(Res.string.admin_top_track_label),
                    value = topTrack,
                )
            }
            AdminDetailRow(
                label = stringResource(Res.string.admin_listener_visibility_label),
                value = stringResource(
                    if (user.isPrivate) {
                        Res.string.admin_listener_private_account
                    } else {
                        Res.string.admin_listener_public_account
                    },
                ),
            )
        }
    }
}

@Composable
private fun AdminListenerRoleActions(
    user: UserProfile,
    isSelf: Boolean,
    inFlight: Boolean,
    onRequestRoleChange: (Boolean) -> Unit,
) {
    Column {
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
                onClick = { onRequestRoleChange(false) },
                enabled = !inFlight && !isSelf,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                if (inFlight) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onError,
                    )
                } else {
                    Icon(
                        imageVector = SimpIcons.Person,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(Res.string.admin_remove_admin_access))
                }
            }
        } else {
            Button(
                onClick = { onRequestRoleChange(true) },
                enabled = !inFlight,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                if (inFlight) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Icon(
                        imageVector = SimpIcons.PersonAdd,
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

@Composable
private fun AdminListenerActivitySection(
    activity: AdminSectionState<com.streamify.supabase.v5.AdminListenerActivityResponseDto>,
    windowDays: Int,
    onWindowChange: (Int) -> Unit,
    onRetry: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ButtonGroup(
            overflowIndicator = { state -> ButtonGroupDefaults.OverflowIndicator(state) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            AdminListenerDetailUiState.ACTIVITY_WINDOW_OPTIONS.forEach { days ->
                ToggleButton(
                    checked = days == windowDays,
                    onCheckedChange = { checked -> if (checked) onWindowChange(days) },
                    modifier = Modifier.animateWidth(),
                ) {
                    Text(
                        text = stringResource(Res.string.admin_window_days, days),
                        style = typo().labelMedium,
                    )
                }
            }
        }

        when (activity) {
            is AdminSectionState.Loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(152.dp)
                        .clip(AdminCardShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                )
            }
            is AdminSectionState.Error -> {
                AdminSectionErrorCard(
                    title = stringResource(Res.string.admin_listener_activity_heading),
                    kind = activity.kind,
                    retryLabel = stringResource(Res.string.admin_retry),
                    onRetry = onRetry,
                )
            }
            is AdminSectionState.Content -> {
                AdminListenerActivityChart(
                    days = activity.data.activity,
                    busiestDay = activity.data.busiestDay,
                )
            }
        }
    }
}

@Composable
private fun AdminListenerActivityChart(
    days: List<AdminListenerActivityDayDto>,
    busiestDay: com.streamify.supabase.v5.AdminListenerBusiestDayDto?,
) {
    if (days.isEmpty() || days.all { it.plays == 0L && it.listeningSeconds == 0L }) {
        Text(
            text = stringResource(Res.string.admin_listener_activity_empty),
            style = typo().bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }

    val maxPlays = days.maxOf { it.plays }.coerceAtLeast(1L)
    val maxListened = days.maxOf { it.listeningSeconds }.coerceAtLeast(1L)
    val reduceMotion = LocalReduceMotion.current
    val progress = remember { Animatable(if (reduceMotion) 1f else 0f) }
    LaunchedEffect(reduceMotion) {
        if (!reduceMotion) {
            progress.animateTo(1f, tween(300, easing = MotionResolver.DecelerateEasing))
        }
    }
    var expanded by remember { mutableStateOf(false) }
    val expandedText = stringResource(Res.string.admin_state_expanded)
    val collapsedText = stringResource(Res.string.admin_state_collapsed)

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
                AdminListenerActivityLegend(
                    dotColor = MaterialTheme.colorScheme.primary,
                    label = stringResource(Res.string.admin_trend_plays),
                    maxValue = formatCount(maxPlays),
                )
                AdminListenerActivityLegend(
                    dotColor = MaterialTheme.colorScheme.tertiary,
                    label = stringResource(Res.string.admin_listener_activity_listened_label),
                    maxValue = formatListeningTime(maxListened),
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            val summary = stringResource(
                Res.string.admin_listener_activity_summary,
                formatCount(maxPlays),
                formatListeningTime(maxListened),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(152.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = summary
                    },
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    days.forEach { day ->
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
                                    .height((144 * trendBarFraction(day.plays, maxPlays) * progress.value).dp)
                                    .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                                    .background(MaterialTheme.colorScheme.primary),
                            )
                            Box(
                                modifier = Modifier
                                    .width(9.dp)
                                    .height((144 * trendBarFraction(day.listeningSeconds, maxListened) * progress.value).dp)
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
                    text = activityDateShort(days.first().date),
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = activityDateShort(days[days.size / 2].date),
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = activityDateShort(days.last().date),
                    style = typo().bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            busiestDay?.let { busiest ->
                Text(
                    text = stringResource(
                        Res.string.admin_listener_busiest_day,
                        activityDateFull(busiest.date),
                        formatCount(busiest.plays),
                    ),
                    style = typo().bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .toggleable(
                        value = expanded,
                        role = Role.Button,
                        onValueChange = { expanded = it },
                    )
                    .semantics {
                        stateDescription = if (expanded) expandedText else collapsedText
                    },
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
                days.forEachIndexed { index, day ->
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
                            text = activityDateFull(day.date),
                            style = typo().bodyMedium.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = formatCount(day.plays),
                            style = typo().bodyMedium.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = formatListeningTime(day.listeningSeconds),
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
private fun AdminListenerActivityLegend(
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

@Composable
private fun activityDateShort(raw: String): String {
    val parsed = runCatching { LocalDate.parse(raw) }.getOrNull() ?: return raw
    return formatChartDayShort(parsed)
}

@Composable
private fun activityDateFull(raw: String): String {
    val parsed = runCatching { LocalDate.parse(raw) }.getOrNull() ?: return raw
    return formatChartDay(parsed)
}

@Composable
private fun AdminListenerHistorySection(
    history: AdminSectionState<com.maxrave.simpmusic.viewModel.AdminListenerHistoryContent>,
    loadingMore: Boolean,
    loadMoreFailed: Boolean,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
) {
    when (history) {
        is AdminSectionState.Loading -> {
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
        is AdminSectionState.Error -> {
            AdminSectionErrorCard(
                title = stringResource(Res.string.admin_listener_history_heading),
                kind = history.kind,
                retryLabel = stringResource(Res.string.admin_retry),
                onRetry = onRetry,
            )
        }
        is AdminSectionState.Content -> {
            val content = history.data
            if (content.items.isEmpty()) {
                Text(
                    text = stringResource(Res.string.admin_listener_history_empty),
                    style = typo().bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = AdminCardShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column {
                        content.items.forEachIndexed { index, row ->
                            AdminListenerHistoryRow(row = row)
                            if (index < content.items.lastIndex) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
                if (content.items.size < content.totalCount) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (loadMoreFailed) {
                            Text(
                                text = stringResource(Res.string.admin_listener_history_load_more_failed),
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

@Composable
private fun AdminListenerHistoryRow(row: AdminListenerHistoryRowDto) {
    val context = LocalPlatformContext.current
    val density = LocalDensity.current
    val coverPx = with(density) { 48.dp.roundToPx() }
    val request = remember(row.trackId, row.artworkUrl, coverPx, context) {
        ImageRequest.Builder(context)
            .data(row.artworkUrl)
            .size(coverPx, coverPx)
            .diskCachePolicy(CachePolicy.ENABLED)
            .diskCacheKey(row.artworkUrl)
            .crossfade(true)
            .build()
    }
    val relative = row.playedAt?.takeIf { it.isNotBlank() }?.let { relativeAgoLabel(it) }
    val playedLocal = row.playedAt?.let { raw ->
        runCatching { Instant.parse(raw).toLocalDateTime(TimeZone.currentSystemDefault()) }.getOrNull()
    }
    val playedText = playedLocal?.let { formatPlayedAt(it) }
    val timestamp = listOfNotNull(relative, playedText).joinToString(" · ")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!row.artworkUrl.isNullOrBlank()) {
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(8.dp)),
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.title,
                style = typo().titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Text(
                text = row.artistName,
                style = typo().bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            if (timestamp.isNotBlank()) {
                Text(
                    text = timestamp,
                    style = typo().labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            row.sourceContext?.takeIf { it.isNotBlank() && it != "unknown" }?.let { source ->
                Text(
                    text = source,
                    style = typo().labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = formatListeningTime(row.listenedDurationSec),
                style = typo().titleSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface,
            )
            row.durationSec?.takeIf { it > 0 }?.let { duration ->
                Text(
                    text = formatListeningTime(duration.toLong()),
                    style = typo().bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!row.playCounted) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    Icon(
                        imageVector = SimpIcons.Error,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(Res.string.admin_listener_skipped),
                        style = typo().labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

private fun accountAgeDays(createdAt: String): Long? {
    if (createdAt.isBlank()) return null
    val joined = runCatching { LocalDate.parse(createdAt.take(10)) }.getOrNull() ?: return null
    val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    return (today.toEpochDays() - joined.toEpochDays()).toLong().coerceAtLeast(0L)
}
