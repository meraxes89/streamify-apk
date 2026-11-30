package com.streamify.notifications

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitHour
import platform.Foundation.NSDate
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localTimeZone
import platform.Foundation.secondsFromGMTForDate

actual fun localEpochDay(nowEpochMs: Long): Long {
    val date = NSDate.dateWithTimeIntervalSince1970(nowEpochMs / 1000.0)
    val offsetMs = NSTimeZone.localTimeZone.secondsFromGMTForDate(date) * 1000L
    val localMs = nowEpochMs + offsetMs
    return if (localMs >= 0L) localMs / 86_400_000L else ((localMs - 86_399_999L) / 86_400_000L)
}

actual fun localHourOfDay(nowEpochMs: Long): Int {
    val date = NSDate.dateWithTimeIntervalSince1970(nowEpochMs / 1000.0)
    return NSCalendar.currentCalendar.component(NSCalendarUnitHour, fromDate = date).toInt()
}
