package com.maxrave.simpmusic.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.maxrave.simpmusic.ui.icon.Lock
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.viewModel.AddedByUi
import com.streamify.supabase.v5.PlaneGInvitePreviewCardDto
import com.streamify.supabase.v5.PlaneGMemberDto
import com.streamify.sync.playlist.PlaylistSyncAccessState
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.cancel
import simpmusic.composeapp.generated.resources.collab_added_by
import simpmusic.composeapp.generated.resources.collab_discard
import simpmusic.composeapp.generated.resources.collab_editor_soft_warning
import simpmusic.composeapp.generated.resources.collab_invite_copy_link
import simpmusic.composeapp.generated.resources.collab_invite_link_title
import simpmusic.composeapp.generated.resources.collab_invite_trust_warning
import simpmusic.composeapp.generated.resources.collab_join_accept
import simpmusic.composeapp.generated.resources.collab_join_preview_title
import simpmusic.composeapp.generated.resources.collab_keep_a_copy
import simpmusic.composeapp.generated.resources.collab_leave_playlist
import simpmusic.composeapp.generated.resources.collab_manage_title
import simpmusic.composeapp.generated.resources.collab_remove_member
import simpmusic.composeapp.generated.resources.collab_remove_member_tracks
import simpmusic.composeapp.generated.resources.collab_revoked_banner
import simpmusic.composeapp.generated.resources.collab_role_editor
import simpmusic.composeapp.generated.resources.collab_role_owner
import simpmusic.composeapp.generated.resources.collab_role_viewer
import simpmusic.composeapp.generated.resources.collab_sync_synced
import simpmusic.composeapp.generated.resources.collab_sync_syncing
import simpmusic.composeapp.generated.resources.collab_toggle_subtitle
import simpmusic.composeapp.generated.resources.collab_toggle_title
import simpmusic.composeapp.generated.resources.collab_trashed_banner
import simpmusic.composeapp.generated.resources.collab_view_only_locked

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
) {
    Column(modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onManageClick)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                members.take(5).forEach { member ->
                    UserAvatar(avatarUrl = member.avatarUrl, displayName = member.displayName, size = 24.dp)
                }
                if (members.size > 5) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier =
                            Modifier
                                .size(24.dp)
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
            val roleText =
                when (role) {
                    "owner" -> stringResource(Res.string.collab_role_owner)
                    "editor" -> stringResource(Res.string.collab_role_editor)
                    else -> stringResource(Res.string.collab_role_viewer)
                }
            Text(
                text = roleText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text =
                    if (isSyncing) {
                        stringResource(Res.string.collab_sync_syncing)
                    } else {
                        stringResource(Res.string.collab_sync_synced)
                    },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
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
                .let { if (onClick != null) it.clickable(onClick = onClick) else it },
    ) {
        UserAvatar(avatarUrl = addedBy.avatarUrl, displayName = addedBy.displayName, size = 16.dp)
        Text(
            text = stringResource(Res.string.collab_added_by, addedBy.displayName),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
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
            members.forEach { member ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    UserAvatar(avatarUrl = member.avatarUrl, displayName = member.displayName, size = 32.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(member.displayName ?: member.userId, style = MaterialTheme.typography.bodyMedium)
                        Text(member.role, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (isOwner) {
                        TextButton(onClick = { onRemoveMember(member.userId, false) }) {
                            Text(stringResource(Res.string.collab_remove_member))
                        }
                        TextButton(onClick = { onRemoveMember(member.userId, true) }) {
                            Text(stringResource(Res.string.collab_remove_member_tracks))
                        }
                    }
                }
            }
            if (!isOwner) {
                OutlinedButton(onClick = onLeavePlaylist, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(Res.string.collab_leave_playlist))
                }
            }
        }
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
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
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
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JoinPlaylistPreviewModalSheet(
    preview: PlaneGInvitePreviewCardDto,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = stringResource(Res.string.collab_join_preview_title), style = MaterialTheme.typography.titleLarge)
            Text(text = preview.playlistName, style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UserAvatar(avatarUrl = preview.ownerAvatarUrl, displayName = preview.ownerDisplayName, size = 24.dp)
                Text(
                    text = "${preview.ownerDisplayName} • ${preview.trackCount} • ${preview.grantedRole}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                    Text(stringResource(Res.string.cancel))
                }
                Button(onClick = onAccept, modifier = Modifier.weight(1f)) {
                    Text(stringResource(Res.string.collab_join_accept))
                }
            }
        }
    }
}
