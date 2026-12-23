package com.energy.ledger.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/** Matches Replay: use one longest main sleep per day, including manually corrected nights. */
internal fun usualSleepDifference(date: LocalDate, minutes: Int, days: List<DailyState>): Int? {
    val start = date.minusDays(14).toString()
    val end = date.toString()
    val previous = days.asSequence().filter { it.logicalDate >= start && it.logicalDate < end }
        .mapNotNull { it.sleepDurationMin?.takeIf { duration -> duration > 0 } }.toList()
    if (previous.size < 3) return null
    return minutes - previous.average().roundToInt()
}

internal enum class RhythmKind { DRAIN, NIGHT_DRAIN, RESTORE, SLEEP }
internal data class RhythmPart(val kind: RhythmKind, val start: Float, val end: Float)
internal data class DayRhythm(val sleep: EnergyLog?, val parts: List<RhythmPart>) {
    // Half-open ranges give each boundary a single destination, even at adjacent segments.
    fun isSleepAt(fraction: Float) = parts.any {
        it.kind == RhythmKind.SLEEP && fraction >= it.start && fraction < it.end
    }
}

// Activity logs can overlap. Draw each span once, merging adjacent portions of the same colour.
private fun visibleParts(raw: List<RhythmPart>): List<RhythmPart> {
    val edges = sortedMapOf<Float, IntArray>()
    for (part in raw) {
        edges.getOrPut(part.start) { IntArray(RhythmKind.entries.size) }[part.kind.ordinal]++
        edges.getOrPut(part.end) { IntArray(RhythmKind.entries.size) }[part.kind.ordinal]--
    }
    val priority = listOf(RhythmKind.SLEEP, RhythmKind.NIGHT_DRAIN, RhythmKind.DRAIN, RhythmKind.RESTORE)
    val active = IntArray(priority.size)
    val result = mutableListOf<RhythmPart>()
    var start = 0f
    for ((end, deltas) in edges) {
        val kind = priority.firstOrNull { active[it.ordinal] > 0 }
        if (kind != null) {
            val previous = result.lastOrNull()
            if (previous != null && previous.kind == kind && previous.end == start) {
                result[result.lastIndex] = previous.copy(end = end)
            } else result += RhythmPart(kind, start, end)
        }
        for (i in active.indices) active[i] += deltas[i]
        start = end
    }
    return result
}

/** The chart follows wall-clock time, including late-night usage booked before the ledger cutoff. */
internal fun dayRhythm(
    date: LocalDate, logs: List<EnergyLog>, mainId: String, zone: ZoneId = ZoneId.systemDefault(),
    rules: List<AppEnergyRule> = emptyList(), visits: List<ScreenVisit> = emptyList()
): DayRhythm {
    val midnight = date.atStartOfDay(zone).toInstant().toEpochMilli()
    val next = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val key = date.toString()
    val main = logs.asSequence().filter { !it.isDeleted && it.activityId == mainId && it.logicalDate == key }
        .sortedWith(compareBy<EnergyLog> { it.startedAt }.thenBy { it.createdAt }.thenBy { it.id })
        .maxByOrNull { it.durationMin }
    fun fraction(at: Long) = when {
        at <= midnight -> 0f
        at >= next -> 1f
        else -> Instant.ofEpochMilli(at).atZone(zone).toLocalTime().toSecondOfDay() / 86400f
    }
    val byPackage = rules.associateBy { it.packageName }
    val parts = mutableListOf<RhythmPart>()
    val morning = 4f / 24f
    fun paint(started: Long, ended: Long, polarity: String, flip: Boolean) {
        val start = fraction(started)
        val end = fraction(ended)
        if (end <= start) return
        if (flip) {
            if (start < morning) parts += RhythmPart(RhythmKind.NIGHT_DRAIN, start, minOf(end, morning))
            if (end > morning) parts += RhythmPart(RhythmKind.RESTORE, maxOf(start, morning), end)
        } else {
            val kind = if (polarity == "restore") RhythmKind.RESTORE else RhythmKind.DRAIN
            parts += RhythmPart(kind, start, end)
        }
    }
    val covered = mutableSetOf<String>()
    for (visit in visits) {
        val rule = byPackage[visit.packageName]
        if (rule?.isIgnored == true) continue
        covered += visit.refKey
        paint(visit.startedAt, visit.endedAt, rule?.defaultPolarity ?: "drain",
            rule?.defaultPolarity == "restore" && rule.lateNightFlipDrain)
    }
    for (row in logs) {
        if (row.isDeleted || row.endedAt <= midnight || row.startedAt >= next || row.externalRefKey in covered) continue
        if (row.activityId == mainId) {
            val start = fraction(row.startedAt)
            val end = fraction(row.endedAt)
            if (row.id == main?.id && end > start) parts += RhythmPart(RhythmKind.SLEEP, start, end)
            continue
        }
        val rule = row.packageName?.let(byPackage::get)
        paint(row.startedAt, row.endedAt, row.polarity, row.source == "auto_screen_time" && !row.isUserOverridden &&
            rule?.defaultPolarity == "restore" && rule.lateNightFlipDrain)
    }
    return DayRhythm(main, visibleParts(parts))
}
