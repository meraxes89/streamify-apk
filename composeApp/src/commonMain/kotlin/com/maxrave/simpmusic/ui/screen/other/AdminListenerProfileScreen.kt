package com.maxrave.simpmusic.ui.screen.other

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import com.maxrave.simpmusic.ui.screen.home.analytics.formatListeningTime
import com.maxrave.simpmusic.ui.screen.home.wrapped.formatCount
import com.maxrave.simpmusic.ui.theme.typo
import com.maxrave.simpmusic.viewModel.AdminEvent
import com.maxrave.simpmusic.viewModel.AdminListenerDetailUiState
import com.maxrave.simpmusic.viewModel.AdminListenerDetailViewModel
import com.maxrave.simpmusic.viewModel.AdminSectionState
import com.streamify.supabase.UserProfile
import com.streamify.supabase.v5.AdminListenerDeviceDto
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

private fun accountAgeDays(createdAt: String): Long? {
    if (createdAt.isBlank()) return null
    val joined = runCatching { LocalDate.parse(createdAt.take(10)) }.getOrNull() ?: return null
    val today = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    return (today.toEpochDays() - joined.toEpochDays()).toLong().coerceAtLeast(0L)
}
