package com.energy.ledger.data

import java.time.LocalDate
import androidx.room.withTransaction

data class RankedActivity(val name: String, val points: Double, val minutes: Int, val count: Int) {
    val perHalfHour get() = points * 30 / minutes.coerceAtLeast(1)
}

data class HourSample(val hour: Int, val ratio: Double, val samples: Int)
data class Insights(val days: Int, val hours: List<HourSample>, val peak: HourSample?,
                    val drains: List<RankedActivity>, val recovery: RankedActivity?)

fun insights(end: LocalDate, length: Int, days: List<DailyState>, logs: List<EnergyLog>,
             labels: Map<String, String> = emptyMap(), sleepIds: Set<String> = emptySet()): Insights {
    require(length == 7 || length == 30)
    val first = end.minusDays(length - 1L).toString()
    val last = end.toString()
    val active = logs.filter { !it.isDeleted && it.logicalDate in first..last && !it.isMainSleep(sleepIds) }
    val byDay = days.associateBy { it.logicalDate }
    val observed = mutableMapOf<Pair<String,Int>, MutableList<Double>>()
    for (log in active) {
        val cap = byDay[log.logicalDate]?.maxEnergy ?: 100.0
        // Average observations within each day first. One busy day must not dominate the whole month.
        val hour = log.startedAt.localTime().hour
        observed.getOrPut(log.logicalDate to hour) { mutableListOf() }
            .add(((log.energyBefore + log.energyAfter) / (2 * cap)).coerceIn(0.0, 1.0))
    }
    val hours = (0..23).map { hour ->
        val samples = observed.filterKeys { it.second == hour }.values.map { it.average() }
        HourSample(hour, if (samples.isEmpty()) 0.0 else samples.average(), samples.size)
    }
    val minSamples = if (hours.any { it.samples >= 2 }) 2 else 1
    val peak = hours.filter { it.samples >= minSamples }
        .maxWithOrNull(compareBy<HourSample> { it.ratio }.thenBy { it.samples }.thenBy { -it.hour })
    fun ranks(rows: List<EnergyLog>) = rows.groupBy { it.packageName?.let { pkg -> "app:$pkg" } ?: it.activityId }
        .values.map { entries ->
            val latest = entries.maxBy { it.startedAt }
            val name = latest.packageName?.let { labels[it] ?: "屏幕 · ${latest.activityNameSnapshot}" }
                ?: latest.activityNameSnapshot
            RankedActivity(name, entries.sumOf { kotlin.math.abs(it.deltaEnergy) },
                entries.sumOf { it.durationMin }, entries.size)
        }
    val drains = ranks(active.filter { it.deltaEnergy < 0 })
        .sortedWith(compareByDescending<RankedActivity> { it.points }.thenBy { it.name }).take(3)
    val recovery = ranks(active.filter { it.deltaEnergy > 0 })
        .sortedWith(compareByDescending<RankedActivity> { it.perHalfHour }.thenByDescending { it.count }.thenBy { it.name })
        .firstOrNull()
    return Insights(active.distinctBy { it.logicalDate }.size, hours, peak, drains, recovery)
}

fun actionHint(ratio: Double) = when {
    ratio < .15 -> "先休息 20 分钟。"
    ratio < .30 -> "低功耗，歇 10 分钟。"
    ratio < .60 -> "做完这件就歇会儿。"
    ratio < .80 -> "稳步推进，留点余量。"
    else -> "趁状态好，先做难题。"
}

data class Badge(val code: String, val name: String, val goal: String, val quote: String)

val survivalBadges = listOf(
    Badge("full","满血开局","记录睡眠，上限达 100","醒来就有一整天的底气。"),
    Badge("brake","深夜悬崖勒马","零点后结束一次活动，半小时内入睡","今晚只刷最后一下，真的做到了。"),
    Badge("steady","七日稳态","连续七天有主睡眠以外的活动，结余均不低于上限的 35%","能走得远，也懂得留力。"),
    Badge("collection","复盘收藏家","存下五份有流水的日报","五份小小的证据，证明自己每天都很努力。"),
    Badge("focus","心流潜水员","单次学习或工作达到 90 分钟","专注的时候，时间悄悄让开了路。"),
    Badge("rest","工位回血术","完成一次回血计时","休息这件事，也值得认真完成。"),
    Badge("mix","生活调色盘","同一天记录五种不同活动","今天的我，有五种以上的颜色。"),
    Badge("recover","回血有方","单日累计恢复至少 15 点","休息不是空白，是今天的重要收获。"),
    Badge("comeback","绝地回升","单次从不足 30% 恢复至 35% 或以上","在快要见底之前，我拉了自己一把。"),
    Badge("screen","屏幕有界","三天都有屏幕流水且各自不超过一小时","把一点时间还给屏幕外的生活。")
)

internal fun earnedBadges(days: List<DailyState>, logs: List<EnergyLog>, codes: Map<String,String>,
                         archived: Set<String>): Set<String> = buildSet {
    val active = logs.filterNot { it.isDeleted }
    val grouped = active.groupBy { it.logicalDate }
    val states = days.filter { it.logicalDate in grouped }.associateBy { it.logicalDate }
    if (states.values.any { it.sleepDurationMin != null && it.maxEnergy >= 100 }) add("full")
    val late = active.filter { it.endedAt.localTime().hour in 0..2 && codes[it.activityId] !in setOf("sleep","main_sleep") }
        .map { it.endedAt }.sorted()
    if (active.any { log ->
        if (codes[log.activityId] !in setOf("sleep","main_sleep") || log.startedAt.localTime().hour !in 0..2) false
        else {
            val idx = late.binarySearch(log.startedAt)
            val last = if (idx >= 0) idx else -idx - 2
            last >= 0 && log.startedAt - late[last] in 0..(30 * 60_000L)
        }
    }) add("brake")
    val sleepIds = codes.filterValues { it == "sleep" || it == "main_sleep" }.keys
    val steady = states.values.filter { day ->
        day.predictedEndEnergy >= day.maxEnergy * .35 && grouped.getValue(day.logicalDate).any { !it.isMainSleep(sleepIds) }
    }
        .map { LocalDate.parse(it.logicalDate).toEpochDay() }.toSet()
    if (steady.any { day -> (1..6).all { day - it in steady } }) add("steady")
    if (archived.count { it in grouped } >= 5) add("collection")
    if (active.any { it.durationMin >= 90 && codes[it.activityId] in setOf("study","math","work") }) add("focus")
    if (active.any { it.note == REST_NOTE && codes[it.activityId] == "nap" }) add("rest")
    if (grouped.any { (_, rows) -> rows.distinctBy { it.activityId }.size >= 5 }) add("mix")
    if (states.values.any { it.totalRestore >= 15.0 }) add("recover")
    if (active.any {
        val max = states[it.logicalDate]?.maxEnergy ?: 100.0
        it.energyBefore < max * .30 && it.energyAfter >= max * .35
    }) add("comeback")
    if (grouped.count { (_, rows) -> rows.filter { it.source == "auto_screen_time" }
            .sumOf { it.durationMin } in 1..60 } >= 3) add("screen")
}

internal suspend fun Ledger.checkBadges(today: LocalDate, now: Long) = db.withTransaction {
    val journal = db.journal()
    val unlocked = journal.badges().map { it.code }.toSet()
    if (survivalBadges.all { it.code in unlocked }) return@withTransaction
    val rows = journal.history(today.toString())
    val earned = earnedBadges(dao.days(),rows,dao.activities().associate { it.id to it.code },
        journal.savedDates().toSet()) - unlocked
    if (earned.isNotEmpty()) journal.award(earned.map { BadgeUnlock(it,now) })
}
