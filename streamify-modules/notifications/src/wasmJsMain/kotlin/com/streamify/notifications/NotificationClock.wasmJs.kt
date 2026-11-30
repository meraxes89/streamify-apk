package com.streamify.notifications

actual fun localEpochDay(nowEpochMs: Long): Long = nowEpochMs / 86_400_000L

actual fun localHourOfDay(nowEpochMs: Long): Int = ((nowEpochMs / 3_600_000L) % 24L).toInt().coerceIn(0, 23)
