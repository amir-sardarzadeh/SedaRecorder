package com.seda.recorder.ui

import android.content.Context
import android.text.format.DateUtils
import com.seda.recorder.R
import java.util.Locale
import kotlin.math.roundToInt

/** 75 seconds as 1:15, or 01:15.0 with [tenths]. */
fun clock(seconds: Float, tenths: Boolean = false): String {
    val all = (seconds * 10).toLong().coerceAtLeast(0)
    val s = all / 10
    val start = if (s >= 3600) {
        "%d:%02d:%02d".format(Locale.ROOT, s / 3600, s / 60 % 60, s % 60)
    } else {
        (if (tenths) "%02d:%02d" else "%d:%02d").format(Locale.ROOT, s / 60, s % 60)
    }
    return if (tenths) "$start.${all % 10}" else start
}

fun hertz(value: Float): String = when {
    value >= 10_000 -> "${(value / 1000).roundToInt()}k"
    value >= 1000 -> "%.1f".format(Locale.ROOT, value / 1000).removeSuffix(".0") + "k"
    value < 100 && value % 1 > 0.05f -> "%.1f".format(Locale.ROOT, value).removeSuffix(".0")
    else -> value.roundToInt().toString()
}

fun kilohertz(rate: Int) = "%.1f".format(Locale.ROOT, rate / 1000f).removeSuffix(".0") + " kHz"

fun decibelText(value: Float) = (if (value > 0.04f) "+" else "") + "%.1f dB".format(Locale.ROOT, if (value in -0.05f..0.05f) 0f else value)

fun megabytes(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.1f GB".format(Locale.ROOT, bytes / 1e9)
    bytes >= 10_000_000 -> "${bytes / 1_000_000} MB"
    else -> "%.1f MB".format(Locale.ROOT, bytes / 1e6)
}

/** The time if it was today or yesterday, otherwise the day. */
fun shortDay(context: Context, time: Long): String {
    val recent = DateUtils.isToday(time) || DateUtils.isToday(time + DateUtils.DAY_IN_MILLIS)
    return DateUtils.formatDateTime(context, time, if (recent) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
}

fun timeLeft(context: Context, seconds: Float): String {
    val hours = (seconds / 3600).toInt()
    return if (hours >= 2) context.getString(R.string.left_hours, hours) else context.getString(R.string.left_minutes, (seconds / 60).toInt())
}
