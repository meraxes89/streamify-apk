package com.streamify.notifications

import java.util.Calendar
import java.util.TimeZone

actual fun localEpochDay(nowEpochMs: Long): Long {
    val offsetMs = TimeZone.getDefault().getOffset(nowEpochMs).toLong()
    return Math.floorDiv(nowEpochMs + offsetMs, 86_400_000L)
}

actual fun localHourOfDay(nowEpochMs: Long): Int {
    val cal = Calendar.getInstance().apply { timeInMillis = nowEpochMs }
    return cal.get(Calendar.HOUR_OF_DAY)
}
