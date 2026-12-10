package com.maxrave.simpmusic.viewModel

import kotlin.test.Test
import kotlin.test.assertEquals

class JioSaavnToggleActionTest {
    @Test
    fun reEnablingAfterOffAsksFirst() {
        assertEquals(JioSaavnToggleAction.ShowWarning, jioSaavnToggleAction(current = false, requested = true))
    }

    @Test
    fun disablingAppliesImmediately() {
        assertEquals(JioSaavnToggleAction.SetOff, jioSaavnToggleAction(current = true, requested = false))
        assertEquals(JioSaavnToggleAction.SetOff, jioSaavnToggleAction(current = false, requested = false))
    }

    @Test
    fun alreadyOnStaysOnWithoutWarning() {
        assertEquals(JioSaavnToggleAction.SetOn, jioSaavnToggleAction(current = true, requested = true))
    }
}
