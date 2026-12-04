package com.streamify.sdui

import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

actual fun sduiCurrentEpochMs(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
