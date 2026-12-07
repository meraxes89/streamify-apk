package com.streamify.wrapped.audio

import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.seekToTime
import platform.AVFoundation.setVolume
import platform.CoreMedia.CMTimeMake
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL

@OptIn(ExperimentalForeignApi::class)
private class IosWrappedSoundtrackBackend : WrappedSoundtrackBackend {
    private val players = arrayOfNulls<AVPlayer>(2)
    private val cachePath = "${NSTemporaryDirectory()}${WrappedSoundtrackEngine.CACHE_DIR_NAME}"

    override val cacheSizeBytes: Long = 0L

    override suspend fun requestTransientFocus(onFocusLost: () -> Unit): Boolean = true

    override fun abandonFocus() = Unit

    override suspend fun prepareAndPlay(
        slot: Int,
        streamUrl: String,
        startOffsetMs: Long,
        initialVolume: Float,
    ): Boolean {
        val url = NSURL.URLWithString(streamUrl) ?: return false
        val idx = slot.coerceIn(0, 1)
        players[idx]?.pause()
        val player = AVPlayer(uRL = url)
        player.volume = initialVolume.coerceIn(0f, 1f)
        if (startOffsetMs > 0L) {
            player.seekToTime(CMTimeMake(value = startOffsetMs, timescale = 1000))
        }
        player.play()
        players[idx] = player
        return true
    }

    override suspend fun setVolume(slot: Int, volume: Float) {
        players.getOrNull(slot)?.volume = volume.coerceIn(0f, 1f)
    }

    override suspend fun stopSlot(slot: Int) {
        val idx = slot.coerceIn(0, 1)
        players[idx]?.pause()
        players[idx] = null
    }

    override suspend fun pauseAll() {
        players.forEach { it?.pause() }
    }

    override suspend fun releaseAll() {
        for (i in players.indices) {
            players[i]?.pause()
            players[i] = null
        }
    }

    override suspend fun purgeCache() {
        val fm = NSFileManager.defaultManager
        if (fm.fileExistsAtPath(cachePath)) {
            fm.removeItemAtPath(cachePath, error = null)
        }
    }
}

actual fun createWrappedSoundtrackBackend(): WrappedSoundtrackBackend = IosWrappedSoundtrackBackend()

actual suspend fun sweepWrappedAudioOrphanCache() {
    val path = "${NSTemporaryDirectory()}${WrappedSoundtrackEngine.CACHE_DIR_NAME}"
    val fm = NSFileManager.defaultManager
    if (fm.fileExistsAtPath(path)) {
        fm.removeItemAtPath(path, error = null)
    }
}
