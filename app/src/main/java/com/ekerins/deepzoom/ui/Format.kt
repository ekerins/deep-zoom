package com.ekerins.deepzoom.ui

import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

fun formatBytes(b: Long): String = when {
    b < 0 -> "?"
    b < 1024 -> "$b B"
    b < 1024L * 1024 -> "%.0f KB".format(b / 1024.0)
    b < 1024L * 1024 * 1024 -> "%.1f MB".format(b / 1048576.0)
    else -> "%.2f GB".format(b / 1073741824.0)
}

fun formatDuration(ms: Long): String {
    val s = (ms / 1000.0).roundToLong()
    return when {
        s < 1 -> "under a second"
        s < 60 -> "$s s"
        s < 3600 -> "${s / 60} min ${s % 60} s"
        else -> "${s / 3600} h ${(s % 3600) / 60} min"
    }
}

fun formatPixels(w: Int, h: Int): String {
    val mp = w.toLong() * h / 1e6
    val mpText = when {
        mp >= 1000 -> "%.2f GP".format(mp / 1000)
        mp >= 10 -> "%.0f MP".format(mp)
        else -> "%.1f MP".format(mp)
    }
    return "%,d × %,d · %s".format(Locale.UK, w, h, mpText)
}

fun formatDate(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))
