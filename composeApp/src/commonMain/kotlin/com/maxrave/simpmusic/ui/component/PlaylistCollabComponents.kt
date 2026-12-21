package com.maxrave.simpmusic.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.maxrave.simpmusic.viewModel.PlaylistCollaborationViewModel
import com.maxrave.simpmusic.ui.icon.Lock
import com.maxrave.simpmusic.ui.icon.MoreVert
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.viewModel.AddedByUi
import com.streamify.supabase.v5.PlaneGActivityEntryDto
import com.streamify.supabase.v5.PlaneGCollaboratorCandidateDto
import com.streamify.supabase.v5.PlaneGDeletedPlaylistDto
import com.streamify.supabase.v5.PlaneGInvitePreviewCardDto
import com.streamify.supabase.v5.PlaneGMemberDto
import com.streamify.supabase.v5.PlaneGPendingInviteDto
import com.streamify.sync.playlist.PlaylistSyncAccessState
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.cancel
import simpmusic.composeapp.generated.resources.collab_activity_empty
import simpmusic.composeapp.generated.resources.collab_activity_entry_title
import simpmusic.composeapp.generated.resources.collab_activity_load_more
import simpmusic.composeapp.generated.resources.collab_activity_title
import simpmusic.composeapp.generated.resources.collab_added_by
import simpmusic.composeapp.generated.resources.collab_confirm_leave_body
import simpmusic.composeapp.generated.resources.collab_confirm_leave_title
import simpmusic.composeapp.generated.resources.collab_confirm_remove_body
import simpmusic.composeapp.generated.resources.collab_confirm_remove_title
import simpmusic.composeapp.generated.resources.collab_confirm_remove_tracks_body
import simpmusic.composeapp.generated.resources.collab_discard
import simpmusic.composeapp.generated.resources.collab_editor_soft_warning
import simpmusic.composeapp.generated.resources.collab_invite_accept
import simpmusic.composeapp.generated.resources.collab_invite_copy_link
import simpmusic.composeapp.generated.resources.collab_invite_decline
import simpmusic.composeapp.generated.resources.collab_invite_link_title
import simpmusic.composeapp.generated.resources.collab_invite_meta_summary
import simpmusic.composeapp.generated.resources.collab_invite_people_title
import simpmusic.composeapp.generated.resources.collab_invite_send
import simpmusic.composeapp.generated.resources.collab_invite_sent
import simpmusic.composeapp.generated.resources.collab_invite_trust_warning
import simpmusic.composeapp.generated.resources.collab_join_accept
import simpmusic.composeapp.generated.resources.collab_join_preview_title
import simpmusic.composeapp.generated.resources.collab_keep_a_copy
import simpmusic.composeapp.generated.resources.collab_leave_playlist
import simpmusic.composeapp.generated.resources.collab_make_editor
import simpmusic.composeapp.generated.resources.collab_make_viewer
import simpmusic.composeapp.generated.resources.collab_manage_title
import simpmusic.composeapp.generated.resources.collab_member_actions
import simpmusic.composeapp.generated.resources.collab_member_count_plural
import simpmusic.composeapp.generated.resources.collab_op_member_joined
import simpmusic.composeapp.generated.resources.collab_op_member_left
import simpmusic.composeapp.generated.resources.collab_op_member_removed
import simpmusic.composeapp.generated.resources.collab_op_member_role_changed
import simpmusic.composeapp.generated.resources.collab_op_meta_updated
import simpmusic.composeapp.generated.resources.collab_op_order_rebalanced
import simpmusic.composeapp.generated.resources.collab_op_playlist_deleted
import simpmusic.composeapp.generated.resources.collab_op_playlist_restored
import simpmusic.composeapp.generated.resources.collab_op_track_added
import simpmusic.composeapp.generated.resources.collab_op_track_moved
import simpmusic.composeapp.generated.resources.collab_op_track_removed
import simpmusic.composeapp.generated.resources.collab_pending_invites_count
import simpmusic.composeapp.generated.resources.collab_pending_invites_empty
import simpmusic.composeapp.generated.resources.collab_pending_invites_title
import simpmusic.composeapp.generated.resources.collab_remove_member
import simpmusic.composeapp.generated.resources.collab_remove_member_tracks
import simpmusic.composeapp.generated.resources.collab_report_details_hint
import simpmusic.composeapp.generated.resources.collab_report_playlist
import simpmusic.composeapp.generated.resources.collab_report_reason_abuse
import simpmusic.composeapp.generated.resources.collab_report_reason_copyright
import simpmusic.composeapp.generated.resources.collab_report_reason_inappropriate
import simpmusic.composeapp.generated.resources.collab_report_reason_other
import simpmusic.composeapp.generated.resources.collab_report_reason_spam
import simpmusic.composeapp.generated.resources.collab_report_submit
import simpmusic.composeapp.generated.resources.collab_revoked_banner
import simpmusic.composeapp.generated.resources.collab_role_editor
import simpmusic.composeapp.generated.resources.collab_role_owner
import simpmusic.composeapp.generated.resources.collab_role_viewer
import simpmusic.composeapp.generated.resources.collab_search_people_hint
import simpmusic.composeapp.generated.resources.collab_sync_synced
import simpmusic.composeapp.generated.resources.collab_sync_syncing
import simpmusic.composeapp.generated.resources.collab_toggle_subtitle
import simpmusic.composeapp.generated.resources.collab_toggle_title
import simpmusic.composeapp.generated.resources.collab_track_count_plural
import simpmusic.composeapp.generated.resources.collab_trash_empty
import simpmusic.composeapp.generated.resources.collab_trash_meta_summary
import simpmusic.composeapp.generated.resources.collab_trash_restore
import simpmusic.composeapp.generated.resources.collab_trash_title
import simpmusic.composeapp.generated.resources.collab_trashed_banner
import simpmusic.composeapp.generated.resources.collab_view_only_locked

@Composable
private fun localizedRoleLabel(role: String): String =
    when (role) {
        "owner" -> stringResource(Res.string.collab_role_owner)
        "editor" -> stringResource(Res.string.collab_role_editor)
        else -> stringResource(Res.string.collab_role_viewer)
    }

@Composable
private fun localizedOpLabel(opKind: String): String =
    when (opKind) {
        "track_added" -> stringResource(Res.string.collab_op_track_added)
        "track_removed" -> stringResource(Res.string.collab_op_track_removed)
        "track_moved" -> stringResource(Res.string.collab_op_track_moved)
        "order_rebalanced" -> stringResource(Res.string.collab_op_order_rebalanced)
        "meta_updated" -> stringResource(Res.string.collab_op_meta_updated)
        "member_joined" -> stringResource(Res.string.collab_op_member_joined)
        "member_left" -> stringResource(Res.string.collab_op_member_left)
        "member_removed" -> stringResource(Res.string.collab_op_member_removed)
        "member_role_changed" -> stringResource(Res.string.collab_op_member_role_changed)
        "playlist_deleted" -> stringResource(Res.string.collab_op_playlist_deleted)
        "playlist_restored" -> stringResource(Res.string.collab_op_playlist_restored)
        else -> opKind.replace('_', ' ')
    }

@Composable
fun CollaborativePlaylistSwitchRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = stringResource(Res.string.collab_toggle_title), style = MaterialTheme.typography.bodyLarge)
            Text(
                text = stringResource(Res.string.collab_toggle_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

internal fun buildCollabHeaderA11yLabel(
    roleLabel: String,
    memberCount: Int,
    manageActionLabel: String,
): String =
    if (memberCount > 0) {
        "$roleLabel, $memberCount. $manageActionLabel"
    } else {
        "$roleLabel. $manageActionLabel"
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaylistCollabHeaderBar(
    members: List<PlaneGMemberDto>,
    role: String,
    isSyncing: Boolean,
    accessState: PlaylistSyncAccessState,
    deadLetterCount: Int,
    onManageClick: () -> Unit,
    onKeepCopyClick: () -> Unit,
    onDiscardClick: () -> Unit,
    modifier: Modifier = Modifier,
    onActivityClick: (() -> Unit)? = null,
    onReportClick: (() -> Unit)? = null,
) {
    val manageLabel = stringResource(Res.string.collab_manage_title)
    val roleLabel = localizedRoleLabel(role)
    val headerA11yLabel = buildCollabHeaderA11yLabel(roleLabel, members.size, manageLabel)
    var overflowExpanded by remember { mutableStateOf(false) }
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        FlowRow(
            verticalArrangement = Arrangement.Center,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onManageClick)
                        .semantics(mergeDescendants = true) {
                            this.role = Role.Button
                            this.contentDescription = headerA11yLabel
                        }.padding(horizontal = 4.dp, vertical = 6.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                    members.take(5).forEachIndexed { index, member ->
                        Box(
                            modifier =
                                Modifier
                                    .zIndex((5 - index).toFloat())
                                    .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape)
                                    .clip(CircleShape),
                        ) {
                            UserAvatar(
                                avatarUrl = member.avatarUrl,
                                displayName = member.displayName,
                                size = 24.dp,
                                decorative = true,
                            )
                        }
                    }
                    if (members.size > 5) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier =
                                Modifier
                                    .zIndex(0f)
                                    .size(24.dp)
                                    .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.secondaryContainer),
                        ) {
                            Text(
                                text = "+${members.size - 5}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
                Text(
                    text = roleLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (role == "viewer") {
                ViewOnlyLockBadge(modifier = Modifier.align(Alignment.CenterVertically))
            }
            Text(
                text =
                    if (isSyncing) {
                        stringResource(Res.string.collab_sync_syncing)
                    } else {
                        stringResource(Res.string.collab_sync_synced)
                    },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .align(Alignment.CenterVertically)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (onActivityClick != null) {
                TextButton(
                    onClick = onActivityClick,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(Res.string.collab_activity_title), style = MaterialTheme.typography.labelSmall)
                }
            }
            if (onReportClick != null && role != "owner") {
                Box(modifier = Modifier.align(Alignment.CenterVertically)) {
                    IconButton(onClick = { overflowExpanded = true }) {
                        Icon(
                            imageVector = SimpIcons.MoreVert,
                            contentDescription = stringResource(Res.string.collab_member_actions),
                        )
                    }
                    DropdownMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.collab_report_playlist)) },
                            onClick = {
                                overflowExpanded = false
                                onReportClick()
                            },
                        )
                    }
                }
            }
        }

        if (accessState == PlaylistSyncAccessState.REVOKED || accessState == PlaylistSyncAccessState.TRASHED) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text =
                            if (accessState == PlaylistSyncAccessState.TRASHED) {
                                stringResource(Res.string.collab_trashed_banner, deadLetterCount)
                            } else {
                                stringResource(Res.string.collab_revoked_banner, deadLetterCount)
                            },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onKeepCopyClick) {
                            Text(stringResource(Res.string.collab_keep_a_copy))
                        }
                        OutlinedButton(onClick = onDiscardClick) {
                            Text(stringResource(Res.string.collab_discard))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AddedByTrackByline(
    addedBy: AddedByUi,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier =
            modifier
                .padding(top = 2.dp)
                .let { if (onClick != null) it.heightIn(min = 48.dp).clickable(onClick = onClick) else it },
    ) {
        if (!addedBy.isBlendAttribution) {
            UserAvatar(avatarUrl = addedBy.avatarUrl, displayName = addedBy.displayName, size = 16.dp)
            Text(
                text = stringResource(Res.string.collab_added_by, addedBy.displayName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            val contributors = addedBy.contributors
            Row(
                horizontalArrangement = Arrangement.spacedBy((-6).dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (contributors.size <= 3) {
                    contributors.forEachIndexed { index, contributor ->
                        Box(
                            modifier =
                                Modifier
                                    .zIndex((3 - index).toFloat())
                                    .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape)
                                    .clip(CircleShape),
                        ) {
                            UserAvatar(
                                avatarUrl = contributor.avatarUrl,
                                displayName = contributor.displayName,
                                size = 16.dp,
                            )
                        }
                    }
                } else {
                    contributors.take(2).forEachIndexed { index, contributor ->
                        Box(
                            modifier =
                                Modifier
                                    .zIndex((3 - index).toFloat())
                                    .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape)
                                    .clip(CircleShape),
                        ) {
                            UserAvatar(
                                avatarUrl = contributor.avatarUrl,
                                displayName = contributor.displayName,
                                size = 16.dp,
                            )
                        }
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier =
                            Modifier
                                .zIndex(1f)
                                .size(20.dp)
                                .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.secondaryContainer),
                    ) {
                        Text(
                            text = "+${contributors.size - 2}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }
            Text(
                text = PlaylistCollaborationViewModel.formatBlendBylineLabel(contributors),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun ViewOnlyLockBadge(modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier,
    ) {
        Icon(
            imageVector = SimpIcons.Lock,
            contentDescription = stringResource(Res.string.collab_view_only_locked),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = stringResource(Res.string.collab_view_only_locked),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManageCollaboratorsModalSheet(
    members: List<PlaneGMemberDto>,
    isOwner: Boolean,
    show50EditorWarning: Boolean,
    onCreateInvite: () -> Unit,
    onRemoveMember: (userId: String, removeTracks: Boolean) -> Unit,
    onLeavePlaylist: () -> Unit,
    onDismiss: () -> Unit,
    onSetMemberRole: ((userId: String, role: String) -> Unit)? = null,
) {
    var pendingRemoval by remember { mutableStateOf<Triple<PlaneGMemberDto, Boolean, Boolean>?>(null) }
    var confirmLeave by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = stringResource(Res.string.collab_manage_title), style = MaterialTheme.typography.titleLarge)
            if (show50EditorWarning) {
                Text(
                    text = stringResource(Res.string.collab_editor_soft_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (isOwner) {
                Button(onClick = onCreateInvite, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(Res.string.collab_invite_link_title))
                }
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(members, key = { it.userId }) { member ->
                    var menuExpanded by remember { mutableStateOf(false) }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        UserAvatar(avatarUrl = member.avatarUrl, displayName = member.displayName, size = 32.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = member.displayName ?: member.userId,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = localizedRoleLabel(member.role),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (isOwner && member.role != "owner") {
                            Box {
                                IconButton(onClick = { menuExpanded = true }) {
                                    Icon(
                                        imageVector = SimpIcons.MoreVert,
                                        contentDescription = stringResource(Res.string.collab_member_actions),
                                    )
                                }
                                DropdownMenu(
                                    expanded = menuExpanded,
                                    onDismissRequest = { menuExpanded = false },
                                ) {
                                    if (onSetMemberRole != null) {
                                        val nextRole = if (member.role == "editor") "viewer" else "editor"
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    stringResource(
                                                        if (nextRole == "editor") Res.string.collab_make_editor else Res.string.collab_make_viewer,
                                                    ),
                                                )
                                            },
                                            onClick = {
                                                menuExpanded = false
                                                onSetMemberRole(member.userId, nextRole)
                                            },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.collab_remove_member)) },
                                        onClick = {
                                            menuExpanded = false
                                            pendingRemoval = Triple(member, false, true)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.collab_remove_member_tracks)) },
                                        onClick = {
                                            menuExpanded = false
                                            pendingRemoval = Triple(member, true, true)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (!isOwner) {
                OutlinedButton(onClick = { confirmLeave = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(Res.string.collab_leave_playlist))
                }
            }
        }
    }

    pendingRemoval?.let { (member, removeTracks, _) ->
        val name = member.displayName ?: member.userId
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text(stringResource(Res.string.collab_confirm_remove_title, name)) },
            text = {
                Text(
                    stringResource(
                        if (removeTracks) Res.string.collab_confirm_remove_tracks_body else Res.string.collab_confirm_remove_body,
                    ),
                )
            },
            confirmButton = {
                Button(
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    onClick = {
                        pendingRemoval = null
                        onRemoveMember(member.userId, removeTracks)
                    },
                ) {
                    Text(stringResource(if (removeTracks) Res.string.collab_remove_member_tracks else Res.string.collab_remove_member))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoval = null }) {
                    Text(stringResource(Res.string.cancel))
                }
            },
        )
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(stringResource(Res.string.collab_confirm_leave_title)) },
            text = { Text(stringResource(Res.string.collab_confirm_leave_body)) },
            confirmButton = {
                Button(
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    onClick = {
                        confirmLeave = false
                        onLeavePlaylist()
                    },
                ) {
                    Text(stringResource(Res.string.collab_leave_playlist))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmLeave = false }) {
                    Text(stringResource(Res.string.cancel))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkInviteModalSheet(
    generatedUrl: String?,
    onCopyLink: (String) -> Unit,
    onCreateEditorLink: () -> Unit,
    onCreateViewerLink: () -> Unit,
    onDismiss: () -> Unit,
    candidates: List<PlaneGCollaboratorCandidateDto> = emptyList(),
    invitedUserIds: Set<String> = emptySet(),
    onSearchCandidates: ((String) -> Unit)? = null,
    onInviteCandidate: ((userId: String, role: String) -> Unit)? = null,
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedRole by remember { mutableStateOf("editor") }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().imePadding().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = stringResource(Res.string.collab_invite_link_title), style = MaterialTheme.typography.titleLarge)
            Text(
                text = stringResource(Res.string.collab_invite_trust_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onCreateEditorLink, modifier = Modifier.weight(1f)) {
                    Text(stringResource(Res.string.collab_role_editor))
                }
                OutlinedButton(onClick = onCreateViewerLink, modifier = Modifier.weight(1f)) {
                    Text(stringResource(Res.string.collab_role_viewer))
                }
            }
            if (generatedUrl != null) {
                Button(onClick = { onCopyLink(generatedUrl) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(Res.string.collab_invite_copy_link))
                }
            }
            if (onSearchCandidates != null && onInviteCandidate != null) {
                HorizontalDivider()
                Text(text = stringResource(Res.string.collab_invite_people_title), style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedRole == "editor",
                        onClick = { selectedRole = "editor" },
                        label = { Text(stringResource(Res.string.collab_role_editor)) },
                    )
                    FilterChip(
                        selected = selectedRole == "viewer",
                        onClick = { selectedRole = "viewer" },
                        label = { Text(stringResource(Res.string.collab_role_viewer)) },
                    )
                }
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = {
                        searchQuery = it
                        onSearchCandidates(it)
                    },
                    placeholder = { Text(stringResource(Res.string.collab_search_people_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(candidates.take(20), key = { it.userId }) { candidate ->
                        val alreadyInvited = candidate.userId in invitedUserIds
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            UserAvatar(avatarUrl = candidate.avatarUrl, displayName = candidate.displayName, size = 32.dp)
                            Text(
                                text = candidate.displayName,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (alreadyInvited) {
                                Text(
                                    text = stringResource(Res.string.collab_invite_sent),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                OutlinedButton(onClick = { onInviteCandidate(candidate.userId, selectedRole) }) {
                                    Text(stringResource(Res.string.collab_invite_send))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun resolveActivitySubtitle(entry: PlaneGActivityEntryDto): String? =
    when (entry.opKind) {
        "track_added", "track_removed", "track_moved" ->
            entry.payload["track_title_snapshot"]
                ?.jsonPrimitive
                ?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        "meta_updated" ->
            entry.payload["name"]
                ?.jsonPrimitive
                ?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        else -> null
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JoinPlaylistPreviewModalSheet(
    preview: PlaneGInvitePreviewCardDto,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
    errorMessage: String? = null,
    isSubmitting: Boolean = false,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = stringResource(Res.string.collab_join_preview_title), style = MaterialTheme.typography.titleLarge)
            Text(text = preview.playlistName, style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UserAvatar(avatarUrl = preview.ownerAvatarUrl, displayName = preview.ownerDisplayName, size = 24.dp)
                val trackCountLabel = pluralStringResource(Res.plurals.collab_track_count_plural, preview.trackCount, preview.trackCount)
                Text(
                    text =
                        stringResource(
                            Res.string.collab_invite_meta_summary,
                            preview.ownerDisplayName,
                            trackCountLabel,
                            localizedRoleLabel(preview.grantedRole),
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                    Text(stringResource(Res.string.cancel))
                }
                Button(onClick = onAccept, enabled = !isSubmitting, modifier = Modifier.weight(1f)) {
                    Text(stringResource(Res.string.collab_join_accept))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityHistoryModalSheet(
    entries: List<PlaneGActivityEntryDto>,
    hasMore: Boolean,
    isLoading: Boolean,
    onLoadMore: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(text = stringResource(Res.string.collab_activity_title), style = MaterialTheme.typography.titleLarge)
            if (entries.isEmpty() && !isLoading) {
                Text(
                    text = stringResource(Res.string.collab_activity_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(entries, key = { it.seq }) { entry ->
                        val subtitle = resolveActivitySubtitle(entry)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            UserAvatar(avatarUrl = entry.actorAvatarUrl, displayName = entry.actorName, size = 28.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text =
                                        stringResource(
                                            Res.string.collab_activity_entry_title,
                                            entry.actorName ?: "Member",
                                            localizedOpLabel(entry.opKind),
                                        ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (subtitle != null) {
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
                    if (hasMore) {
                        item(key = "load_more") {
                            OutlinedButton(onClick = onLoadMore, enabled = !isLoading, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(Res.string.collab_activity_load_more))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PendingInvitesBanner(
    invites: List<PlaneGPendingInviteDto>,
    inFlightActions: Set<String> = emptySet(),
    onAccept: (inviteId: String) -> Unit,
    onDecline: (inviteId: String) -> Unit,
    onReviewAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (invites.isEmpty()) return
    val first = invites.first()
    val busy =
        "accept_targeted:${first.inviteId}" in inFlightActions ||
            "decline_targeted:${first.inviteId}" in inFlightActions
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                UserAvatar(
                    avatarUrl = first.inviterAvatarUrl,
                    displayName = first.inviterName,
                    size = 36.dp,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text =
                            if (invites.size == 1) {
                                first.playlistTitle
                            } else {
                                stringResource(
                                    Res.string.collab_pending_invites_count,
                                    stringResource(Res.string.collab_pending_invites_title),
                                    invites.size,
                                )
                            },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val firstTrackCount = pluralStringResource(Res.plurals.collab_track_count_plural, first.trackCount, first.trackCount)
                    Text(
                        text =
                            stringResource(
                                Res.string.collab_invite_meta_summary,
                                first.inviterName ?: stringResource(Res.string.collab_role_owner),
                                localizedRoleLabel(first.role),
                                firstTrackCount,
                            ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (invites.size == 1) {
                    TextButton(
                        onClick = { onDecline(first.inviteId) },
                        enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(Res.string.collab_invite_decline))
                    }
                    Button(
                        onClick = { onAccept(first.inviteId) },
                        enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(Res.string.collab_invite_accept))
                    }
                } else {
                    Button(
                        onClick = onReviewAll,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("${stringResource(Res.string.collab_pending_invites_title)} (${invites.size})")
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun PendingInvitesModalSheet(
    invites: List<PlaneGPendingInviteDto>,
    inFlightActions: Set<String> = emptySet(),
    onAccept: (inviteId: String) -> Unit,
    onDecline: (inviteId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(Res.string.collab_pending_invites_title),
                style = MaterialTheme.typography.titleLarge,
            )
            if (invites.isEmpty()) {
                Text(
                    text = stringResource(Res.string.collab_pending_invites_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(invites, key = { it.inviteId }) { invite ->
                        val busy =
                            "accept_targeted:${invite.inviteId}" in inFlightActions ||
                                "decline_targeted:${invite.inviteId}" in inFlightActions
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    UserAvatar(
                                        avatarUrl = invite.inviterAvatarUrl,
                                        displayName = invite.inviterName,
                                        size = 36.dp,
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = invite.playlistTitle,
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            if (invite.playlistKind == "blend") {
                                                Surface(
                                                    shape = RoundedCornerShape(50),
                                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                                ) {
                                                    Text(
                                                        text = "Blend",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                    )
                                                }
                                            }
                                        }
                                        val inviteTrackCount =
                                            pluralStringResource(
                                                Res.plurals.collab_track_count_plural,
                                                invite.trackCount,
                                                invite.trackCount,
                                            )
                                        Text(
                                            text =
                                                stringResource(
                                                    Res.string.collab_invite_meta_summary,
                                                    invite.inviterName ?: stringResource(Res.string.collab_role_owner),
                                                    localizedRoleLabel(invite.role),
                                                    inviteTrackCount,
                                                ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    TextButton(
                                        onClick = { onDecline(invite.inviteId) },
                                        enabled = !busy,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(Res.string.collab_invite_decline))
                                    }
                                    Button(
                                        onClick = { onAccept(invite.inviteId) },
                                        enabled = !busy,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(Res.string.collab_invite_accept))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashPlaylistsModalSheet(
    playlists: List<PlaneGDeletedPlaylistDto>,
    onRestore: (playlistId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = stringResource(Res.string.collab_trash_title), style = MaterialTheme.typography.titleLarge)
            if (playlists.isEmpty()) {
                Text(
                    text = stringResource(Res.string.collab_trash_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(playlists, key = { it.playlistId }) { pl ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(pl.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val trashTracks =
                                    pluralStringResource(
                                        Res.plurals.collab_track_count_plural,
                                        pl.trackCount,
                                        pl.trackCount,
                                    )
                                val trashMembers =
                                    pluralStringResource(
                                        Res.plurals.collab_member_count_plural,
                                        pl.memberCount,
                                        pl.memberCount,
                                    )
                                Text(
                                    text = stringResource(Res.string.collab_trash_meta_summary, trashTracks, trashMembers),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Button(onClick = { onRestore(pl.playlistId) }) {
                                Text(stringResource(Res.string.collab_trash_restore))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
fun ReportPlaylistDialog(
    onSubmit: (reason: String, details: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedReason by remember { mutableStateOf("spam") }
    var details by remember { mutableStateOf("") }
    val reasons =
        listOf(
            "spam" to stringResource(Res.string.collab_report_reason_spam),
            "abuse" to stringResource(Res.string.collab_report_reason_abuse),
            "inappropriate" to stringResource(Res.string.collab_report_reason_inappropriate),
            "copyright" to stringResource(Res.string.collab_report_reason_copyright),
            "other" to stringResource(Res.string.collab_report_reason_other),
        )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.collab_report_playlist)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                reasons.forEach { (key, label) ->
                    FilterChip(
                        selected = selectedReason == key,
                        onClick = { selectedReason = key },
                        label = { Text(label) },
                    )
                }
                OutlinedTextField(
                    value = details,
                    onValueChange = { details = it.take(500) },
                    placeholder = { Text(stringResource(Res.string.collab_report_details_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSubmit(selectedReason, details.ifBlank { null }) }) {
                Text(stringResource(Res.string.collab_report_submit))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(Res.string.cancel))
            }
        },
    )
}
