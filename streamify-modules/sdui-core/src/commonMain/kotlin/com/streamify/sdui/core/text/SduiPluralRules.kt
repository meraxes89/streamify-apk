/**
 * CLDR cardinal plural categories for integer counts. Simplified to the languages Streamify
 * ships; [category] is total (never throws) and integer-counts only.
 */
package com.streamify.sdui.core.text

import com.streamify.sdui.contract.SduiPluralCategory

/**
 * Cardinal plural selection for integer counts.
 *
 * Language handling (i = |count|; counts are expected non-negative — negative counts use |count|
 * with the usual caveat that Long.MIN_VALUE cannot be negated and degrades gracefully):
 * - `zh`, `ja`, `ko`, `vi`, `th`: always [SduiPluralCategory.OTHER] (no one-form).
 * - `en`, `de`, `nl`, `sv`, `no`, `it`, `pt`, `el`, `tr`, `id` and unknown locales (default):
 *   ONE when i == 1, else OTHER.
 * - `es`: ONE when i == 1; MANY for positive integral millions (count = 1e6, 2e6, ... — the
 *   CLDR es "many" class); else OTHER.
 * - `fr`: ONE when i in 0..1; else OTHER.
 * - `ru`, `uk`: ONE when i % 10 == 1 && i % 100 != 11; FEW when i % 10 in 2..4 and
 *   i % 100 not in 12..14; MANY when i % 10 == 0 or i % 10 in 5..9 or i % 100 in 11..14;
 *   else OTHER.
 * - `pl`: ONE when i == 1; FEW when i % 10 in 2..4 and i % 100 not in 12..14; every other
 *   integer count maps to MANY (module simplification — full CLDR would return OTHER for those).
 * - `ar`: ZERO when i == 0, ONE when i == 1, TWO when i == 2, FEW when i % 100 in 3..10,
 *   MANY when i % 100 in 11..99; else OTHER.
 * - `he`: ONE when i == 1, TWO when i == 2, MANY when i in 3..10 or (i % 10 == 0 and i != 0);
 *   else OTHER (simplification vs full CLDR, which scopes "many" to non-integers as well).
 */
object SduiPluralRules {

    /**
     * Cardinal plural category of [count] under [locale]. The locale's primary subtag (before
     * "-" or "_", lowercased) selects the rule set; unknown primary subtags use the en-like
     * default. Total: never throws for any input.
     */
    fun category(locale: String, count: Long): SduiPluralCategory {
        val language = locale.substringBefore('-').substringBefore('_').lowercase()
        // |count|; Long.MIN_VALUE cannot be negated and stays negative (documented simplification).
        val i = if (count < 0L) -count else count
        return when (language) {
            "zh", "ja", "ko", "vi", "th" -> SduiPluralCategory.OTHER

            "es" -> when {
                i == 1L -> SduiPluralCategory.ONE
                count > 0L && count % MILLION == 0L -> SduiPluralCategory.MANY
                else -> SduiPluralCategory.OTHER
            }

            "fr" -> if (i == 0L || i == 1L) SduiPluralCategory.ONE else SduiPluralCategory.OTHER

            "ru", "uk" -> when {
                i % 10L == 1L && i % 100L != 11L -> SduiPluralCategory.ONE
                i % 10L in 2L..4L && i % 100L !in 12L..14L -> SduiPluralCategory.FEW
                i % 10L == 0L || i % 10L in 5L..9L || i % 100L in 11L..14L -> SduiPluralCategory.MANY
                else -> SduiPluralCategory.OTHER
            }

            "pl" -> when {
                i == 1L -> SduiPluralCategory.ONE
                i % 10L in 2L..4L && i % 100L !in 12L..14L -> SduiPluralCategory.FEW
                else -> SduiPluralCategory.MANY
            }

            "ar" -> when {
                i == 0L -> SduiPluralCategory.ZERO
                i == 1L -> SduiPluralCategory.ONE
                i == 2L -> SduiPluralCategory.TWO
                i % 100L in 3L..10L -> SduiPluralCategory.FEW
                i % 100L in 11L..99L -> SduiPluralCategory.MANY
                else -> SduiPluralCategory.OTHER
            }

            "he" -> when {
                i == 1L -> SduiPluralCategory.ONE
                i == 2L -> SduiPluralCategory.TWO
                i in 3L..10L || (i % 10L == 0L && i != 0L) -> SduiPluralCategory.MANY
                else -> SduiPluralCategory.OTHER
            }

            // en, de, nl, sv, no, it, pt, el, tr, id and unknown locales: en-like default.
            else -> if (i == 1L) SduiPluralCategory.ONE else SduiPluralCategory.OTHER
        }
    }

    private const val MILLION: Long = 1_000_000L
}
