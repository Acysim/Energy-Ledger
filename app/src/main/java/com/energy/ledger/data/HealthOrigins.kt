package com.energy.ledger.data

import java.time.LocalDate
import kotlin.math.roundToLong

internal class PreferredHealthOrigin(val app: String, val mixed: Boolean, private val raw: Long) {
    // Health Connect can filter by writing app, but not by device inside that app.
    fun resolve(aggregate: Long?): Long = if (mixed || app.isBlank()) raw else aggregate ?: raw
}

/** Each page is reduced immediately. The accumulator holds no raw pulse samples or device IDs. */
internal class DailyOrigins {
    private class Totals(var sum: Double = 0.0, var count: Int = 0)
    private val sources = mutableMapOf<String, MutableMap<HealthOriginTier, Totals>>()

    fun add(app: String, tier: HealthOriginTier, value: Double) {
        if (!value.isFinite()) return
        val group = sources.getOrPut(app) { mutableMapOf() }.getOrPut(tier) { Totals() }
        group.sum += value
        group.count++
    }

    // Use one writing app: the same watch can be mirrored by more than one provider.
    fun preferred(steps: Boolean): PreferredHealthOrigin? {
        val best = sources.values.flatMap { it.keys }.filter { it.isWatchPreferred }.maxByOrNull { it.priority }
            ?: return null
        val app = sources.keys.filter { best in sources.getValue(it) }
            .sortedWith(compareByDescending<String> {
                val value = sources.getValue(it).getValue(best)
                if (steps) value.sum else value.count.toDouble()
            }.thenBy { it }).first()
        val tiers = sources.getValue(app)
        val total = tiers.getValue(best)
        val raw = if (steps) total.sum else total.sum / total.count
        return PreferredHealthOrigin(app, tiers.size > 1, raw.roundToLong())
    }

    fun hrv(watchFirst: Boolean): Double? {
        val values = sources.values.flatMap { it.entries }
        val watches = values.filter { it.key.isWatchPreferred }
        val chosen = if (watchFirst && watches.isNotEmpty()) watches else values
        if (chosen.isEmpty()) return null
        return chosen.sumOf { it.value.sum } / chosen.sumOf { it.value.count }
    }
}

internal class WindowOrigins(private val window: HealthWindow) {
    private val days = mutableMapOf<LocalDate, DailyOrigins>()

    fun point(at: Long, app: String, tier: HealthOriginTier, value: Double) {
        if (at !in window.since until window.now) return
        days.getOrPut(window.day(at)) { DailyOrigins() }.add(app, tier, value)
    }

    /** Split cross-cutoff steps proportionally only for the same-app fallback. Normally HC aggregates. */
    fun steps(start: Long, end: Long, app: String, tier: HealthOriginTier, count: Long) {
        if (end <= start || count < 0L) return
        var at = maxOf(start, window.since)
        val stop = minOf(end, window.now)
        fun through(t: Long) = (count.toDouble() * (t - start) / (end - start)).roundToLong()
        while (at < stop) {
            val date = window.day(at)
            val next = minOf(stop, window.boundary(date.plusDays(1)))
            if (next <= at) break
            days.getOrPut(date) { DailyOrigins() }.add(app, tier, (through(next) - through(at)).toDouble())
            at = next
        }
    }

    fun preferred(steps: Boolean) = days.mapNotNull { (day, totals) ->
        totals.preferred(steps)?.let { day to it }
    }.toMap()

    fun hrv() = days.mapNotNull { (day, totals) ->
        totals.hrv(window.watchFirst)?.let { day to it }
    }.toMap()
}
