package com.energy.ledger.data

import androidx.room.withTransaction
import com.energy.ledger.domain.EnergyEngine
import java.time.LocalDate
import java.time.ZoneId

internal val restOptions = listOf(10, 20, 30)

internal data class Forecast(
    val straight: Double,
    val afterBreak: List<Double>,
    val reserveMinutes: Int,
    val minimumRest: Int?,
) {
    val withRest get() = afterBreak[restOptions.indexOf(20)]
}

internal fun forecast(day: DailyState, task: Activity, minutes: Int, rate: Double,
                      napRate: Double, scale: Double): Forecast {
    require(minutes in 1..240 && rate > 0 && napRate >= 0 && scale > 0)
    val now = day.predictedEndEnergy
    val cap = day.maxEnergy
    fun work(from: Double, length: Int) =
        EnergyEngine.afterActivity(from,cap,"drain",length,task.durationCurveType,rate,scale)
    // All drain curves are monotone. Find the last whole minute before crossing the 30% mark.
    var low = 0
    var high = 241
    while (low + 1 < high) {
        val middle = (low + high) / 2
        if (work(now,middle) >= .30 * cap) low = middle else high = middle
    }
    val straight = work(now, minutes)
    val afterBreak = restOptions.map { length ->
        val rested = EnergyEngine.afterActivity(now, cap, "restore", length, "inverted_u_recovery", napRate, scale)
        work(rested, minutes)
    }
    val shortest = if (straight >= .30 * cap) 0 else
        afterBreak.indexOfFirst { it >= .30 * cap }.takeIf { it >= 0 }?.let(restOptions::get)
    return Forecast(straight, afterBreak, low, shortest)
}

data class OpenGap(val from: Long, val until: Long) {
    val minutes get() = ((until - from)/60_000L).toInt()
}

/** Only bounded gaps between observed intervals. Blank mornings and unobserved tails are not suggestions. */
internal fun findGaps(day: LocalDate, cutoff: Int, logs: List<EnergyLog>, visits: List<ScreenVisit>,
                      now: Long, zone: ZoneId = ZoneId.systemDefault()): List<OpenGap> {
    val start = day.atMinute(cutoff).epoch(zone)
    val end = minOf(now,day.plusDays(1).atMinute(cutoff).epoch(zone))
    val occupied = (logs.filterNot { it.isDeleted }.map { it.startedAt to it.endedAt } +
        visits.map { it.startedAt to it.endedAt })
        .filter { it.first < end && it.second > start && it.second > it.first }
        .sortedBy { it.first }
    var last: Long? = null
    val gaps = mutableListOf<OpenGap>()
    for ((a,b) in occupied) {
        last?.let { previous ->
            val gap = OpenGap((previous + 59_999L)/60_000L*60_000L,a/60_000L*60_000L)
            if (gap.minutes in 30..240) gaps += gap
        }
        last = maxOf(last ?: start, b)
    }
    return gaps.sortedByDescending { it.minutes }
}

internal suspend fun Ledger.fillGap(date: LocalDate, gap: OpenGap, activityId: String, tier: Int) = db.withTransaction {
    val p = requireNotNull(dao.profile())
    require(gap.minutes in 30..240 && gap.until <= System.currentTimeMillis() &&
        gap.until - gap.from == gap.minutes * 60_000L)
    require(EnergyEngine.logicalDate(gap.from.localTime(),p.dayCutoffMinutes) == date &&
        EnergyEngine.logicalDate((gap.until-1).localTime(),p.dayCutoffMinutes) == date) { "日切已改变，请重新查看" }
    require(gap.from.localTime().epoch() == gap.from) { "该时段涉及夏令时切换，请手动补录" }
    require(!db.journal().occupied(gap.from,gap.until) &&
        dao.visibleVisits(date.toString()).none { it.startedAt < gap.until && it.endedAt > gap.from }) {
        "这段时间已有新记录，请重新查看空档"
    }
    val a = requireNotNull(dao.activity(activityId))
    require(a.durationCurveType != "sleep_cap" && !a.isArchived)
    save(Draft(a.id, a.defaultPolarity, tier, gap.minutes, gap.from.localTime(), note = "漏记找回"))
}
