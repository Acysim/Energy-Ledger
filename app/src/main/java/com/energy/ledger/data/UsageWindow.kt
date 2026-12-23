package com.energy.ledger.data

import com.energy.ledger.domain.*
import java.time.Instant
import java.time.ZoneId

/** [from, until) matches UsageStatsManager. Sleep and screen history never share a cursor. */
internal data class EventWindow(val from: Long, val until: Long)
internal data class UsageWindows(val screen: EventWindow?, val sleep: EventWindow?)

internal fun usageWindows(now: Long, cutoff: Int, prefs: CollectionPrefs,
                         zone: ZoneId = ZoneId.systemDefault()): UsageWindows {
    val local = Instant.ofEpochMilli(now).atZone(zone).toLocalDateTime()
    val day = EnergyEngine.logicalDate(local, cutoff)
    fun at(days: Long, minutes: Int) = day.plusDays(days).atStartOfDay().plusMinutes(minutes.toLong())
        .atZone(zone).toInstant().toEpochMilli()
    val screen = if (prefs.screen) EventWindow(at(0, cutoff), now) else null
    val sleep = if (!prefs.sleep) null else {
        val start = if (prefs.custom) prefs.start else 1200
        val end = if (prefs.custom) prefs.end else 840
        val from = at(if (start >= end) -1 else 0, start)
        val until = at(0, end)
        // Optional siestas can end at 16:30. Only extend the read when explicitly enabled.
        if (prefs.naps) EventWindow(minOf(from, at(0, 720)), minOf(now, maxOf(until, at(0, 990))))
        else EventWindow(from, minOf(now, until))
    }
    return UsageWindows(screen, sleep)
}

/** Retain only this window. Re-read a short overlap for late OEM events, never append duplicates. */
internal class EventCursor {
    private var previous: EventWindow? = null
    private var signals = emptyList<Signal>()

    fun clear() { previous = null; signals = emptyList() }

    fun read(window: EventWindow?, query: (Long, Long) -> List<Signal>): List<Signal> {
        if (window == null || window.from >= window.until) {
            clear()
            return emptyList()
        }
        if (window == previous) return signals
        val prior = previous?.takeIf { it.from == window.from && it.until <= window.until }
        val start = if (prior == null) window.from else maxOf(window.from, prior.until - 2 * MINUTE_MS)
        val recent = query(start, window.until)
        // Some ROMs return an empty page transiently. Do not erase a previously closed visit.
        val prefix = if (prior == null) emptyList() else signals.takeWhile { it.at < start }
        val overlap = if (prior == null) emptyList() else signals.drop(prefix.size)
        signals = prefix + (overlap + recent).distinct().sortedBy { it.at }
        previous = window
        return signals
    }
}

/** The same reference groups fragmented visits for display, edits and the posting threshold. */
internal fun displayVisits(date: String, intervals: List<Span>): List<ScreenVisit> {
    val elapsed = mutableMapOf<String, Long>()
    for (span in intervals) {
        elapsed[span.pkg] = elapsed.getOrDefault(span.pkg, 0L) + (span.end - span.start)
    }
    val last = mutableMapOf<String, ScreenVisit>()
    return intervals.mapNotNull { span ->
        if (elapsed.getValue(span.pkg) < MINUTE_MS) return@mapNotNull null
        val previous = last[span.pkg]
        val key = if (previous != null && span.start - previous.endedAt <= 3 * MINUTE_MS)
            previous.refKey else SyncPolicy.key(span)
        ScreenVisit(date, span.pkg, span.start, span.end, key).also { last[span.pkg] = it }
    }
}
