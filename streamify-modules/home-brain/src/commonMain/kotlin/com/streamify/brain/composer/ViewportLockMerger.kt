package com.streamify.brain.composer

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.FeedPhase
import com.streamify.brain.api.HomeFeedSnapshot
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.YtmPassthroughItem

/**
 * Kernel K6 (Reveal):
 * Prevents visible Quick Picks items from jumping under the user's thumb while hydrating
 * or refreshing in the background. Locked slot IDs remain frozen until [applyStagedRefresh]
 * is triggered, while below-the-fold shelves hydrate immediately.
 */
internal class ViewportLockMerger {
    private val lockedSlotsByShelf = HashMap<String, List<TrackKey>>()
    private var stagedSnapshot: HomeFeedSnapshot? = null

    fun setLockedSlots(shelfId: String, trackKeys: List<TrackKey>) {
        if (trackKeys.isEmpty()) {
            lockedSlotsByShelf.remove(shelfId)
        } else {
            lockedSlotsByShelf[shelfId] = trackKeys.distinct()
        }
    }

    fun clearAllLocks() {
        lockedSlotsByShelf.clear()
        stagedSnapshot = null
    }

    fun merge(
        current: HomeFeedSnapshot,
        incoming: HomeFeedSnapshot,
        quickPicksShelfId: String,
    ): HomeFeedSnapshot {
        val lockedKeys = lockedSlotsByShelf[quickPicksShelfId].orEmpty()
        if (current.phase == FeedPhase.INITIAL || lockedKeys.isEmpty()) {
            stagedSnapshot = null
            return incoming.copy(hasStagedRefresh = false)
        }

        val currentQuick = current.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .firstOrNull { it.id == quickPicksShelfId }
            ?: run {
                stagedSnapshot = null
                return incoming.copy(hasStagedRefresh = false)
            }

        val incomingQuick = incoming.shelves
            .filterIsInstance<HomeShelf.QuickPicksShelf>()
            .firstOrNull { it.id == quickPicksShelfId }
            ?: run {
                stagedSnapshot = null
                return incoming.copy(hasStagedRefresh = false)
            }

        val lockedPrefixCount = lockedKeys.size.coerceAtMost(currentQuick.items.size)
        val currentLockedIds = currentQuick.items.take(lockedPrefixCount).map { it.candidate.trackKey }
        val incomingLockedIds = incomingQuick.items.take(lockedPrefixCount).map { it.candidate.trackKey }

        if (currentLockedIds == incomingLockedIds) {
            stagedSnapshot = null
            return incoming.copy(hasStagedRefresh = false)
        }

        // Freeze the locked Quick Picks items in place, fill remaining tail slots with new non-duplicate picks,
        // and allow below-the-fold shelves to hydrate immediately while staging the full new Quick Picks!
        val frozenPrefix = currentQuick.items.filter { it.candidate.trackKey in lockedKeys.toSet() }
        val frozenKeySet = frozenPrefix.map { it.candidate.trackKey }.toSet()
        val tailReplacements = incomingQuick.items.filter { it.candidate.trackKey !in frozenKeySet }
        val mergedQuickItems = (frozenPrefix + tailReplacements).take(maxOf(currentQuick.items.size, incomingQuick.items.size))
        val mergedQuick = currentQuick.copy(items = mergedQuickItems)

        val updatedShelves = incoming.shelves.map { shelf ->
            if (shelf is HomeShelf.QuickPicksShelf && shelf.id == quickPicksShelfId) mergedQuick else shelf
        }

        stagedSnapshot = incoming.copy(hasStagedRefresh = false)
        return incoming.copy(
            shelves = updatedShelves,
            hasStagedRefresh = true,
        )
    }

    fun consumeStagedRefresh(): HomeFeedSnapshot? {
        val pending = stagedSnapshot ?: return null
        stagedSnapshot = null
        return pending.copy(hasStagedRefresh = false)
    }

    fun stripVetoedTrack(current: HomeFeedSnapshot, trackKey: TrackKey): HomeFeedSnapshot {
        stagedSnapshot = stagedSnapshot?.let { stripTrackFromSnapshot(it, trackKey) }
        return stripTrackFromSnapshot(current, trackKey)
    }

    fun stripVetoedArtist(current: HomeFeedSnapshot, artistId: ArtistId): HomeFeedSnapshot {
        stagedSnapshot = stagedSnapshot?.let { stripArtistFromSnapshot(it, artistId) }
        return stripArtistFromSnapshot(current, artistId)
    }

    private fun stripTrackFromSnapshot(snap: HomeFeedSnapshot, trackKey: TrackKey): HomeFeedSnapshot {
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
                is HomeShelf.ArtistCarouselShelf,
                is HomeShelf.MixGridShelf,
                -> shelf
            }
        }
        return snap.copy(shelves = nextShelves, revision = snap.revision + 1)
    }

    private fun stripArtistFromSnapshot(snap: HomeFeedSnapshot, artistId: ArtistId): HomeFeedSnapshot {
        val nextShelves = snap.shelves.mapNotNull { shelf ->
            when (shelf) {
                is HomeShelf.QuickPicksShelf -> {
                    val items = shelf.items.filterNot { artistId in it.candidate.artistIds }
                    if (items.isEmpty()) null else shelf.copy(items = items)
                }
                is HomeShelf.ArtistCarouselShelf -> {
                    val artists = shelf.artists.filterNot { it.artist.artistId == artistId }
                    if (artists.isEmpty()) null else shelf.copy(artists = artists)
                }
                is HomeShelf.ChartShelf -> {
                    shelf.copy(
                        tracks = shelf.tracks.filterNot { artistId in it.candidate.artistIds },
                        artists = shelf.artists.filterNot { it.artist.artistId == artistId },
                    )
                }
                is HomeShelf.PlaylistShelf -> {
                    shelf.copy(
                        highlightTracks = shelf.highlightTracks.filterNot { artistId in it.candidate.artistIds },
                    )
                }
                is HomeShelf.YtmPassthroughShelf -> {
                    val items = shelf.items.filterNot { artistId in it.artistIds || it.id == artistId.value }
                    if (items.isEmpty()) null else shelf.copy(items = items)
                }
                is HomeShelf.MixGridShelf -> shelf
            }
        }
        return snap.copy(shelves = nextShelves, revision = snap.revision + 1)
    }
}
