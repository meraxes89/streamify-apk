package com.streamify.wrapped

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class WrappedSeasonRetirementState(
    val schemaVersion: Int = 1,
    val retiredYears: Set<Int> = emptySet(),
)

/**
 * Pure seasonal visibility & retirement gate for Wrapped Home discovery and Analytics CTAs.
 *
 * - Home Card: Dec 3 – Dec 31 (local calendar date), retiring automatically on swipe-dismiss
 *   or when the user completes the Wrapped reel for that year.
 * - Analytics / Library CTA: Dec 3 – Jan 15 (showing the active or just-completed Wrapped year).
 */
object WrappedSeasonGate {
    fun isHomeCardInSeason(today: LocalDate): Boolean =
        today.month == Month.DECEMBER && today.day >= 3

    fun isHomeCardVisible(
        today: LocalDate,
        hasData: Boolean,
        retiredYears: Set<Int>,
    ): Boolean = isHomeCardInSeason(today) && hasData && today.year !in retiredYears

    fun isAnalyticsCtaVisible(today: LocalDate): Boolean =
        (today.month == Month.DECEMBER && today.day >= 3) ||
            (today.month == Month.JANUARY && today.day <= 15)

    fun targetWrappedYear(today: LocalDate): Int =
        if (today.month == Month.JANUARY && today.day <= 15) today.year - 1 else today.year
}

/**
 * Corruption-safe persistence for retired Wrapped Home years via [BrainSegmentWriter].
 */
class WrappedSeasonStore(
    private val segmentWriter: BrainSegmentWriter,
) {
    private val mutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    suspend fun readRetiredYears(): Set<Int> = mutex.withLock {
        val raw = segmentWriter.readSnapshot(SEGMENT) ?: return@withLock emptySet()
        val parsed = runCatching { json.decodeFromString(WrappedSeasonRetirementState.serializer(), raw) }.getOrNull()
        if (parsed == null || parsed.schemaVersion != 1) {
            segmentWriter.quarantineCorruptSnapshot(SEGMENT, raw)
            segmentWriter.clearSegment(SEGMENT)
            return@withLock emptySet()
        }
        parsed.retiredYears
    }

    suspend fun retireYear(year: Int) = mutex.withLock {
        val raw = segmentWriter.readSnapshot(SEGMENT)
        val existing = raw?.let {
            runCatching { json.decodeFromString(WrappedSeasonRetirementState.serializer(), it) }
                .getOrNull()
                ?.takeIf { s -> s.schemaVersion == 1 }
                ?.retiredYears
        } ?: emptySet()
        if (year !in existing) {
            val updated = WrappedSeasonRetirementState(retiredYears = existing + year)
            segmentWriter.writeSnapshot(SEGMENT, json.encodeToString(WrappedSeasonRetirementState.serializer(), updated))
        }
    }

    companion object {
        private const val SEGMENT = "wrapped-season-retired"
    }
}
