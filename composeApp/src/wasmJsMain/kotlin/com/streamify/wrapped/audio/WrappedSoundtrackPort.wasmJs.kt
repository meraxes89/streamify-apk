package com.streamify.wrapped.audio

private class WasmWrappedSoundtrackBackend : WrappedSoundtrackBackend {
    override val cacheSizeBytes: Long = 0L

    override suspend fun requestTransientFocus(onFocusLost: () -> Unit): Boolean = true

    override fun abandonFocus() = Unit

    override suspend fun prepareAndPlay(
        slot: Int,
        streamUrl: String,
        startOffsetMs: Long,
        initialVolume: Float,
    ): Boolean = false

    override suspend fun setVolume(slot: Int, volume: Float) = Unit

    override suspend fun stopSlot(slot: Int) = Unit

    override suspend fun pauseAll() = Unit

    override suspend fun releaseAll() = Unit

    override suspend fun purgeCache() = Unit
}

actual fun createWrappedSoundtrackBackend(): WrappedSoundtrackBackend = WasmWrappedSoundtrackBackend()

actual suspend fun sweepWrappedAudioOrphanCache() = Unit
