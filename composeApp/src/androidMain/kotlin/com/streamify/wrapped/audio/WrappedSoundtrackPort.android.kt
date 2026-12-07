package com.streamify.wrapped.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.koin.mp.KoinPlatform
import java.io.File
import kotlin.coroutines.resume

private class AndroidWrappedSoundtrackBackend(
    private val context: Context,
) : WrappedSoundtrackBackend {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var legacyFocusListener: AudioManager.OnAudioFocusChangeListener? = null

    private val cacheDir = File(context.cacheDir, WrappedSoundtrackEngine.CACHE_DIR_NAME)
    private val players = arrayOfNulls<MediaPlayer>(2)

    override val cacheSizeBytes: Long
        get() = if (cacheDir.exists()) cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L

    override suspend fun requestTransientFocus(onFocusLost: () -> Unit): Boolean {
        val manager = audioManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setOnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                        onFocusLost()
                    }
                }
                .build()
            focusRequest = req
            manager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            val listener = AudioManager.OnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    onFocusLost()
                }
            }
            legacyFocusListener = listener
            @Suppress("DEPRECATION")
            manager.requestAudioFocus(
                listener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    override fun abandonFocus() {
        val manager = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { manager.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            legacyFocusListener?.let { manager.abandonAudioFocus(it) }
            legacyFocusListener = null
        }
    }

    override suspend fun prepareAndPlay(
        slot: Int,
        streamUrl: String,
        startOffsetMs: Long,
        initialVolume: Float,
    ): Boolean = withContext(Dispatchers.IO) {
        val idx = slot.coerceIn(0, 1)
        runCatching {
            players[idx]?.release()
            players[idx] = null
        }
        val mp = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            setDataSource(streamUrl)
        }
        val prepared = suspendCancellableCoroutine<Boolean> { cont ->
            mp.setOnPreparedListener { ready ->
                val vol = initialVolume.coerceIn(0f, 1f)
                ready.setVolume(vol, vol)
                if (startOffsetMs > 0L) {
                    runCatching { ready.seekTo(startOffsetMs.toInt()) }
                }
                ready.start()
                if (cont.isActive) cont.resume(true)
            }
            mp.setOnErrorListener { failed, _, _ ->
                runCatching { failed.release() }
                if (cont.isActive) cont.resume(false)
                true
            }
            cont.invokeOnCancellation {
                runCatching { mp.release() }
            }
            runCatching { mp.prepareAsync() }.onFailure {
                runCatching { mp.release() }
                if (cont.isActive) cont.resume(false)
            }
        }
        if (prepared) {
            players[idx] = mp
        }
        prepared
    }

    override suspend fun setVolume(slot: Int, volume: Float) = withContext(Dispatchers.Main.immediate) {
        val vol = volume.coerceIn(0f, 1f)
        runCatching { players.getOrNull(slot)?.setVolume(vol, vol) }
        Unit
    }

    override suspend fun stopSlot(slot: Int) = withContext(Dispatchers.Main.immediate) {
        val idx = slot.coerceIn(0, 1)
        runCatching {
            players[idx]?.stop()
            players[idx]?.release()
        }
        players[idx] = null
    }

    override suspend fun pauseAll() = withContext(Dispatchers.Main.immediate) {
        players.forEach { mp ->
            runCatching {
                if (mp?.isPlaying == true) mp.pause()
            }
        }
    }

    override suspend fun releaseAll() = withContext(Dispatchers.Main.immediate) {
        for (i in players.indices) {
            runCatching { players[i]?.release() }
            players[i] = null
        }
    }

    override suspend fun purgeCache() = withContext(Dispatchers.IO) {
        if (cacheDir.exists()) {
            cacheDir.deleteRecursively()
        }
        Unit
    }
}

actual fun createWrappedSoundtrackBackend(): WrappedSoundtrackBackend {
    val context = KoinPlatform.getKoin().get<Context>()
    return AndroidWrappedSoundtrackBackend(context)
}

actual suspend fun sweepWrappedAudioOrphanCache() = withContext(Dispatchers.IO) {
    val context = KoinPlatform.getKoin().getOrNull<Context>() ?: return@withContext
    val dir = File(context.cacheDir, WrappedSoundtrackEngine.CACHE_DIR_NAME)
    if (dir.exists()) {
        dir.deleteRecursively()
    }
}
