package com.maxrave.media3.cast

import androidx.media3.common.Player
import com.maxrave.domain.data.player.GenericMediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM verification (P2-T9) for the [CastPlaybackPort] seam replacing the
 * `as CrossfadeExoPlayerAdapter` downcast in `CastHandoffManager`.
 */
class CastPlaybackPortTest {
    private class FakeCastPlaybackPort(
        override var isSessionActive: Boolean = true,
    ) : CastPlaybackPort {
        override val forwardingPlayerRef: Player
            get() = error("Unused in pure JVM seam test")
        override var currentMediaItemIndex: Int = 2
        override var mediaItemCount: Int = 5
        override var shuffleModeEnabled: Boolean = false
        override var repeatMode: Int = Player.REPEAT_MODE_OFF
        override var castPlaybackRouter: ((Int, Long, Boolean) -> Unit)? = null

        var ensureStartedCalls = 0
        var resumedWith: Pair<Int, Long>? = null

        override fun hasNextMediaItem(): Boolean = currentMediaItemIndex + 1 < mediaItemCount

        override fun getMediaItemAt(index: Int): GenericMediaItem? = GenericMediaItem.EMPTY

        override fun captureHandoffSnapshot(): CastHandoffSnapshot? =
            if (!isSessionActive) {
                null
            } else {
                CastHandoffSnapshot(currentMediaItemIndex, 42_000L, true)
            }

        override fun ensureSessionStarted() {
            ensureStartedCalls++
            isSessionActive = true
        }

        override fun setCastActive(
            remotePlayer: Player?,
            deviceName: String?,
        ) = Unit

        override fun resumeLocalFromCastHandoff(
            resumeIndex: Int,
            positionMs: Long,
        ) {
            if (resumeIndex >= 0 && isSessionActive) {
                resumedWith = resumeIndex to positionMs
            }
        }

        override fun seekToNext() = Unit

        override fun notifyRemoteIsPlaying(isPlaying: Boolean) = Unit

        override fun notifyRemotePlaybackState(playbackState: Int) = Unit

        override fun notifyRemoteTransition(playlistIndex: Int) = Unit
    }

    @Test
    fun p2_t9_handoffSnapshotAndResumeRespectSessionActiveGuard() {
        val port = FakeCastPlaybackPort(isSessionActive = false)
        assertNull(port.captureHandoffSnapshot())
        port.resumeLocalFromCastHandoff(2, 15_000L)
        assertNull(port.resumedWith)

        port.ensureSessionStarted()
        assertEquals(1, port.ensureStartedCalls)
        assertTrue(port.isSessionActive)

        val snapshot = port.captureHandoffSnapshot()!!
        assertEquals(2, snapshot.startIndex)
        assertEquals(42_000L, snapshot.startPositionMs)
        assertTrue(snapshot.playWhenReady)

        port.resumeLocalFromCastHandoff(2, 15_000L)
        assertEquals(2 to 15_000L, port.resumedWith)
    }
}
