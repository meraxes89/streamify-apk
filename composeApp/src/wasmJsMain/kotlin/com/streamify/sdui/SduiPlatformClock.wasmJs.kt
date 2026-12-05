package com.streamify.sdui

import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
actual fun sduiCurrentEpochMs(): Long = Clock.System.now().toEpochMilliseconds()
