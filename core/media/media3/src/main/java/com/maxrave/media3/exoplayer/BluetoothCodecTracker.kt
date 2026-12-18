package com.maxrave.media3.exoplayer

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothCodecConfig
import android.bluetooth.BluetoothCodecStatus
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.annotation.RequiresApi
import com.maxrave.logger.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The A2DP codec in force on the connected device, flattened for the pipeline snapshot. */
internal data class BluetoothCodecInfo(
    val codecName: String? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val bitrateKbps: Int? = null,
)

/**
 * Realtime Bluetooth codec telemetry for the audio pipeline, API 33+ only.
 *
 * Android reports the negotiated A2DP codec as a typed [BluetoothCodecStatus] on the
 * codec-changed broadcast; that broadcast is the only public surface for it (querying a
 * live codec status off the A2DP profile is not exposed to apps in the public SDK), so
 * this tracker is a receiver and nothing else. It is best-effort by contract: every
 * failure degrades to "system managed" (a null [codec]) instead of ever disturbing
 * playback, and no permission is requested — before API 33 the tracker never starts and
 * [codec] stays null.
 */
internal class BluetoothCodecTracker(
    private val context: Context,
) {
    private val _codec = MutableStateFlow<BluetoothCodecInfo?>(null)

    /** The codec in force, or null while unknown / system-managed. */
    val codec: StateFlow<BluetoothCodecInfo?> = _codec.asStateFlow()

    private var started = false

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                val intent = intent ?: return
                when (intent.action) {
                    ACTION_CODEC_CONFIG_CHANGED -> {
                        parseCodecIntent(intent)
                    }
                    BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                        val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
                        if (state == BluetoothProfile.STATE_DISCONNECTED) {
                            _codec.value = null
                        }
                    }
                    BluetoothAdapter.ACTION_STATE_CHANGED -> {
                        val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                        if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                            _codec.value = null
                        }
                    }
                }
            }
        }

    /** Register for codec broadcasts. Idempotent; no-op below API 33. */
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun start() {
        if (started || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        started = true
        val filter =
            IntentFilter().apply {
                addAction(ACTION_CODEC_CONFIG_CHANGED)
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            }
        try {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } catch (e: Exception) {
            Logger.w(TAG, "Bluetooth codec receiver registration failed: ${e.message}")
        }
    }

    /** Unregister and clear the codec. Idempotent. */
    fun stop() {
        if (!started) return
        started = false
        try {
            context.unregisterReceiver(receiver)
        } catch (e: Exception) {
            Logger.w(TAG, "Bluetooth codec receiver unregister failed: ${e.message}")
        }
        _codec.value = null
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun parseCodecIntent(intent: Intent) {
        val status =
            try {
                intent.getParcelableExtra(EXTRA_CODEC_STATUS, BluetoothCodecStatus::class.java)
            } catch (e: Exception) {
                Logger.w(TAG, "Bluetooth codec status extra unreadable: ${e.message}")
                null
            }
        val config = status?.codecConfig ?: return
        _codec.value = config.toCodecInfo()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun BluetoothCodecConfig.toCodecInfo(): BluetoothCodecInfo =
        BluetoothCodecInfo(
            codecName = bluetoothCodecName(codecType),
            sampleRateHz = bluetoothSampleRateHz(sampleRate),
            bitDepth = bluetoothBitDepth(bitsPerSample),
            bitrateKbps =
                if (codecType == SOURCE_CODEC_TYPE_LDAC) {
                    ldacBitrateKbps(codecSpecific1.toLong())
                } else {
                    null
                },
        )

    private companion object {
        const val TAG = "BluetoothCodecTracker"

        // BluetoothA2dp.ACTION_CODEC_CONFIG_CHANGED / the status extra, as literals: the
        // constants are API 33+ and this tracker is already gated on 33, but literals keep
        // the receiver filter readable on every API the class loads on.
        const val ACTION_CODEC_CONFIG_CHANGED = "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"
        const val EXTRA_CODEC_STATUS = "android.bluetooth.extra.CODEC_STATUS"
    }
}

// BluetoothCodecConfig source codec types (android.bluetooth.BluetoothCodecConfig).
internal const val SOURCE_CODEC_TYPE_SBC = 0
internal const val SOURCE_CODEC_TYPE_AAC = 1
internal const val SOURCE_CODEC_TYPE_APTX = 2
internal const val SOURCE_CODEC_TYPE_APTX_HD = 3
internal const val SOURCE_CODEC_TYPE_LDAC = 4
internal const val SOURCE_CODEC_TYPE_LC3 = 5
internal const val SOURCE_CODEC_TYPE_OPUS = 6

/** Display name for a `BluetoothCodecConfig` codec type. */
internal fun bluetoothCodecName(codecType: Int): String =
    when (codecType) {
        SOURCE_CODEC_TYPE_SBC -> "SBC"
        SOURCE_CODEC_TYPE_AAC -> "AAC"
        SOURCE_CODEC_TYPE_APTX -> "aptX"
        SOURCE_CODEC_TYPE_APTX_HD -> "aptX HD"
        SOURCE_CODEC_TYPE_LDAC -> "LDAC"
        SOURCE_CODEC_TYPE_LC3 -> "LC3"
        SOURCE_CODEC_TYPE_OPUS -> "Opus"
        else -> "Vendor codec ($codecType)"
    }

/**
 * Resolve a reported sample rate to Hz. The config reports either a plain rate or a
 * bitmask of the supported set (bit 0 = 44.1k … bit 5 = 192k); the mask is only trusted
 * when it decodes to exactly one of the standard rates.
 */
internal fun bluetoothSampleRateHz(reported: Int): Int? =
    when {
        reported in SAMPLE_RATES_HZ -> reported
        reported <= 0 || reported > 63 -> null
        (reported and (1 shl 5)) != 0 -> 192_000
        (reported and (1 shl 4)) != 0 -> 176_400
        (reported and (1 shl 3)) != 0 -> 96_000
        (reported and (1 shl 2)) != 0 -> 88_200
        (reported and (1 shl 1)) != 0 -> 48_000
        (reported and (1 shl 0)) != 0 -> 44_100
        else -> null
    }

/** Resolve a reported bits-per-sample to a bit depth; same plain-or-mask ambiguity as the rate. */
internal fun bluetoothBitDepth(reported: Int): Int? =
    when {
        reported in BIT_DEPTHS -> reported
        reported <= 0 || reported > 7 -> null
        (reported and (1 shl 2)) != 0 -> 32
        (reported and (1 shl 1)) != 0 -> 24
        (reported and (1 shl 0)) != 0 -> 16
        else -> null
    }

/**
 * Nominal LDAC bitrate for AOSP's quality-mode parameter (`codecSpecific1`):
 * 1000 = High Quality, 1001 = Standard, 1002 = Connection Priority, 1003 = ABR.
 * ABR has no fixed nominal rate, so it reports null rather than a guessed figure.
 */
internal fun ldacBitrateKbps(codecSpecific1: Long): Int? =
    when (codecSpecific1) {
        1000L -> 990
        1001L -> 660
        1002L -> 330
        else -> null
    }

private val SAMPLE_RATES_HZ = setOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)
private val BIT_DEPTHS = setOf(16, 24, 32)