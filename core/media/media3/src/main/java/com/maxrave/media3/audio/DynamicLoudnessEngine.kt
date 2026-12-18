package com.maxrave.media3.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure-Kotlin, zero-allocation Float32 4-stage dynamic loudness maximizer &
 * zero-overshoot 5 ms lookahead true-peak brickwall limiter.
 *
 * Stages:
 *  0. Per-sample 25 ms dB gain smoother + bit-transparent warm bypass at 100%.
 *  1. 30 Hz 2nd-order Butterworth sub-sonic excursion HPF.
 *  2. 220 Hz LR4 2-band split-band stereo-linked soft-knee compressor.
 *  3. 5 ms lookahead true-peak limiter (-1.0 dBFS) with Catmull-Rom ISP + O(1) monotonic deque + FIR smoother.
 *  4. 1-LSB TPDF dither (for PCM16 output) & denormal/NaN sanitization.
 */
class DynamicLoudnessEngine {
    @Volatile
    var targetBoostRatio: Float = 1.0f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(1.0f, 3.0f) else 1.0f
        }

    var sampleRate: Int = 48_000
        private set
    var channelCount: Int = 2
        private set
    var lookaheadFrames: Int = 240
        private set

    private var currentDriveDb: Float = 0.0f
    private var alphaRamp: Float = 0.0f
    private var alphaLowAtk: Float = 0.0f
    private var alphaLowRel: Float = 0.0f
    private var alphaMidAtk: Float = 0.0f
    private var alphaMidFastRel: Float = 0.0f
    private var alphaMidSlowRel: Float = 0.0f
    private var alphaLimRel: Float = 0.0f

    private var lowEnv: Float = 0.0f
    private var midFastEnv: Float = 0.0f
    private var midSlowEnv: Float = 0.0f
    private var limEnvGain: Float = 1.0f

    // Stage 1: 30 Hz HPF coefficients & per-channel states (2 states per channel)
    private var hpfB0 = 1f; private var hpfB1 = 0f; private var hpfB2 = 0f
    private var hpfA1 = 0f; private var hpfA2 = 0f
    private var hpfZ1 = FloatArray(0)
    private var hpfZ2 = FloatArray(0)

    // Stage 2: 220 Hz LR4 (2 cascaded Butterworth LPFs + 2 cascaded Butterworth HPFs per channel)
    private var xoLpfB0 = 0f; private var xoLpfB1 = 0f; private var xoLpfB2 = 0f
    private var xoHpfB0 = 1f; private var xoHpfB1 = 0f; private var xoHpfB2 = 0f
    private var xoA1 = 0f; private var xoA2 = 0f
    private var xoLpf1Z1 = FloatArray(0); private var xoLpf1Z2 = FloatArray(0)
    private var xoLpf2Z1 = FloatArray(0); private var xoLpf2Z2 = FloatArray(0)
    private var xoHpf1Z1 = FloatArray(0); private var xoHpf1Z2 = FloatArray(0)
    private var xoHpf2Z1 = FloatArray(0); private var xoHpf2Z2 = FloatArray(0)

    // Stage 3: Lookahead delay ring, Catmull-Rom 4-tap history, monotonic deque, FIR gain smoother
    private var delayRing = FloatArray(0)
    private var delayWritePos: Int = 0
    private var ispHist0 = FloatArray(0)
    private var ispHist1 = FloatArray(0)
    private var ispHist2 = FloatArray(0)

    private var dequeIdx = IntArray(0)
    private var dequeVal = FloatArray(0)
    private var dequeHead: Int = 0
    private var dequeTail: Int = 0
    private var dequeSize: Int = 0
    private var frameCounter: Long = 0L
    private var dequeLongIdx = LongArray(0)

    private var firRing = FloatArray(0)
    private var firIdx: Int = 0
    private var firSum: Double = 0.0
    private var invL: Double = 1.0

    // Scratch per-frame channel buffers (zero heap allocation in process)
    private var scratchIn = FloatArray(0)
    private var scratchLow = FloatArray(0)
    private var scratchMid = FloatArray(0)
    private var scratchMixed = FloatArray(0)

    private var rngState: Int = 0x12345678

    init {
        configure(48_000, 2)
    }

    fun configure(sampleRateHz: Int, channels: Int) {
        val sr = sampleRateHz.coerceAtLeast(8_000)
        val ch = channels.coerceAtLeast(1)
        val newL = ceil(0.005 * sr).toInt().coerceAtLeast(1)
        val needsAlloc = newL != lookaheadFrames || ch != channelCount || delayRing.isEmpty()

        sampleRate = sr
        channelCount = ch
        lookaheadFrames = newL
        invL = 1.0 / newL.toDouble()

        val fs = sr.toFloat()
        alphaRamp = 1f - exp(-1f / (0.025f * fs))
        alphaLowAtk = 1f - exp(-1f / (0.012f * fs))
        alphaLowRel = 1f - exp(-1f / (0.120f * fs))
        alphaMidAtk = 1f - exp(-1f / (0.008f * fs))
        alphaMidFastRel = 1f - exp(-1f / (0.050f * fs))
        alphaMidSlowRel = 1f - exp(-1f / (0.220f * fs))
        alphaLimRel = 1f - exp(-1f / (0.085f * fs))

        computeBiquadCoeffs(sr.toDouble())

        if (needsAlloc) {
            hpfZ1 = FloatArray(ch); hpfZ2 = FloatArray(ch)
            xoLpf1Z1 = FloatArray(ch); xoLpf1Z2 = FloatArray(ch)
            xoLpf2Z1 = FloatArray(ch); xoLpf2Z2 = FloatArray(ch)
            xoHpf1Z1 = FloatArray(ch); xoHpf1Z2 = FloatArray(ch)
            xoHpf2Z1 = FloatArray(ch); xoHpf2Z2 = FloatArray(ch)

            delayRing = FloatArray(newL * ch)
            ispHist0 = FloatArray(ch)
            ispHist1 = FloatArray(ch)
            ispHist2 = FloatArray(ch)

            val dqCap = newL + 2
            dequeIdx = IntArray(dqCap)
            dequeLongIdx = LongArray(dqCap)
            dequeVal = FloatArray(dqCap)

            firRing = FloatArray(newL)
            scratchIn = FloatArray(ch)
            scratchLow = FloatArray(ch)
            scratchMid = FloatArray(ch)
            scratchMixed = FloatArray(ch)
        }
        resetState(snapDrive = true)
    }

    fun resetState(snapDrive: Boolean = true) {
        hpfZ1.fill(0f); hpfZ2.fill(0f)
        xoLpf1Z1.fill(0f); xoLpf1Z2.fill(0f)
        xoLpf2Z1.fill(0f); xoLpf2Z2.fill(0f)
        xoHpf1Z1.fill(0f); xoHpf1Z2.fill(0f)
        xoHpf2Z1.fill(0f); xoHpf2Z2.fill(0f)
        delayRing.fill(0f)
        delayWritePos = 0
        ispHist0.fill(0f); ispHist1.fill(0f); ispHist2.fill(0f)
        dequeHead = 0; dequeTail = 0; dequeSize = 0
        frameCounter = 0L
        lowEnv = 0f; midFastEnv = 0f; midSlowEnv = 0f
        limEnvGain = 1.0f
        firRing.fill(1.0f)
        firIdx = 0
        firSum = lookaheadFrames.toDouble()
        if (snapDrive) {
            currentDriveDb = targetDriveDb()
        }
    }

    private fun targetDriveDb(): Float {
        val r = targetBoostRatio.coerceIn(1.0f, 3.0f)
        return if (r <= 1.0005f) 0.0f else (20.0 * log10(r.toDouble())).toFloat()
    }

    private fun computeBiquadCoeffs(fs: Double) {
        val q = 0.7071067811865476
        // 30 Hz Butterworth HPF
        val w0Hpf = 2.0 * PI * 30.0 / fs
        val cosHpf = cos(w0Hpf)
        val alphaHpf = sin(w0Hpf) / (2.0 * q)
        val a0Hpf = 1.0 + alphaHpf
        hpfB0 = ((1.0 + cosHpf) * 0.5 / a0Hpf).toFloat()
        hpfB1 = (-(1.0 + cosHpf) / a0Hpf).toFloat()
        hpfB2 = hpfB0
        hpfA1 = (-2.0 * cosHpf / a0Hpf).toFloat()
        hpfA2 = ((1.0 - alphaHpf) / a0Hpf).toFloat()

        // 220 Hz LR4 crossover (2nd-order Butterworth LPF & HPF)
        val w0Xo = 2.0 * PI * 220.0 / fs
        val cosXo = cos(w0Xo)
        val alphaXo = sin(w0Xo) / (2.0 * q)
        val a0Xo = 1.0 + alphaXo
        xoLpfB0 = ((1.0 - cosXo) * 0.5 / a0Xo).toFloat()
        xoLpfB1 = ((1.0 - cosXo) / a0Xo).toFloat()
        xoLpfB2 = xoLpfB0
        xoHpfB0 = ((1.0 + cosXo) * 0.5 / a0Xo).toFloat()
        xoHpfB1 = (-(1.0 + cosXo) / a0Xo).toFloat()
        xoHpfB2 = xoHpfB0
        xoA1 = (-2.0 * cosXo / a0Xo).toFloat()
        xoA2 = ((1.0 - alphaXo) / a0Xo).toFloat()
    }

    fun processFloatInterleaved(
        input: FloatArray,
        output: FloatArray,
        frameCount: Int,
    ) {
        val ch = channelCount
        val l = lookaheadFrames
        val targetDb = targetDriveDb()
        val dqCap = dequeVal.size

        for (f in 0 until frameCount) {
            currentDriveDb += alphaRamp * (targetDb - currentDriveDb)
            val wetBlend = if (currentDriveDb < 0.005f && targetDb < 0.005f) {
                0.0f
            } else {
                (currentDriveDb / 0.1f).coerceIn(0.0f, 1.0f)
            }

            val base = f * ch
            var lowPeak = 0.0f
            var midPeak = 0.0f
            for (c in 0 until ch) {
                val raw = input[base + c]
                val x = if (raw.isFinite()) raw else 0.0f
                scratchIn[c] = x
                if (wetBlend > 0.0f) {
                    // Stage 1: 30 Hz HPF
                    val h = biquad(x, hpfB0, hpfB1, hpfB2, hpfA1, hpfA2, hpfZ1, hpfZ2, c)
                    // Stage 2: 220 Hz LR4 split
                    val l1 = biquad(h, xoLpfB0, xoLpfB1, xoLpfB2, xoA1, xoA2, xoLpf1Z1, xoLpf1Z2, c)
                    val low = biquad(l1, xoLpfB0, xoLpfB1, xoLpfB2, xoA1, xoA2, xoLpf2Z1, xoLpf2Z2, c)
                    val h1 = biquad(h, xoHpfB0, xoHpfB1, xoHpfB2, xoA1, xoA2, xoHpf1Z1, xoHpf1Z2, c)
                    val mid = biquad(h1, xoHpfB0, xoHpfB1, xoHpfB2, xoA1, xoA2, xoHpf2Z1, xoHpf2Z2, c)
                    scratchLow[c] = low
                    scratchMid[c] = mid
                    val al = abs(low)
                    if (al > lowPeak) lowPeak = al
                    val am = abs(mid)
                    if (am > midPeak) midPeak = am
                }
            }

            if (wetBlend > 0.0f) {
                lowEnv += (if (lowPeak > lowEnv) alphaLowAtk else alphaLowRel) * (lowPeak - lowEnv)
                midFastEnv += (if (midPeak > midFastEnv) alphaMidAtk else alphaMidFastRel) * (midPeak - midFastEnv)
                midSlowEnv += (if (midPeak > midSlowEnv) alphaMidAtk else alphaMidSlowRel) * (midPeak - midSlowEnv)
                val midEnv = max(midFastEnv, midSlowEnv)

                val lowGain = softKneeBandGain(lowEnv, 0.60f * currentDriveDb, -12.0f, 4.0f, 6.0f)
                val midGain = softKneeBandGain(midEnv, 1.00f * currentDriveDb, -14.0f, 3.5f, 6.0f)

                for (c in 0 until ch) {
                    val wet = scratchLow[c] * lowGain + scratchMid[c] * midGain
                    val dry = scratchIn[c]
                    scratchMixed[c] = dry + wetBlend * (wet - dry)
                }
            } else {
                for (c in 0 until ch) {
                    scratchMixed[c] = scratchIn[c]
                }
            }

            // Stage 3: 4-tap Catmull-Rom ISP + O(1) monotonic deque lookahead true-peak limiter
            var framePeak = 0.0f
            for (c in 0 until ch) {
                val x3 = scratchMixed[c]
                val x0 = ispHist0[c]
                val x1 = ispHist1[c]
                val x2 = ispHist2[c]
                ispHist0[c] = x1
                ispHist1[c] = x2
                ispHist2[c] = x3
                val isp = (-0.0625f * x0 + 0.5625f * x1 + 0.5625f * x2 - 0.0625f * x3)
                val p = max(abs(x3), abs(isp))
                if (p > framePeak) framePeak = p
            }

            // Push (frameCounter, framePeak) into monotonic decreasing deque
            while (dequeSize > 0) {
                val backIdx = (dequeTail - 1 + dqCap) % dqCap
                if (dequeVal[backIdx] <= framePeak) {
                    dequeTail = backIdx
                    dequeSize--
                } else {
                    break
                }
            }
            dequeLongIdx[dequeTail] = frameCounter
            dequeVal[dequeTail] = framePeak
            dequeTail = (dequeTail + 1) % dqCap
            dequeSize++

            val minValidFrame = frameCounter - (l - 1).toLong()
            while (dequeSize > 0 && dequeLongIdx[dequeHead] < minValidFrame) {
                dequeHead = (dequeHead + 1) % dqCap
                dequeSize--
            }
            val windowPeak = if (dequeSize > 0) dequeVal[dequeHead] else 0.0f

            val rawGain = if (windowPeak > CEILING) CEILING / windowPeak else 1.0f
            limEnvGain = if (rawGain < limEnvGain) {
                rawGain
            } else {
                limEnvGain + alphaLimRel * (rawGain - limEnvGain)
            }

            // L-sample FIR moving-average smoother with Double accumulator & periodic resync
            firSum += limEnvGain.toDouble() - firRing[firIdx].toDouble()
            firRing[firIdx] = limEnvGain
            firIdx = (firIdx + 1) % l
            if ((frameCounter and 65_535L) == 0L && frameCounter > 0L) {
                var exact = 0.0
                for (k in 0 until l) exact += firRing[k].toDouble()
                firSum = exact
            }
            val finalGain = (firSum * invL).toFloat().coerceIn(0.0f, 1.0f)

            // Read delayed sample (L - 1 frames ago) and write current sample into ring
            val readPos = (delayWritePos + 1) % l
            val writeBase = delayWritePos * ch
            val readBase = readPos * ch
            val outGain = if (wetBlend == 0.0f) 1.0f else finalGain
            for (c in 0 until ch) {
                val curr = scratchMixed[c]
                val delayed = if (l == 1) curr else delayRing[readBase + c]
                delayRing[writeBase + c] = curr
                output[base + c] = delayed * outGain
            }
            delayWritePos = readPos
            frameCounter++
        }
    }

    fun nextTpdfDither(): Float {
        val r1 = (xorshift32() ushr 16) / 65536.0f
        val r2 = (xorshift32() ushr 16) / 65536.0f
        return (r1 - r2) * (1.0f / 32768.0f)
    }

    private fun xorshift32(): Int {
        var x = rngState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        rngState = x
        return x
    }

    private fun softKneeBandGain(
        env: Float,
        driveDb: Float,
        thresholdDb: Float,
        ratio: Float,
        kneeDb: Float,
    ): Float {
        val inputDb = if (env > 1e-6f) (20.0 * log10(env.toDouble())).toFloat() else -120.0f
        val drivenDb = inputDb + driveDb
        val diff = drivenDb - thresholdDb
        val outDb = when {
            2.0f * diff < -kneeDb -> drivenDb
            2.0f * abs(diff) <= kneeDb -> {
                val d = diff + kneeDb * 0.5f
                drivenDb + (1.0f / ratio - 1.0f) * (d * d) / (2.0f * kneeDb)
            }
            else -> thresholdDb + diff / ratio
        }
        val totalGainDb = driveDb + (outDb - drivenDb)
        return 10.0.pow((totalGainDb / 20.0f).toDouble()).toFloat()
    }

    private fun biquad(
        x: Float,
        b0: Float,
        b1: Float,
        b2: Float,
        a1: Float,
        a2: Float,
        z1Arr: FloatArray,
        z2Arr: FloatArray,
        c: Int,
    ): Float {
        val y = b0 * x + z1Arr[c]
        var nz1 = b1 * x - a1 * y + z2Arr[c]
        var nz2 = b2 * x - a2 * y
        if (abs(nz1) < 1e-20f) nz1 = 0.0f
        if (abs(nz2) < 1e-20f) nz2 = 0.0f
        z1Arr[c] = nz1
        z2Arr[c] = nz2
        return y
    }

    companion object {
        const val CEILING = 0.89125f // -1.0 dBFS
    }
}
