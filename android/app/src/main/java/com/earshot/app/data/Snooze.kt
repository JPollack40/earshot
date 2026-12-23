package com.earshot.app.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * Snooze: a New Episode leaves the list and comes back on the morning you chose. The web player uses the
 * same rule (web/src/snooze.ts), checked by shared/test-vectors/snooze.json.
 */
object Snooze {
    /** The hour (local time) a snoozed episode comes back. */
    const val HOUR = 6

    data class Choice(val label: String, val days: Int)

    /** The choices on [today]: two that fall on the same day are offered once. */
    fun choices(today: DayOfWeek): List<Choice> {
        fun daysTo(d: DayOfWeek) = (d.value - today.value + 7) % 7
        val out = mutableListOf(Choice("Tomorrow", 1))
        val saturday = daysTo(DayOfWeek.SATURDAY)
        if (saturday > 1) out += Choice("Saturday", saturday)
        val monday = daysTo(DayOfWeek.MONDAY).let { if (it == 0) 7 else it }
        if (monday > 1) out += Choice("Next week (Monday)", monday)
        return out
    }

    fun choices(now: Long, zone: ZoneId = ZoneId.systemDefault()): List<Choice> =
        choices(Instant.ofEpochMilli(now).atZone(zone).dayOfWeek)

    /** [days] days after [now]'s date, at [HOUR] local time. */
    fun until(now: Long, days: Int, zone: ZoneId = ZoneId.systemDefault()): Long =
        Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(days.toLong())
            .atTime(LocalTime.of(HOUR, 0)).atZone(zone).toInstant().toEpochMilli()
}
