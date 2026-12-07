package com.streamify.wrapped.audio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private class JvmWrappedSoundtrackBackend : WrappedSoundtrackBackend {
    private val cacheDir = File(System.getProperty("java.io.tmpdir"), WrappedSoundtrackEngine.CACHE_DIR_NAME)
    private val slotVolumes = floatArrayOf(1f, 1f)

    override val cacheSizeBytes: Long
        get() = if (cacheDir.exists()) cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L

    override suspend fun requestTransientFocus(onFocusLost: () -> Unit): Boolean = true

    override fun abandonFocus() = Unit

    override suspend fun prepareAndPlay(
        slot: Int,
        streamUrl: String,
        startOffsetMs: Long,
        initialVolume: Float,
    ): Boolean {
        val idx = slot.coerceIn(0, 1)
        slotVolumes[idx] = initialVolume.coerceIn(0f, 1f)
        return streamUrl.isNotBlank()
    }

    override suspend fun setVolume(slot: Int, volume: Float) {
        slotVolumes[slot.coerceIn(0, 1)] = volume.coerceIn(0f, 1f)
    }

    override suspend fun stopSlot(slot: Int) = Unit

    override suspend fun pauseAll() = Unit

    override suspend fun releaseAll() = Unit

    override suspend fun purgeCache() = withContext(Dispatchers.IO) {
        if (cacheDir.exists()) {
            cacheDir.deleteRecursively()
        }
        Unit
    }
}

actual fun createWrappedSoundtrackBackend(): WrappedSoundtrackBackend = JvmWrappedSoundtrackBackend()

actual suspend fun sweepWrappedAudioOrphanCache() = withContext(Dispatchers.IO) {
    val dir = File(System.getProperty("java.io.tmpdir"), WrappedSoundtrackEngine.CACHE_DIR_NAME)
    if (dir.exists()) {
        dir.deleteRecursively()
    }
}
