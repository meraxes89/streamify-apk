package com.maxrave.simpmusic.ui.component.lyrics

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxrave.simpmusic.data.lyrics.LyricsProviderState
import com.maxrave.simpmusic.data.lyrics.LyricsSource
import com.maxrave.simpmusic.ui.icon.Check
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.Search
import com.maxrave.simpmusic.ui.icon.SimpIcons
import com.maxrave.simpmusic.viewModel.SharedViewModel
import org.jetbrains.compose.resources.stringResource
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.lyrics_current
import simpmusic.composeapp.generated.resources.lyrics_provider_title

/** Whether a sheet row can be tapped: the showing source and known misses cannot. */
internal fun providerSheetRowEnabled(
    state: LyricsProviderState,
    isCurrent: Boolean,
): Boolean = !isCurrent && state != LyricsProviderState.NOT_FOUND

/** Whether tapping a row closes the sheet: only a cached answer applies at once. */
internal fun shouldDismissAfterProviderTap(stateAtTap: LyricsProviderState): Boolean = stateAtTap == LyricsProviderState.FOUND

/**
 * Hosts [LyricsProviderSheet] against the ViewModel's ladder state. The
 * sheet stays open across a FETCHING/NOT_FETCHED tap until that source is
 * the one showing; a FOUND tap applies from cache and closes at once.
 */
@Composable
internal fun LyricsProviderSheetHost(
    sharedViewModel: SharedViewModel,
    onDismiss: () -> Unit,
) {
    val settings by sharedViewModel.lyricsLadderSettings.collectAsStateWithLifecycle()
    val states by sharedViewModel.lyricsProviderStates.collectAsStateWithLifecycle()
    val current by sharedViewModel.lyricsLadderSource.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { sharedViewModel.loadLyricsLadderSettings() }

    LyricsProviderSheet(
        sequence = LyricsSource.ordered(settings.order),
        states = states,
        current = current,
        onSelect = { sharedViewModel.selectLyricsProvider(it) },
        onDismiss = onDismiss,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricsProviderSheet(
    sequence: List<LyricsSource>,
    states: Map<LyricsSource, LyricsProviderState>,
    current: LyricsSource?,
    onSelect: (LyricsSource) -> Unit,
    onDismiss: () -> Unit,
) {
    var requestedSource by remember { mutableStateOf<LyricsSource?>(null) }
    LaunchedEffect(current, requestedSource) {
        val requested = requestedSource
        if (requested != null && current == requested) onDismiss()
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text(
                text = stringResource(Res.string.lyrics_provider_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(12.dp))
            sequence.forEach { source ->
                val state = states[source] ?: LyricsProviderState.NOT_FETCHED
                val isCurrent = source == current
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = providerSheetRowEnabled(state, isCurrent)) {
                                requestedSource = source
                                onSelect(source)
                                if (shouldDismissAfterProviderTap(state)) onDismiss()
                            }.padding(vertical = 10.dp),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(28.dp),
                    ) {
                        when {
                            state == LyricsProviderState.FETCHING -> {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            isCurrent || state == LyricsProviderState.FOUND -> {
                                Icon(
                                    imageVector = SimpIcons.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            state == LyricsProviderState.NOT_FOUND -> {
                                Icon(
                                    imageVector = SimpIcons.Close,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            else -> {
                                Icon(
                                    imageVector = SimpIcons.Search,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = source.label,
                            style = MaterialTheme.typography.bodyLarge,
                            color =
                                if (providerSheetRowEnabled(state, isCurrent)) {
                                    Color.Unspecified
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                        Text(
                            text =
                                if (isCurrent) {
                                    stringResource(Res.string.lyrics_current)
                                } else {
                                    source.detail
                                },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}