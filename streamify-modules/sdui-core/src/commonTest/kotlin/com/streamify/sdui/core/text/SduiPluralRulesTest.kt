/**
 * Tests for [SduiPluralRules]: the full CLDR cardinal rule table the module ships, pinned to
 * the implementation's (deliberately simplified) behavior — including the simplifications that
 * diverge from full CLDR, locale-tag reduction and negative-count handling.
 */
package com.streamify.sdui.core.text

import com.streamify.sdui.contract.SduiPluralCategory
import kotlin.test.Test
import kotlin.test.assertEquals

class SduiPluralRulesTest {

    @Test
    fun `en maps 1 to ONE and everything else to OTHER`() {
        assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("en", 1))
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("en", 0))
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("en", 2))
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("en", 100))
    }

    @Test
    fun `fr maps both 0 and 1 to ONE`() {
        assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("fr", 0))
        assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("fr", 1))
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("fr", 2))
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("fr", 100))
    }

    @Test
    fun `ru maps one few and many by the last two digits`() {
        for (count in listOf(1L, 21L, 101L)) {
            assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("ru", count), "ru $count")
        }
        for (count in listOf(2L, 4L, 22L)) {
            assertEquals(SduiPluralCategory.FEW, SduiPluralRules.category("ru", count), "ru $count")
        }
        for (count in listOf(5L, 10L, 11L, 12L, 14L, 100L)) {
            assertEquals(SduiPluralCategory.MANY, SduiPluralRules.category("ru", count), "ru $count")
        }
    }

    @Test
    fun `uk shares the ru rule table`() {
        assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("uk", 21))
        assertEquals(SduiPluralCategory.FEW, SduiPluralRules.category("uk", 3))
        assertEquals(SduiPluralCategory.MANY, SduiPluralRules.category("uk", 11))
    }

    @Test
    fun `pl table with the many simplification`() {
        assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("pl", 1))
        assertEquals(SduiPluralCategory.FEW, SduiPluralRules.category("pl", 2))
        assertEquals(SduiPluralCategory.FEW, SduiPluralRules.category("pl", 22))
        assertEquals(SduiPluralCategory.MANY, SduiPluralRules.category("pl", 5))
        assertEquals(SduiPluralCategory.MANY, SduiPluralRules.category("pl", 12))
        // module simplification: every count outside ONE/FEW lands in MANY (full CLDR would
        // return OTHER for 0 and friends)
        assertEquals(SduiPluralCategory.MANY, SduiPluralRules.category("pl", 0))
    }

    @Test
    fun `ar maps zero one two few many and other`() {
        assertEquals(SduiPluralCategory.ZERO, SduiPluralRules.category("ar", 0))
        assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("ar", 1))
        assertEquals(SduiPluralCategory.TWO, SduiPluralRules.category("ar", 2))
        assertEquals(SduiPluralCategory.FEW, SduiPluralRules.category("ar", 3))
        assertEquals(SduiPluralCategory.FEW, SduiPluralRules.category("ar", 10))
        assertEquals(SduiPluralCategory.MANY, SduiPluralRules.category("ar", 11))
        assertEquals(SduiPluralCategory.MANY, SduiPluralRules.category("ar", 99))
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("ar", 100))
        // 102 % 100 = 2: no FEW (3..10) and no MANY (11..99) rule matches, so OTHER
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("ar", 102))
        // pinned impl simplification: 101 lands in OTHER — full CLDR would treat i % 100 in
        // 1..2 as ONE
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("ar", 101))
    }

    @Test
    fun `es MANY applies to positive integral millions only`() {
        assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("es", 1))
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("es", 0))
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("es", 2))
        assertEquals(SduiPluralCategory.MANY, SduiPluralRules.category("es", 1_000_000))
        assertEquals(SduiPluralCategory.MANY, SduiPluralRules.category("es", 2_000_000))
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("es", 1_500_000))
    }

    @Test
    fun `he table per the simplified rules`() {
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("he", 0))
        assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("he", 1))
        assertEquals(SduiPluralCategory.TWO, SduiPluralRules.category("he", 2))
        assertEquals(SduiPluralCategory.MANY, SduiPluralRules.category("he", 3))
        assertEquals(SduiPluralCategory.MANY, SduiPluralRules.category("he", 10))
        // whole tens (but not 0) are MANY
        assertEquals(SduiPluralCategory.MANY, SduiPluralRules.category("he", 20))
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("he", 11))
    }

    @Test
    fun `east asian locales have no plural forms at all`() {
        for (locale in listOf("ja", "zh", "ko", "vi", "th")) {
            assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category(locale, 1), "$locale 1")
            assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category(locale, 0), "$locale 0")
            assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category(locale, 100), "$locale 100")
        }
    }

    @Test
    fun `en-like default covers european locales and unknown tags`() {
        for (locale in listOf("de", "it", "nl", "sv", "no", "pt", "el", "tr", "id", "xx")) {
            assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category(locale, 1), "$locale 1")
            assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category(locale, 2), "$locale 2")
        }
    }

    @Test
    fun `locale tags reduce to the primary subtag`() {
        assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("pt-BR", 1))
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("pt-BR", 2))
        // underscores separate subtags too
        assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("pt_BR", 1))
        // tags are lowercased before rule selection
        assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("EN", 1))
        assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("RU", 21))
        assertEquals(SduiPluralCategory.MANY, SduiPluralRules.category("RU", 11))
    }

    @Test
    fun `negative counts use the absolute value`() {
        assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("en", -1))
        assertEquals(SduiPluralCategory.FEW, SduiPluralRules.category("ru", -2))
        assertEquals(SduiPluralCategory.ONE, SduiPluralRules.category("ru", -21))
    }

    @Test
    fun `category is total and never throws, even for Long MIN VALUE`() {
        // Long.MIN_VALUE cannot be negated; it stays negative and degrades to the default rules
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("en", Long.MIN_VALUE))
        assertEquals(SduiPluralCategory.OTHER, SduiPluralRules.category("ja", Long.MIN_VALUE))
    }
}
