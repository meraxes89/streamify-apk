package com.maxrave.simpmusic.ui.screen.player.content.applemusic

import com.maxrave.domain.data.entities.NewFormatEntity
import com.maxrave.domain.data.player.AUDIO_ENCODING_PCM_16BIT
import com.maxrave.domain.data.player.AUDIO_ENCODING_PCM_FLOAT
import com.maxrave.domain.data.player.AudioOutputKind
import com.maxrave.domain.data.player.AudioPipelineInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioPipelineModelTest {
    private val labels =
        PipelineLabels(
            trackInfo = "Track",
            decoder = "Decoder",
            resampler = "Resampler",
            dsp = "DSP",
            outputDevice = "Output",
            castOutput = "Cast Output",
            cast = "Cast",
            source = "Source",
            format = "Format",
            bitrate = "Bitrate",
            sampleRate = "Sample Rate",
            channels = "Channels",
            decoderName = "Decoder Name",
            inputCodec = "Input Codec",
            ioRate = "I/O Rate",
            type = "Type",
            quality = "Quality",
            pcmFormat = "PCM Format",
            loudnessNormalization = "Loudness",
            equalizer = "Equalizer",
            volumeBoost = "Volume Boost",
            eightD = "8D",
            echo = "Echo",
            reverb = "Reverb",
            buffers = "Buffers",
            bitExact = "Bit-exact",
            deviceName = "Device Name",
            route = "Route",
            audioTrack = "AudioTrack",
            systemMixer = "System Mixer",
            usbCapability = "USB Capability",
            bluetoothProfile = "Bluetooth Profile",
            codec = "Codec",
            codecSampleRate = "Codec Sample Rate",
            codecBitDepth = "Codec Bit Depth",
            codecBitrate = "Codec Bitrate",
            mono = "Mono",
            stereo = "Stereo",
            none = "None",
            passthrough = "Passthrough",
            resampled = "Resampled",
            off = "Off",
            active = "Active",
            flat = "Flat",
            system = "System",
            frames = "frames",
            systemManaged = "System Managed",
            unknown = "Unknown",
            remotePlayback = "Remote Playback",
            remoteBypass = "Bypassed",
        )

    private fun pipeline(
        inputRateHz: Int? = 44_100,
        trackRateHz: Int? = 48_000,
        routeKind: AudioOutputKind? = AudioOutputKind.BLUETOOTH,
        bluetoothCodecName: String? = "AAC",
        bluetoothProfile: String? = "A2DP",
    ) = AudioPipelineInfo(
        inputMimeType = "audio/mp4",
        inputContainerMimeType = "audio/mp4",
        inputCodecs = "mp4a.40.2",
        inputBitrateBps = 319_500,
        inputSampleRateHz = inputRateHz,
        inputChannelCount = 2,
        decoderName = "c2.android.aac.dec",
        audioTrackEncoding = AUDIO_ENCODING_PCM_FLOAT,
        dspPcmEncoding = AUDIO_ENCODING_PCM_FLOAT,
        audioTrackSampleRateHz = trackRateHz,
        audioTrackBufferSizeBytes = 192_000,
        deviceName = "Pixel Buds",
        routeKind = routeKind,
        deviceSampleRatesHz = listOf(48_000),
        deviceEncodings = listOf(AUDIO_ENCODING_PCM_FLOAT),
        systemMixerSampleRateHz = 48_000,
        bluetoothProfile = bluetoothProfile,
        bluetoothCodecName = bluetoothCodecName,
        bluetoothSampleRateHz = 44_100,
        bluetoothBitDepth = 24,
    )

    private fun format(loudnessDb: Float? = -7.0f) =
        NewFormatEntity(
            videoId = "vid",
            itag = 140,
            mimeType = "audio/mp4",
            codecs = "mp4a.40.2",
            bitrate = 128_000,
            sampleRate = 44_100,
            contentLength = null,
            loudnessDb = loudnessDb,
            lengthSeconds = 200,
            playbackTrackingVideostatsPlaybackUrl = null,
            playbackTrackingAtrUrl = null,
            playbackTrackingVideostatsWatchtimeUrl = null,
            cpn = null,
        )

    private fun inputs(
        pipeline: AudioPipelineInfo? = pipeline(),
        format: NewFormatEntity? = format(),
        extractSource: String? = "JioSaavn · 320 kbps AAC",
        activeQuality: com.maxrave.domain.repository.ActivePlaybackQuality? = null,
        isCasting: Boolean = false,
        normalizeEnabled: Boolean = false,
        equalizerEnabled: Boolean = false,
        equalizerIsSystem: Boolean = false,
        volumeBoostEnabled: Boolean = false,
        volumeBoostPercent: Int = 100,
        echoEnabled: Boolean = false,
        reverbEnabled: Boolean = false,
        eightDEnabled: Boolean = false,
        eightDAvailable: Boolean = true,
    ) = AudioPipelineInputs(
        pipeline = pipeline,
        format = format,
        extractSource = extractSource,
        activeQuality = activeQuality,
        isCasting = isCasting,
        castDeviceName = "Living Room TV",
        deviceDisplayName = pipeline?.deviceName,
        routeDisplayName = "Bluetooth",
        normalizeEnabled = normalizeEnabled,
        equalizerEnabled = equalizerEnabled,
        equalizerIsSystem = equalizerIsSystem,
        volumeBoostEnabled = volumeBoostEnabled,
        volumeBoostPercent = volumeBoostPercent,
        echoEnabled = echoEnabled,
        reverbEnabled = reverbEnabled,
        eightDEnabled = eightDEnabled,
        eightDAvailable = eightDAvailable,
    )

    private fun PipelineUiModel.row(
        stageTitle: String,
        label: String,
    ): String =
        stages
            .first { it.title == stageTitle }
            .rows
            .first { it.label == label }
            .value

    @Test
    fun rateTextFormatsKilohertzAndMegahertz() {
        assertEquals("44.1 kHz", rateText(44_100))
        assertEquals("48 kHz", rateText(48_000))
        assertEquals("96 kHz", rateText(96_000))
        assertEquals("192 kHz", rateText(192_000))
        assertEquals("22.1 kHz", rateText(22_050))
        assertEquals("1 MHz", rateText(1_000_000))
        assertEquals("2.8224 MHz", rateText(2_822_400))
        assertEquals("—", rateText(0))
    }

    @Test
    fun codecAndFormatLabelsFromMimeAndCodecs() {
        assertEquals("AAC", codecLabel("audio/mp4", "mp4a.40.2"))
        assertEquals("Opus", codecLabel("audio/webm", "opus"))
        assertEquals("AAC (M4A)", formatLabel("audio/mp4", "mp4a.40.2"))
        assertEquals("Opus (WebM)", formatLabel("audio/webm", "opus"))
        assertEquals("MP4", codecLabel("audio/mp4", null))
        assertNull(codecLabel(null, null))
        assertNull(formatLabel(null, null))
    }

    @Test
    fun summaryLabelJoinsBothSides() {
        assertEquals("AAC · 44.1 kHz → Float32 · 48 kHz", pipeline().summaryLabel())
        assertEquals(
            "Opus · 48 kHz",
            AudioPipelineInfo(inputMimeType = "audio/webm", inputCodecs = "opus", inputSampleRateHz = 48_000).summaryLabel(),
        )
        assertEquals(
            "PCM16 · 48 kHz",
            AudioPipelineInfo(audioTrackEncoding = AUDIO_ENCODING_PCM_16BIT, audioTrackSampleRateHz = 48_000).summaryLabel(),
        )
        assertNull(AudioPipelineInfo().summaryLabel())
    }

    @Test
    fun localModelBuildsFiveStagesFromPipelineFirst() {
        val model = buildPipelineModel(inputs(normalizeEnabled = true), labels)

        assertEquals(
            listOf("Track", "Decoder", "Resampler", "DSP", "Output"),
            model.stages.map { it.title },
        )
        assertEquals(
            listOf(
                PipelineStageIcon.TRACK,
                PipelineStageIcon.DECODER,
                PipelineStageIcon.RESAMPLER,
                PipelineStageIcon.DSP,
                PipelineStageIcon.OUTPUT,
            ),
            model.stages.map { it.icon },
        )
        // Pipeline facts win over the format row (320k pipeline bitrate, not the 128k entity).
        assertEquals("JioSaavn · 320 kbps AAC", model.row("Track", "Source"))
        assertEquals("AAC (M4A)", model.row("Track", "Format"))
        assertEquals("320 kbps", model.row("Track", "Bitrate"))
        assertEquals("44.1 kHz", model.row("Track", "Sample Rate"))
        assertEquals("Stereo", model.row("Track", "Channels"))

        assertEquals("c2.android.aac.dec", model.row("Decoder", "Decoder Name"))
        assertEquals("AAC", model.row("Decoder", "Input Codec"))

        assertEquals("44.1 kHz → 48 kHz", model.row("Resampler", "I/O Rate"))
        assertEquals("Resampled", model.row("Resampler", "Type"))
        assertEquals("Resampled", model.row("Resampler", "Quality"))

        assertEquals("Float32", model.row("DSP", "PCM Format"))
        assertEquals("+7.0 dB", model.row("DSP", "Loudness"))
        assertEquals("Flat", model.row("DSP", "Equalizer"))
        assertEquals("Off", model.row("DSP", "Volume Boost"))
        // Float stereo: 192000 bytes / (4 bytes × 2 ch) = 24000 frames = 500ms at 48kHz.
        assertEquals("500ms · 24000 frames", model.row("DSP", "Buffers"))

        assertEquals("Pixel Buds", model.row("Output", "Device Name"))
        assertEquals("Bluetooth", model.row("Output", "Route"))
        assertEquals("Float32 / 48 kHz", model.row("Output", "AudioTrack"))
        assertEquals("AudioFlinger 48 kHz", model.row("Output", "System Mixer"))
        assertEquals("A2DP", model.row("Output", "Bluetooth Profile"))
        assertEquals("AAC", model.row("Output", "Codec"))
        assertEquals("44.1 kHz", model.row("Output", "Codec Sample Rate"))
        assertEquals("24-bit", model.row("Output", "Codec Bit Depth"))
    }

    @Test
    fun elementarySampleMimeStillLabelsCodecAndContainer() {
        // ExoPlayer reports the elementary MIME (audio/mp4a-latm) once playback starts;
        // the container arrives separately and the codec must still read AAC.
        assertEquals("AAC", codecLabel("audio/mp4a-latm", null))
        assertEquals("Opus", codecLabel("audio/opus", null))
        val model =
            buildPipelineModel(
                inputs(
                    pipeline =
                        pipeline().copy(
                            inputMimeType = "audio/mp4a-latm",
                            inputCodecs = null,
                            inputContainerMimeType = "audio/mp4",
                        ),
                ),
                labels,
            )
        assertEquals("AAC (M4A)", model.row("Track", "Format"))
        assertEquals("AAC", model.row("Decoder", "Input Codec"))
    }

    @Test
    fun leAudioProfileIsNotLabeledA2dp() {
        val model =
            buildPipelineModel(
                inputs(pipeline = pipeline(bluetoothProfile = "LE Audio")),
                labels,
            )
        assertEquals("LE Audio", model.row("Output", "Bluetooth Profile"))
    }

    @Test
    fun dspPcmFormatReportsInternalEncodingNotTrack() {
        // Bridged phone playback: DSP runs Float32 internally, track opens PCM16.
        val model =
            buildPipelineModel(
                inputs(
                    pipeline =
                        pipeline().copy(
                            audioTrackEncoding = AUDIO_ENCODING_PCM_16BIT,
                            dspPcmEncoding = AUDIO_ENCODING_PCM_FLOAT,
                        ),
                ),
                labels,
            )
        assertEquals("Float32", model.row("DSP", "PCM Format"))
        assertEquals("PCM16 / 48 kHz", model.row("Output", "AudioTrack"))
    }

    @Test
    fun unknownBitrateShowsDashNotZero() {
        // ExoPlayer NO_VALUE (-1) from an unmeasured stream must not print "0 kbps" (#551),
        // and neither must a format row written with unknown bitrate.
        val fromPipeline =
            buildPipelineModel(
                inputs(pipeline = pipeline().copy(inputBitrateBps = -1)),
                labels,
            )
        assertEquals("—", fromPipeline.row("Track", "Bitrate"))

        val fromFormat =
            buildPipelineModel(
                inputs(pipeline = null, format = format().copy(bitrate = null)),
                labels,
            )
        assertEquals("—", fromFormat.row("Track", "Bitrate"))
    }

    @Test
    fun passthroughWhenRatesMatch() {
        val model = buildPipelineModel(inputs(pipeline = pipeline(inputRateHz = 48_000, trackRateHz = 48_000)), labels)
        assertEquals("None", model.row("Resampler", "Type"))
        assertEquals("Passthrough", model.row("Resampler", "Quality"))
        assertEquals("48 kHz → 48 kHz", model.row("Resampler", "I/O Rate"))
    }

    @Test
    fun missingPipelineFallsBackToFormatRowAndDashes() {
        val model = buildPipelineModel(inputs(pipeline = null, extractSource = null), labels)
        assertEquals("Unknown", model.row("Track", "Source"))
        assertEquals("128 kbps", model.row("Track", "Bitrate"))
        assertEquals("—", model.row("Track", "Channels"))
        assertEquals("—", model.row("Decoder", "Decoder Name"))
        assertEquals("44.1 kHz → —", model.row("Resampler", "I/O Rate"))
        assertEquals("—", model.row("Resampler", "Type"))
        assertEquals("—", model.row("DSP", "PCM Format"))
        assertEquals("—", model.row("DSP", "Buffers"))
    }

    @Test
    fun verdictPrecedenceFollowsChainOrder() {
        fun verdictKindOf(vararg overrides: Pair<String, Any>): PipelineVerdictUi.Kind {
            // Small local switch keeps each precedence step explicit without a data-class copy DSL.
            var current = inputs(pipeline = pipeline(inputRateHz = 48_000, trackRateHz = 48_000))
            return current.let { base ->
                var next = base
                for ((key, value) in overrides) {
                    next =
                        when (key) {
                            "normalize" -> next.copy(normalizeEnabled = value as Boolean)
                            "eq" -> next.copy(equalizerEnabled = value as Boolean)
                            "boostOn" -> next.copy(volumeBoostEnabled = value as Boolean)
                            "boostPct" -> next.copy(volumeBoostPercent = value as Int)
                            "echo" -> next.copy(echoEnabled = value as Boolean)
                            "reverb" -> next.copy(reverbEnabled = value as Boolean)
                            "eightd" -> next.copy(eightDEnabled = value as Boolean)
                            else -> next
                        }
                }
                buildPipelineModel(next, labels).verdict.kind
            }
        }

        // Clean baseline: matched rates, no DSP, but Bluetooth AAC still re-encodes.
        assertEquals(PipelineVerdictUi.Kind.BLUETOOTH_LOSSY, verdictKindOf())
        // Each cause beats every later one.
        assertEquals(
            PipelineVerdictUi.Kind.LOUDNESS,
            verdictKindOf("normalize" to true, "eq" to true, "echo" to true),
        )
        assertEquals(
            PipelineVerdictUi.Kind.EQUALIZER,
            verdictKindOf("eq" to true, "boostOn" to true, "boostPct" to 200, "eightd" to true),
        )
        assertEquals(
            PipelineVerdictUi.Kind.VOLUME_BOOST,
            verdictKindOf("boostOn" to true, "boostPct" to 200, "echo" to true),
        )
        // Boost at exactly 100% is unity gain: not a cause.
        assertEquals(
            PipelineVerdictUi.Kind.BLUETOOTH_LOSSY,
            verdictKindOf("boostOn" to true, "boostPct" to 100),
        )
        assertEquals(PipelineVerdictUi.Kind.ECHO, verdictKindOf("echo" to true, "reverb" to true))
        assertEquals(PipelineVerdictUi.Kind.REVERB, verdictKindOf("reverb" to true, "eightd" to true))
        assertEquals(PipelineVerdictUi.Kind.EIGHT_D, verdictKindOf("eightd" to true))
    }

    @Test
    fun verdictResampleAndCleanBranches() {
        val resampled = buildPipelineModel(inputs(), labels)
        assertEquals(PipelineVerdictUi.Kind.RESAMPLED, resampled.verdict.kind)
        assertEquals("44.1 kHz → 48 kHz", resampled.verdict.detail)

        val wired =
            buildPipelineModel(
                inputs(pipeline = pipeline(inputRateHz = 48_000, trackRateHz = 48_000, routeKind = AudioOutputKind.WIRED)),
                labels,
            )
        assertEquals(PipelineVerdictUi.Kind.CLEAN, wired.verdict.kind)

        // aptX Lossless is bit-exact over A2DP: not a lossy re-encode.
        val lossless =
            buildPipelineModel(
                inputs(
                    pipeline =
                        pipeline(
                            inputRateHz = 48_000,
                            trackRateHz = 48_000,
                            bluetoothCodecName = "aptX Lossless",
                        ),
                ),
                labels,
            )
        assertEquals(PipelineVerdictUi.Kind.CLEAN, lossless.verdict.kind)
    }

    @Test
    fun loudnessGainNeedsNormalizationAndFigure() {
        val off = buildPipelineModel(inputs(), labels)
        assertEquals("Off", off.row("DSP", "Loudness"))

        val onWithoutFigure = buildPipelineModel(inputs(normalizeEnabled = true, format = format(loudnessDb = null)), labels)
        assertEquals("—", onWithoutFigure.row("DSP", "Loudness"))

        val positiveFigure = buildPipelineModel(inputs(normalizeEnabled = true, format = format(loudnessDb = 3.0f)), labels)
        assertEquals("-3.0 dB", positiveFigure.row("DSP", "Loudness"))

        // A figure that rounds to zero must not render a signed negative zero.
        val roundsToZero = buildPipelineModel(inputs(normalizeEnabled = true, format = format(loudnessDb = 0.02f)), labels)
        assertEquals("0.0 dB", roundsToZero.row("DSP", "Loudness"))
    }

    @Test
    fun castModelCollapsesLocalChain() {
        val model = buildPipelineModel(inputs(isCasting = true), labels)
        assertEquals(listOf("Track", "Cast Output"), model.stages.map { it.title })
        assertEquals(PipelineStageIcon.CAST, model.stages[1].icon)
        assertEquals(PipelineVerdictUi.Kind.CAST_REMOTE, model.verdict.kind)
        assertEquals("Living Room TV", model.row("Cast Output", "Device Name"))
        assertEquals("Cast", model.row("Cast Output", "Route"))
        assertEquals("Bypassed", model.row("Cast Output", "Remote Playback"))
        // Track facts still describe what the receiver is playing.
        assertEquals("AAC (M4A)", model.row("Track", "Format"))
    }

    @Test
    fun bluetoothRowsDegradeToSystemManaged() {
        val model =
            buildPipelineModel(
                inputs(
                    pipeline =
                        pipeline(bluetoothCodecName = null).copy(
                            bluetoothSampleRateHz = null,
                            bluetoothBitDepth = null,
                        ),
                ),
                labels,
            )
        assertEquals("System Managed", model.row("Output", "Codec"))
        val output = model.stages.first { it.title == "Output" }
        assertTrue(output.rows.none { it.label == "Codec Sample Rate" })
        assertTrue(output.rows.none { it.label == "Codec Bit Depth" })
    }

    @Test
    fun usbCapabilityRowSummarizesAdvertisedFormats() {
        val model =
            buildPipelineModel(
                inputs(
                    pipeline =
                        pipeline(routeKind = AudioOutputKind.USB).copy(
                            deviceSampleRatesHz = listOf(96_000, 44_100, 48_000),
                            deviceEncodings = listOf(AUDIO_ENCODING_PCM_FLOAT, AUDIO_ENCODING_PCM_16BIT),
                        ),
                ),
                labels,
            )
        assertEquals("Float32 · PCM16 · 44.1 kHz, 48 kHz, 96 kHz", model.row("Output", "USB Capability"))
    }

    @Test
    fun equalizerAndEightDRowValuesReflectSwitches() {
        val systemEq = buildPipelineModel(inputs(equalizerEnabled = true, equalizerIsSystem = true), labels)
        assertEquals("System", systemEq.row("DSP", "Equalizer"))

        val builtinEq = buildPipelineModel(inputs(equalizerEnabled = true), labels)
        assertEquals("Active", builtinEq.row("DSP", "Equalizer"))

        val eightDUnavailable =
            buildPipelineModel(inputs(eightDEnabled = true, eightDAvailable = false), labels)
        assertEquals("Off", eightDUnavailable.row("DSP", "8D"))
    }

    @Test
    fun activeQualityRowShowsLiveProvenanceBesideCatalogRow() {
        // ADR-028: after an aborted swap the catalog row says JioSaavn 320k
        // while the engine honestly reports YouTube 128k — both rows exist so
        // the disagreement is visible at a glance.
        val aborted =
            buildPipelineModel(
                inputs(
                    activeQuality =
                        com.maxrave.domain.repository.ActivePlaybackQuality(
                            playbackEpoch = 1L,
                            mediaId = "vid",
                            source = com.maxrave.domain.repository.ActiveAudioSource.YOUTUBE,
                            phase = com.maxrave.domain.repository.QualityUpgradePhase.IDLE,
                            verifiedBitrateBps = 128_000,
                        ),
                ),
                labels,
            )
        assertEquals("YouTube · 128 kbps", aborted.row("Track", "Playing now"))
        assertEquals("JioSaavn · 320 kbps AAC", aborted.row("Track", "Source"))

        val upgraded =
            buildPipelineModel(
                inputs(
                    activeQuality =
                        com.maxrave.domain.repository.ActivePlaybackQuality(
                            playbackEpoch = 1L,
                            mediaId = "vid",
                            source = com.maxrave.domain.repository.ActiveAudioSource.SAAVN,
                            phase = com.maxrave.domain.repository.QualityUpgradePhase.LIVE_UPGRADED,
                            verifiedBitrateBps = 320_000,
                        ),
                ),
                labels,
            )
        assertEquals("JioSaavn · 320 kbps", upgraded.row("Track", "Playing now"))

        // No live quality published: the row is absent entirely.
        val none = buildPipelineModel(inputs(), labels)
        assertTrue(
            none.stages.first { it.title == "Track" }.rows.none { it.label == "Playing now" },
        )
    }

    // ── #619 additions: sample-rate/bit-depth/spatial combinations & fallbacks ──

    @Test
    fun ioRateTextCoversBothHalvesAndEachHalfMissing() {
        // Both halves known: "44.1 kHz → 48 kHz".
        val both = buildPipelineModel(inputs(), labels)
        assertEquals("44.1 kHz → 48 kHz", both.row("Resampler", "I/O Rate"))

        // Input rate unknown (the pipeline reported none AND the catalog
        // format row has no rate): the input side is the dash.
        val noInput =
            buildPipelineModel(
                inputs(
                    pipeline = pipeline(inputRateHz = null),
                    format = format().copy(sampleRate = null),
                ),
                labels,
            )
        assertEquals("— → 48 kHz", noInput.row("Resampler", "I/O Rate"))
        // Type/quality fall back to the dash too (nothing to compare).
        assertEquals("—", noInput.row("Resampler", "Type"))
        assertEquals("—", noInput.row("Resampler", "Quality"))

        // Track rate unknown: the output side is the dash.
        val noOutput =
            buildPipelineModel(inputs(pipeline = pipeline(trackRateHz = null)), labels)
        assertEquals("44.1 kHz → —", noOutput.row("Resampler", "I/O Rate"))
        assertEquals("—", noOutput.row("Resampler", "Quality"))

        // Both unknown: a single dash, never "null → null".
        val neither =
            buildPipelineModel(
                inputs(
                    pipeline = pipeline(inputRateHz = null, trackRateHz = null),
                    format = format().copy(sampleRate = null),
                ),
                labels,
            )
        assertEquals("—", neither.row("Resampler", "I/O Rate"))
    }

    @Test
    fun resampleVerdictNamesTheRatesWhenResampled() {
        // Non-passthrough 44.1→48 with no DSP switches: verdict names the
        // resample and carries the I/O rates as detail.
        val model = buildPipelineModel(inputs(), labels)
        assertEquals(PipelineVerdictUi.Kind.RESAMPLED, model.verdict.kind)
        assertEquals("44.1 kHz → 48 kHz", model.verdict.detail)
        // The Resampler quality row says Resampled (not Passthrough).
        assertEquals("Resampled", model.row("Resampler", "Quality"))

        // Passthrough (rates equal): the resample verdict disappears, the
        // row says Passthrough, and the aptX-style lossless Bluetooth route
        // leaves the verdict CLEAN — no stage altered the samples in-app.
        val passthrough =
            buildPipelineModel(
                inputs(
                    pipeline =
                        pipeline(
                            inputRateHz = 48_000,
                            trackRateHz = 48_000,
                            bluetoothCodecName = "aptX Lossless",
                        ),
                ),
                labels,
            )
        assertEquals(PipelineVerdictUi.Kind.CLEAN, passthrough.verdict.kind)
        assertEquals("Passthrough", passthrough.row("Resampler", "Quality"))
        assertEquals("None", passthrough.row("Resampler", "Type"))
    }

    @Test
    fun dspPcmEncodingFallsBackToTrackEncodingThenDash() {
        // DSP encoding absent: the AudioTrack encoding answers the row.
        val trackOnly =
            buildPipelineModel(
                inputs(
                    pipeline =
                        pipeline().copy(
                            dspPcmEncoding = null,
                            audioTrackEncoding = AUDIO_ENCODING_PCM_16BIT,
                        ),
                ),
                labels,
            )
        assertEquals("PCM16", trackOnly.row("DSP", "PCM Format"))

        // Both absent: the dash, never a fabricated format.
        val neitherKnown =
            buildPipelineModel(
                inputs(
                    pipeline =
                        pipeline().copy(
                            dspPcmEncoding = null,
                            audioTrackEncoding = null,
                        ),
                ),
                labels,
            )
        assertEquals("—", neitherKnown.row("DSP", "PCM Format"))
    }

    @Test
    fun oddSampleRateValuesFormatWithoutInventedUnits() {
        // 22_050 Hz rounds up through the +50 tenths path to "22.1 kHz"
        // (the reference dialog's own convention), and the equal-rate case
        // exercises the integer-kHz branch.
        val odd =
            buildPipelineModel(
                inputs(pipeline = pipeline(inputRateHz = 22_050, trackRateHz = 48_000)),
                labels,
            )
        assertEquals("22.1 kHz → 48 kHz", odd.row("Resampler", "I/O Rate"))
        // Non-positive rates render the dash, not a fabricated value.
        val bogus = buildPipelineModel(inputs(pipeline = pipeline(inputRateHz = 0, trackRateHz = 48_000)), labels)
        assertEquals("— → 48 kHz", bogus.row("Resampler", "I/O Rate"))
    }

    @Test
    fun spatialModesReportAvailableAndOffWhenUnavailableOrDisabled() {
        // Enabled and available: Active.
        val on = buildPipelineModel(inputs(eightDEnabled = true, eightDAvailable = true), labels)
        assertEquals("Active", on.row("DSP", "8D"))

        // Enabled but the output cannot do it: Off — the row never claims
        // an effect the route cannot deliver.
        val incapable = buildPipelineModel(inputs(eightDEnabled = true, eightDAvailable = false), labels)
        assertEquals("Off", incapable.row("DSP", "8D"))

        // Available but disabled: Off — capability alone is not a state.
        val idle = buildPipelineModel(inputs(eightDEnabled = false, eightDAvailable = true), labels)
        assertEquals("Off", idle.row("DSP", "8D"))
    }

    @Test
    fun bitDepthRowFormatsAndBitrateOnlyWhenPresent() {
        val full = buildPipelineModel(inputs(), labels)
        assertEquals("24-bit", full.row("Output", "Codec Bit Depth"))
        // The default helper carries no measured codec bitrate, so the row
        // must be absent rather than "0 kbps" — the same rule the track
        // bitrate row follows (#551).
        val output = full.stages.first { it.title == "Output" }
        assertTrue(
            output.rows.none { it.label == "Codec Bitrate" },
            "the codec bitrate row must not exist when unmeasured",
        )
        // With a measured rate the row appears next to the depth.
        val measured =
            buildPipelineModel(
                inputs(pipeline = pipeline().copy(bluetoothBitrateKbps = 990)),
                labels,
            )
        assertEquals("990 kbps", measured.row("Output", "Codec Bitrate"))
    }

    @Test
    fun missingPipelineFallsBackToFormatFactsOnTheTrackStageOnly() {
        // No pipeline at all: the track stage still renders the catalog
        // facts (format, bitrate, sample rate) from the format row, and
        // every local stage after it degrades to dashes. Channels fall
        // back to the dash too — the channel count is a pipeline fact.
        val model = buildPipelineModel(inputs(pipeline = null), labels)
        assertEquals("AAC (M4A)", model.row("Track", "Format"))
        assertEquals("128 kbps", model.row("Track", "Bitrate"))
        assertEquals("44.1 kHz", model.row("Track", "Sample Rate"))
        assertEquals("—", model.row("Track", "Channels"))
        assertEquals("—", model.row("Decoder", "Decoder Name"))
        assertEquals("—", model.row("DSP", "PCM Format"))
        assertEquals("—", model.row("Output", "AudioTrack"))
        // No chain, no verdict claims: the samples' fate is unknown, which
        // the builder words as CLEAN — the strictest honest claim.
        assertEquals(PipelineVerdictUi.Kind.CLEAN, model.verdict.kind)
    }
}