package com.maxrave.simpmusic.ui.screen.other

import kotlin.test.Test
import kotlin.test.assertEquals

class AdminTrendTest {

    @Test
    fun barFractionScalesToMax() {
        assertEquals(0f, trendBarFraction(0, 100))
        assertEquals(0.5f, trendBarFraction(50, 100))
        assertEquals(1f, trendBarFraction(100, 100))
    }

    @Test
    fun barFractionClampsAndToleratesZeroMax() {
        assertEquals(1f, trendBarFraction(150, 100))
        assertEquals(0f, trendBarFraction(10, 0))
        assertEquals(0f, trendBarFraction(0, 0))
    }
}
