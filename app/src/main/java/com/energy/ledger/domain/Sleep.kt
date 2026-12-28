package com.energy.ledger.domain

import com.energy.ledger.domain.SignalKind.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class Rest(
    val start: Long, val end: Long, val minutes: Int, val wakes: Int, val awakeMinutes: Int,
    val confidence: Double, val nap: Boolean = false, val bedAt: Long = start
)

object SleepEngine {
    private const val DAY = 1440
    internal const val MIN_SLEEP = 150 * MINUTE_MS
    private const val MIN_ACTIVE = 2 * MINUTE_MS
    private const val MAX_AWAKE = 15 * MINUTE_MS
    private const val MIN_RESLEEP = 45 * MINUTE_MS

    /** Screen-off is an optional boundary. A notification by itself never confirms waking. */
    private class Activity(val start: Long) {
        var end = start
        var engagedAt: Long? = null
        var off = false
        var assisted = false
        var charging = false
        var used = false
        val sustained get() = engagedAt?.let { end - it >= MIN_ACTIVE } == true
    }

    private fun activityIntervals(events: List<Signal>, now: Long): List<Activity> {
        val ordered = events.filter { it.at <= now }.sortedWith(compareBy<Signal> { it.at }.thenBy { it.kind == OFF })
        val unplugged = ordered.filter { it.kind == POWER_OFF }.map { it.at }
        val alarms = ordered.filter { it.kind == ALARM }.map { it.at }
        fun nearby(times: List<Long>, at: Long, before: Int, after: Int): Boolean {
            val index = times.binarySearch(at - before * MINUTE_MS)
            val first = if (index >= 0) index else -index - 1
            return first in times.indices && times[first] <= at + after * MINUTE_MS
        }

        val intervals = mutableListOf<Activity>()
        var charging = false
        for ((at, kind) in ordered) {
            val prior = intervals.lastOrNull()
            when (kind) {
                POWER_ON -> {
                    charging = true
                    if (prior != null && at - prior.end <= 10 * MINUTE_MS) prior.charging = true
                    continue
                }
                POWER_OFF -> { charging = false; continue }
                ALARM, STOP -> continue
                MOTION -> if (!nearby(unplugged, at, 5, 5)) continue
                OFF, LOCK, SHUTDOWN -> {
                    if (prior?.off == true) continue
                    // Even if the process started while the phone was idle, a real OFF supplies
                    // a left boundary. Don't count a distant OFF as proof of sustained activity.
                    val block = if (prior == null || at - prior.end >= MIN_RESLEEP)
                        Activity(at).also { intervals += it } else prior
                    block.end = at
                    block.used = prior?.used == true
                    block.off = true
                    block.charging = charging
                    continue
                }
                ON, UNLOCK, RESUME, PAUSE, INTERACTION -> Unit
            }
            // Bursts with no explicit lock end at the last interaction, never at the query time.
            val block = if (prior == null || prior.off || at - prior.end >= 20 * MINUTE_MS)
                Activity(at).also { intervals += it } else prior
            block.used = true
            block.end = at
            block.charging = charging
            if (kind != ON && block.engagedAt == null) {
                block.engagedAt = at
                block.assisted = nearby(unplugged, at, 5, 5) || nearby(alarms, at, 15, 1)
            }
        }
        return intervals
    }

    fun infer(
        events: List<Signal>, now: Long, windowStart: Int = 1200, windowEnd: Int = 840,
        buffer: Int = 0, naps: Boolean = false, zone: ZoneId = ZoneId.systemDefault()
    ): List<Rest> {
        require(windowStart in 0 until DAY && windowEnd in 0 until DAY && buffer in 0..60)
        val activity = activityIntervals(events, now)
        val nights = mutableMapOf<LocalDate, Rest>()
        val siestas = mutableListOf<Rest>()
        fun local(at: Long) = Instant.ofEpochMilli(at).atZone(zone)
        fun minute(at: Long) = local(at).toLocalTime().toSecondOfDay() / 60
        val windowLength = (windowEnd - windowStart).mod(DAY).takeIf { it > 0 } ?: DAY

        for (i in 0 until activity.lastIndex) {
            val before = activity[i]
            val bed = before.end
            val next = activity[i + 1]
            val firstGap = next.start - bed
            val clock = minute(bed)
            val date = local(bed).toLocalDate()
            if (naps && before.off && before.used && next.used && firstGap in 20 * MINUTE_MS..120 * MINUTE_MS &&
                clock >= 720 && minute(next.start) <= 990 && local(next.start).toLocalDate() == date) {
                siestas += Rest(bed, next.start, (firstGap / MINUTE_MS).toInt(), 0, 0, 0.65, nap = true)
            }

            // Use local calendar boundaries even when a shift or a clock change straddles midnight.
            // The ledger's day cutoff has no role in deciding whether a gap is a night.
            if ((clock - windowStart).mod(DAY) >= windowLength || firstGap <= buffer * MINUTE_MS) continue
            val night = if (clock < windowStart) date.minusDays(1) else date
            val windowClose = night.atStartOfDay().plusMinutes((windowStart + windowLength).toLong())
                .atZone(zone).toInstant().toEpochMilli()
            val until = windowClose.coerceAtMost(now)
            var wakeIndex = i + 1
            var awake = 0L
            while (wakeIndex < activity.lastIndex) {
                val flash = activity[wakeIndex]
                val resume = activity[wakeIndex + 1]
                if (resume.start > until || flash.end - flash.start > MAX_AWAKE ||
                    resume.start - flash.end < MIN_RESLEEP || !flash.used) break
                awake += flash.end - flash.start
                wakeIndex++
            }
            val wake = activity[wakeIndex]
            if (wake.start > until || (!wake.sustained && !wake.assisted)) continue
            // A brief, explicitly closed check may still be followed by a longer quiet gap.
            if (wakeIndex == activity.lastIndex && wake.off && wake.end - wake.start <= MAX_AWAKE &&
                now > wake.end && now < windowClose) continue
            if (wake.start - bed - awake < MIN_SLEEP) continue
            val onset = bed + buffer * MINUTE_MS
            val minutes = ((wake.start - onset - awake) / MINUTE_MS).toInt()
            if (minutes !in 1..DAY || minutes <= (nights[night]?.minutes ?: 0)) continue
            var confidence = 0.64
            if (before.off) confidence += 0.06
            if (before.charging) confidence += 0.10
            if (wake.assisted) confidence += 0.10
            if (wake.sustained) confidence += 0.05
            nights[night] = Rest(onset, wake.start, minutes, wakeIndex - i - 1,
                (awake / MINUTE_MS).toInt(), confidence.coerceIn(0.0, 1.0), bedAt = bed)
        }

        val daytime = siestas.filter { nap ->
            nights.values.none { nap.start < it.end && nap.end > it.start }
        }
        return (nights.values + daytime).sortedBy { it.start }
    }
}
