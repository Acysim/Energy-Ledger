package com.energy.ledger.data

import java.time.LocalDate
import java.util.UUID

private val builtinSleep = setOf("sleep", "main_sleep").mapTo(hashSetOf()) {
    UUID.nameUUIDFromBytes("energy-ledger:$it".toByteArray()).toString()
}

internal fun List<Activity>.mainSleepIds() = filter { it.durationCurveType == "sleep_cap" }.mapTo(hashSetOf()) { it.id }

// A nap can come from auto_sleep as well. The source alone doesn't identify a main sleep.
internal fun EnergyLog.isMainSleep(ids: Set<String>) =
    source == HEALTH_SLEEP || activityId in ids || activityId in builtinSleep ||
        (source == "auto_sleep" && externalRefKey?.endsWith(":main") == true) ||
        (ids.isEmpty() && activityNameSnapshot == "主睡眠" && deltaEnergy == 0.0)

internal fun observedDates(logs: List<EnergyLog>, end: LocalDate, sleepIds: Set<String> = emptySet()): Set<String> {
    val last = end.toString()
    return logs.asSequence().filter { !it.isDeleted && it.logicalDate <= last && !it.isMainSleep(sleepIds) }
        .map { it.logicalDate }.toSet()
}

internal data class Contribution(val label: String, val amount: Double)
internal data class ChannelBalance(
    val name: String, val drain: Double, val restored: Double,
    val largestCost: Contribution?, val largestGain: Contribution?
) {
    val net get() = restored - drain
}

internal data class ChannelReport(val channels: List<ChannelBalance>, val entries: Int, val days: Int)

private class Totals {
    private val points = linkedMapOf<String, Double>()
    var sum = 0.0
        private set
    fun add(key: String, amount: Double) {
        points[key] = (points[key] ?: 0.0) + amount
        sum += amount
    }
    fun top(names: Map<String, EnergyLog>, labels: Map<String, String>): Contribution? {
        val (key, amount) = points.maxWithOrNull(compareBy<Map.Entry<String, Double>> { it.value }
            .thenByDescending { it.key }) ?: return null
        val latest = names.getValue(key)
        return Contribution(latest.packageName?.let { labels[it] } ?: latest.activityNameSnapshot, amount)
    }
}

/** Use the actual, cap-limited deltas stored during replay, never today's activity weights. */
internal fun energyBreakdown(
    logs: List<EnergyLog>, end: LocalDate, length: Int, labels: Map<String, String> = emptyMap(),
    sleepIds: Set<String> = emptySet(), now: Long = System.currentTimeMillis()
): ChannelReport {
    require(length in 1..30)
    val range = end.minusDays(length - 1L).toString()..end.toString()
    val names = mutableMapOf<String, EnergyLog>()
    val days = mutableSetOf<String>()
    val out = List(3) { Totals() }
    val back = List(3) { Totals() }
    var count = 0
    for (row in logs) {
        if (row.isDeleted || row.startedAt > now || row.logicalDate !in range ||
            row.deltaEnergy == 0.0 || row.isMainSleep(sleepIds)) continue
        val values = doubleArrayOf(row.mentalDelta, row.physicalDelta, row.emotionalDelta)
        if (values.all { it == 0.0 }) continue
        val key = row.packageName?.let { "app:$it" } ?: row.activityId
        if ((names[key]?.startedAt ?: Long.MIN_VALUE) <= row.startedAt) names[key] = row
        count++
        days += row.logicalDate
        values.forEachIndexed { index, value ->
            if (value < 0) out[index].add(key, -value)
            if (value > 0) back[index].add(key, value)
        }
    }
    return ChannelReport(listOf("脑力", "体力", "情绪").mapIndexed { i, title ->
        ChannelBalance(title, out[i].sum, back[i].sum, out[i].top(names, labels), back[i].top(names, labels))
    }, count, days.size)
}
