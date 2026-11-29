package com.streamify.brain.composer

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.FeedPhase
import com.streamify.brain.api.HomeFeedSnapshot
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.YtmPassthroughItem
import com.streamify.brain.spi.IdentityResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/**
 * Kernel K6 (Reveal):
 * Prevents visible Quick Picks items from jumping under the user's thumb while hydrating
 * or refreshing in the background. Locked slot IDs remain frozen until [applyStagedRefresh]
 * is triggered, while below-the-fold shelves hydrate immediately.
 *
 * All internal state is held in a lock-free CAS [MutableStateFlow] so UI-thread viewport
 * events and background refresh coroutines stay safe across all KMP targets.
 */
internal class ViewportLockMerger {
    private data class LockState(
        val lockedSlotsByShelf: Map<String, List<TrackKey>> = emptyMap(),
        val stagedSnapshot: HomeFeedSnapshot? = null,
    )

    private val state = MutableStateFlow(LockState())

    fun setLockedSlots(shelfId: String, trackKeys: List<TrackKey>) {
        state.update { s ->
            val next = if (trackKeys.isEmpty()) {
                s.lockedSlotsByShelf - shelfId
            } else {
                s.lockedSlotsByShelf + (shelfId to trackKeys.distinct())
            }
            s.copy(lockedSlotsByShelf = next)
        }
    }

    fun clearAllLocks() {
        state.value = LockState()
    }

    fun merge(
        current: HomeFeedSnapshot,
        incoming: HomeFeedSnapshot,
        quickPicksShelfId: String,
        bypassLock: Boolean = false,
    ): HomeFeedSnapshot {
        var result = incoming.copy(hasStagedRefresh = false)
        state.update { s ->
            val lockedKeys = s.lockedSlotsByShelf[quickPicksShelfId].orEmpty()
            if (bypassLock || current.phase == FeedPhase.INITIAL || lockedKeys.isEmpty()) {
                result = incoming.copy(hasStagedRefresh = false)
                return@update s.copy(stagedSnapshot = null)
            }

            val currentQuick = current.shelves
                .filterIsInstance<HomeShelf.QuickPicksShelf>()
                .firstOrNull { it.id == quickPicksShelfId }
            val incomingQuick = incoming.shelves
                .filterIsInstance<HomeShelf.QuickPicksShelf>()
                .firstOrNull { it.id == quickPicksShelfId }

            if (currentQuick == null || incomingQuick == null) {
                result = incoming.copy(hasStagedRefresh = false)
                return@update s.copy(stagedSnapshot = null)
            }

            // Lock all slots from index 0 up through the furthest currently visible item so
            // scrolled cards stay at their exact grid indices instead of jumping left to 0.
            val lockedKeySet = lockedKeys.toSet()
            val lastVisibleIdx = currentQuick.items.indexOfLast { it.candidate.trackKey in lockedKeySet }
            val frozenPrefixCount = if (lastVisibleIdx >= 0) {
                (lastVisibleIdx + 1).coerceAtMost(currentQuick.items.size)
            } else {
                lockedKeys.size.coerceAtMost(currentQuick.items.size)
            }

            val frozenPrefix = currentQuick.items.take(frozenPrefixCount)
            val currentLockedIds = frozenPrefix.map { it.candidate.trackKey }
            val incomingLockedIds = incomingQuick.items.take(frozenPrefixCount).map { it.candidate.trackKey }

            if (currentLockedIds == incomingLockedIds) {
                result = incoming.copy(hasStagedRefresh = false)
                return@update s.copy(stagedSnapshot = null)
            }

            val frozenKeySet = currentLockedIds.toSet()
            val tailReplacements = incomingQuick.items.filter { it.candidate.trackKey !in frozenKeySet }
            val mergedQuickItems = (frozenPrefix + tailReplacements)
                .take(maxOf(currentQuick.items.size, incomingQuick.items.size))
            val mergedQuick = currentQuick.copy(items = mergedQuickItems)

            val updatedShelves = incoming.shelves.map { shelf ->
                if (shelf is HomeShelf.QuickPicksShelf && shelf.id == quickPicksShelfId) mergedQuick else shelf
            }

            result = incoming.copy(
                shelves = updatedShelves,
                hasStagedRefresh = true,
            )
            s.copy(stagedSnapshot = incoming.copy(hasStagedRefresh = false))
        }
        return result
    }

    fun consumeStagedRefresh(): HomeFeedSnapshot? {
        val prev = state.getAndUpdate { it.copy(stagedSnapshot = null) }
        return prev.stagedSnapshot?.copy(hasStagedRefresh = false)
    }

    fun stripVetoedTrack(current: HomeFeedSnapshot, trackKey: TrackKey): HomeFeedSnapshot {
        state.update { s ->
            s.copy(stagedSnapshot = s.stagedSnapshot?.let { stripTrackFromSnapshot(it, trackKey) })
        }
        return stripTrackFromSnapshot(current, trackKey)
    }

    fun stripVetoedArtist(
        current: HomeFeedSnapshot,
        artistId: ArtistId,
        artistName: String? = null,
        identityResolver: IdentityResolver? = null,
    ): HomeFeedSnapshot {
        state.update { s ->
            s.copy(
                stagedSnapshot = s.stagedSnapshot?.let {
                    stripArtistFromSnapshot(it, artistId, artistName, identityResolver)
                },
            )
        }
        return stripArtistFromSnapshot(current, artistId, artistName, identityResolver)
    }

    fun stripTrackFromSnapshot(snap: HomeFeedSnapshot, trackKey: TrackKey): HomeFeedSnapshot {
        val nextShelves = snap.shelves.mapNotNull { shelf ->
            when (shelf) {
                is HomeShelf.QuickPicksShelf -> {
                    val items = shelf.items.filterNot { it.candidate.trackKey == trackKey }
                    if (items.isEmpty()) null else shelf.copy(items = items)
                }
                is HomeShelf.ChartShelf -> {
                    val tracks = shelf.tracks.filterNot { it.candidate.trackKey == trackKey }
                    shelf.copy(tracks = tracks)
                }
                is HomeShelf.PlaylistShelf -> {
                    val highlights = shelf.highlightTracks.filterNot { it.candidate.trackKey == trackKey }
                    shelf.copy(highlightTracks = highlights)
                }
                is HomeShelf.YtmPassthroughShelf -> {
                    val items = shelf.items.filterNot {
                        it.itemType == YtmPassthroughItem.Kind.TRACK && it.id == trackKey.value
                    }
                    if (items.isEmpty()) null else shelf.copy(items = items)
                }
                is HomeShelf.NewReleasesShelf -> {
                    val items = shelf.items.filterNot { it.candidate.trackKey == trackKey }
                    if (items.isEmpty()) null else shelf.copy(items = items)
                }
                is HomeShelf.ArtistCarouselShelf,
                is HomeShelf.MixGridShelf,
                -> shelf
            }
        }
        if (nextShelves == snap.shelves) return snap
        return snap.copy(shelves = nextShelves, revision = snap.revision + 1)
    }

    fun stripArtistFromSnapshot(
        snap: HomeFeedSnapshot,
        artistId: ArtistId,
        artistName: String? = null,
        identityResolver: IdentityResolver? = null,
    ): HomeFeedSnapshot {
        val vetoedKeys = identityResolver?.canonicalArtistKeys(
            artistIds = listOf(artistId),
            artistNames = listOfNotNull(artistName?.takeIf { it.isNotBlank() }),
        ).orEmpty()

        fun matchesArtist(ids: List<ArtistId>, names: List<String>, directMatch: Boolean = false): Boolean {
            if (directMatch || artistId in ids) return true
            if (vetoedKeys.isEmpty() || identityResolver == null) return false
            return identityResolver.canonicalArtistKeys(ids, names).any { it in vetoedKeys }
        }

        val nextShelves = snap.shelves.mapNotNull { shelf ->
            when (shelf) {
                is HomeShelf.QuickPicksShelf -> {
                    val items = shelf.items.filterNot {
                        matchesArtist(it.candidate.artistIds, it.candidate.artistNames)
                    }
                    if (items.isEmpty()) null else shelf.copy(items = items)
                }
                is HomeShelf.ArtistCarouselShelf -> {
                    val artists = shelf.artists.filterNot {
                        matchesArtist(listOf(it.artist.artistId), listOf(it.artist.name))
                    }
                    if (artists.isEmpty()) null else shelf.copy(artists = artists)
                }
                is HomeShelf.ChartShelf -> {
                    shelf.copy(
                        tracks = shelf.tracks.filterNot {
                            matchesArtist(it.candidate.artistIds, it.candidate.artistNames)
                        },
                        artists = shelf.artists.filterNot {
                            matchesArtist(listOf(it.artist.artistId), listOf(it.artist.name))
                        },
                    )
                }
                is HomeShelf.PlaylistShelf -> {
                    shelf.copy(
                        highlightTracks = shelf.highlightTracks.filterNot {
                            matchesArtist(it.candidate.artistIds, it.candidate.artistNames)
                        },
                    )
                }
                is HomeShelf.YtmPassthroughShelf -> {
                    val items = shelf.items.filterNot {
                        matchesArtist(it.artistIds, it.artistNames, directMatch = it.id == artistId.value)
                    }
                    if (items.isEmpty()) null else shelf.copy(items = items)
                }
                is HomeShelf.NewReleasesShelf -> {
                    val items = shelf.items.filterNot {
                        matchesArtist(it.candidate.artistIds, it.candidate.artistNames)
                    }
                    if (items.isEmpty()) null else shelf.copy(items = items)
                }
                is HomeShelf.MixGridShelf -> shelf
            }
        }
        if (nextShelves == snap.shelves) return snap
        return snap.copy(shelves = nextShelves, revision = snap.revision + 1)
    }
}
