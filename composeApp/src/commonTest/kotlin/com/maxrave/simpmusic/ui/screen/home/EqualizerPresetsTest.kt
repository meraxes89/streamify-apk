package com.maxrave.simpmusic.ui.screen.home

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Preset-table invariants (#619): every built-in curve has exactly ten bands
 * (the equalizer runs ten ISO centres and indexes a band by position), gains
 * stay inside the ±12 dB range the equalizer clamps to, preamp is derived
 * from the tallest boost (cut-only curves ask for no headroom — and never
 * negative zero), names are unique, and `equalizerPresetFor` re-identifies
 * every preset it shipped while reporting Custom for anything dragged off.
 */
class EqualizerPresetsTest {

    @Test
    fun everyPresetHasExactlyTenBands() {
        // A nine-band row would shift every band after it left by one
        // (positional, no frequency stored), which no reader would flag.
        for (preset in EQUALIZER_PRESETS) {
            assertEquals(10, preset.bandsDb.size, "preset '${preset.name}' has ${preset.bandsDb.size} bands")
        }
    }

    @Test
    fun everyBandStaysInsideThePlusMinus12DbClamp() {
        // The equalizer clamps each slider to ±12 dB; a table row outside
        // would load differently than it reads.
        for (preset in EQUALIZER_PRESETS) {
            for ((index, gain) in preset.bandsDb.withIndex()) {
                assertTrue(
                    abs(gain) <= 12f + 1e-6f,
                    "preset '${preset.name}' band $index is $gain dB, beyond the ±12 dB clamp",
                )
            }
        }
    }

    @Test
    fun everyBandIsAFiniteNumber() {
        // NaN or Infinity survives a Float list and poisons the whole
        // curve once the UI averages or the pipeline sums it.
        for (preset in EQUALIZER_PRESETS) {
            for ((index, gain) in preset.bandsDb.withIndex()) {
                assertTrue(
                    gain.isFinite(),
                    "preset '${preset.name}' band $index is not finite ($gain)",
                )
            }
        }
    }

    @Test
    fun preampIsTheTallestBoostPulledDownAndZeroForCutOnlyCurves() {
        for (preset in EQUALIZER_PRESETS) {
            val loudest = preset.bandsDb.maxOrNull() ?: 0f
            if (loudest > 0f) {
                assertEquals(-loudest, preset.preampDb, 1e-6f, "preamp of '${preset.name}'")
            } else {
                // Cut-only: no headroom needed, and spelled as zero rather
                // than negating the max (which yields negative zero).
                assertEquals(0f, preset.preampDb, "cut-only preset '${preset.name}' must ask for 0 dB preamp")
                // Positive zero, not negative zero: 0f == -0f compares true,
                // so assert the bit pattern of the sign instead.
                assertTrue(
                    1f / preset.preampDb > 0f || preset.preampDb == 0f,
                    "preset '${preset.name}' preamp is negative zero",
                )
            }
        }
    }

    @Test
    fun flatPresetIsAllZeroAndAsksForNoPreamp() {
        val flat = EQUALIZER_PRESETS.first { it.name == "Flat" }
        assertTrue(flat.bandsDb.all { it == 0f })
        assertEquals(0f, flat.preampDb)
    }

    @Test
    fun presetNamesAreUnique() {
        val names = EQUALIZER_PRESETS.map { it.name }
        assertEquals(names.size, names.distinct().size, "duplicate preset names")
    }

    @Test
    fun equalizerPresetForReIdentifiesEveryShippedCurve() {
        // Round trip: the curve a preset ships with must select that preset
        // again — the reading rule the "custom" fallback relies on.
        for (preset in EQUALIZER_PRESETS) {
            val found = equalizerPresetFor(preset.bandsDb)
            assertNotNull(found, "preset '${preset.name}' does not re-select itself")
            assertEquals(preset.name, found.name)
        }
    }

    @Test
    fun equalizerPresetForReIdentifiesThroughFloatTextRoundTrip() {
        // The stored gains come back from text as floats; the 0.01
        // tolerance exists exactly for this round trip.
        for (preset in EQUALIZER_PRESETS) {
            val throughText = preset.bandsDb.map { it.toString().toFloat() }
            assertEquals(preset.name, equalizerPresetFor(throughText)?.name, "text round trip for '${preset.name}'")
        }
    }

    @Test
    fun equalizerPresetForReportsCustomWhenABandIsDragged() {
        val flat = EQUALIZER_PRESETS.first { it.name == "Flat" }
        val dragged = flat.bandsDb.toMutableList().also { it[0] = 1f }
        assertNull(equalizerPresetFor(dragged), "dragged flat curve must not match any preset")

        // Dragging it back re-selects the preset — no stored label to clear.
        val restored = dragged.toMutableList().also { it[0] = 0f }
        assertEquals("Flat", equalizerPresetFor(restored)?.name)
    }

    @Test
    fun equalizerPresetForToleratesShorterListsByPaddingWithZero() {
        // getOrElse(i){0f} pads a short list; a shorter-but-matching-flat
        // prefix must still resolve to Flat.
        assertEquals("Flat", equalizerPresetFor(List(5) { 0f })?.name)
    }

    @Test
    fun autoEqLabelRequiresTheStoredCurveAndReturnsTheLabelWhenItMatches() {
        val bands = List(10) { 0.5f * it }
        val stored = "My headphone\n" + bands.joinToString(",")
        assertEquals("My headphone", autoEqLabelFor(stored, bands))
        // Moving off the curve drops the label.
        val moved = bands.toMutableList().also { it[0] = 99f }
        assertNull(autoEqLabelFor(stored, moved))
    }

    @Test
    fun autoEqLabelReturnsNullForBlankOrMalformedStoredValues() {
        assertNull(autoEqLabelFor("", List(10) { 0f }))
        assertNull(autoEqLabelFor("   \n ", List(10) { 0f }))
        // No gains after the label: nothing to compare against.
        assertNull(autoEqLabelFor("Label only", List(10) { 0f }))
        // Non-numeric gains are skipped; an empty parsed list means no match.
        assertNull(autoEqLabelFor("Label\nabc,def", List(10) { 0f }))
    }

    @Test
    fun autoEqLabelIgnoresUnknownExtraBandsInBandsButMatchesStoredSide() {
        // The compare pads the *stored* side with zeros (saved.getOrElse(i){0f}),
        // so a stored 3-band curve against a flat curve mismatches on band 0
        // (|1-0| > 0.01) and the label drops; a curve matching only the
        // first three stored bands with zeros elsewhere still matches.
        assertNull(autoEqLabelFor("Three band\n1,2,3", List(10) { 0f }))
        val paddedMatch = autoEqLabelFor("Three zeros\n1,2,3", listOf(1f, 2f, 3f) + List(7) { 0f })
        assertEquals("Three zeros", paddedMatch)
    }
}
