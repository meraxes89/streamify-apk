package com.streamify.notifications

/**
 * Returns the local calendar epoch day (days since 1970-01-01 in the device's local timezone)
 * so daily notification caps reset at local midnight rather than UTC midnight.
 */
expect fun localEpochDay(nowEpochMs: Long): Long

/**
 * Returns the local hour of day (0..23) in the device's local timezone.
 */
expect fun localHourOfDay(nowEpochMs: Long): Int
