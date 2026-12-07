package com.streamify.wrapped.audio

import android.content.Context
import android.media.AudioAttributes as AndroidAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.mp.KoinPlatform
import java.io.File

@OptIn(UnstableApi::class)
private class AndroidWrappedSoundtrackBackend(
    private val context: Context,
) : WrappedSoundtrackBackend {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var legacyFocusListener: AudioManager.OnAudioFocusChangeListener? = null

    private val cacheDir = File(context.cacheDir, WrappedSoundtrackEngine.CACHE_DIR_NAME)
    private var dbProvider: StandaloneDatabaseProvider? = null
    private var simpleCache: SimpleCache? = null
    private val players = arrayOfNulls<ExoPlayer>(2)

    override val cacheSizeBytes: Long
        get() = cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun ensureCache(): SimpleCache {
        simpleCache?.let { return it }
        cacheDir.mkdirs()
        val db = StandaloneDatabaseProvider(context).also { dbProvider = it }
        val evictor = LeastRecentlyUsedCacheEvictor(WrappedSoundtrackEngine.MAX_CACHE_BYTES)
        return SimpleCache(cacheDir, evictor, db).also { simpleCache = it }
    }

    override suspend fun requestTransientFocus(onFocusLost: () -> Unit): Boolean {
        val manager = audioManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AndroidAudioAttributes.Builder()
                        .setUsage(AndroidAudioAttributes.USAGE_MEDIA)
                        .setContentType(AndroidAudioAttributes.CONTENT_TYPE_MUSIC)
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
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        val idx = slot.coerceIn(0, 1)
        val cache = ensureCache()
        val upstream = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
        val cacheFactory = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        val player = players[idx] ?: ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cacheFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                false,
            )
            .build()
            .also { players[idx] = it }

        player.volume = initialVolume.coerceIn(0f, 1f)
        player.setMediaItem(MediaItem.fromUri(streamUrl), startOffsetMs.coerceAtLeast(0L))
        player.prepare()
        player.playWhenReady = true
        true
    }

    override suspend fun setVolume(slot: Int, volume: Float) = withContext(Dispatchers.Main.immediate) {
        players.getOrNull(slot)?.volume = volume.coerceIn(0f, 1f)
    }

    override suspend fun stopSlot(slot: Int) = withContext(Dispatchers.Main.immediate) {
        players.getOrNull(slot)?.apply {
            playWhenReady = false
            stop()
            clearMediaItems()
        }
        Unit
    }

    override suspend fun pauseAll() = withContext(Dispatchers.Main.immediate) {
        players.forEach { it?.playWhenReady = false }
    }

    override suspend fun releaseAll() = withContext(Dispatchers.Main.immediate) {
        for (i in players.indices) {
            players[i]?.release()
            players[i] = null
        }
        simpleCache?.release()
        simpleCache = null
        dbProvider?.close()
        dbProvider = null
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
