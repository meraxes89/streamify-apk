package com.maxrave.media3.video

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import com.maxrave.domain.mediaservice.version.DeviceVideoCapabilities
import com.maxrave.domain.mediaservice.version.VideoCodec
import com.maxrave.domain.mediaservice.version.classifyVideoCodec

/**
 * Scans `MediaCodecList(REGULAR_CODECS)` once per process and caches the highest
 * hardware-accelerated height supported for each [VideoCodec] family.
 *
 * Explicitly rejects software decoders (`isSoftwareOnly` / `!isHardwareAccelerated` on API 29+,
 * and `c2.android.*` / `OMX.google.*` prefixes on all API levels) so mid-tier ARM devices avoid
 * software-decoded 4K AV1/VP9 stalls.
 */
object DeviceVideoCapabilitiesScanner {
    @Volatile
    private var cached: DeviceVideoCapabilities? = null

    fun get(): DeviceVideoCapabilities =
        cached ?: synchronized(this) {
            cached ?: scanInternal().also { cached = it }
        }

    private fun scanInternal(): DeviceVideoCapabilities {
        val maxHeights = HashMap<VideoCodec, Int>()
        runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (info in list.codecInfos) {
                if (info.isEncoder) continue
                if (!isHardwareDecoder(info)) continue
                for (type in info.supportedTypes) {
                    val codec = codecFromMimeType(type)
                    if (codec == VideoCodec.UNKNOWN) continue
                    val videoCaps = runCatching { info.getCapabilitiesForType(type).videoCapabilities }.getOrNull() ?: continue
                    val maxHeight = videoCaps.supportedHeights.upper
                    val previous = maxHeights[codec] ?: 0
                    if (maxHeight > previous) {
                        maxHeights[codec] = maxHeight
                    }
                }
            }
        }
        return if (maxHeights.isEmpty()) {
            DeviceVideoCapabilities()
        } else {
            DeviceVideoCapabilities(maxHardwareHeightByCodec = maxHeights)
        }
    }

    private fun isHardwareDecoder(info: MediaCodecInfo): Boolean {
        val lowerName = info.name.lowercase()
        if (lowerName.startsWith("c2.android.") || lowerName.startsWith("omx.google.")) {
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return info.isHardwareAccelerated && !info.isSoftwareOnly
        }
        return true
    }

    private fun codecFromMimeType(mimeType: String): VideoCodec =
        when (mimeType.lowercase()) {
            "video/avc" -> VideoCodec.H264
            "video/x-vnd.on2.vp9" -> VideoCodec.VP9
            "video/av01" -> VideoCodec.AV1
            else -> classifyVideoCodec(mimeType)
        }
}