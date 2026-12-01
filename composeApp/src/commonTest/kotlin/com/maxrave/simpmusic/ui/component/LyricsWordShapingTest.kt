package com.maxrave.simpmusic.ui.component

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LyricsWordShapingTest {
    @Test
    fun devanagariWordsRequireWholeWordShaping() {
        assertTrue("हिन्दी".needsWholeWordShaping())
        assertTrue("मात्रा".needsWholeWordShaping())
        assertTrue("नमस्ते".needsWholeWordShaping())
        assertTrue("तुम".needsWholeWordShaping())
        assertTrue("मन".needsWholeWordShaping())
    }

    @Test
    fun otherIndicComplexAndCombiningMarkWordsRequireWholeWordShaping() {
        assertTrue("বাংলা".needsWholeWordShaping())
        assertTrue("தமிழ்".needsWholeWordShaping())
        assertTrue("สวัสดี".needsWholeWordShaping())
        assertTrue("e\u0301".needsWholeWordShaping())
        assertTrue("👨\u200D👩\u200D👧".needsWholeWordShaping())
    }

    @Test
    fun plainLatinWordsKeepPerCharacterKaraokePath() {
        assertFalse("".needsWholeWordShaping())
        assertFalse("hello".needsWholeWordShaping())
        assertFalse("don't".needsWholeWordShaping())
        assertFalse("café".needsWholeWordShaping())
        assertFalse("2026!".needsWholeWordShaping())
    }
}
