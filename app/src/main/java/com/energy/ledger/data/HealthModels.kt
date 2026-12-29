package com.energy.ledger.data

import com.energy.ledger.domain.EnergyEngine
import com.energy.ledger.domain.MINUTE_MS
import com.energy.ledger.domain.SleepEngine
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

@Serializable
internal enum class Metric(val title: String) {
    SLEEP("主睡眠与睡眠分期"), STEPS("步数"), EXERCISE("运动记录"),
    HEART("平均心率"), RESTING("静息心率"), HRV("心率变异性 · HRV")
}

@Serializable
internal enum class ExerciseMode(val label: String) {
    REFERENCE("仅参考"), ASK("待确认"), AUTO("自动入账")
}

@Serializable
internal data class HealthPrefs(
    val connect: Boolean = false,
    val metrics: Set<Metric> = Metric.entries.toSet(),
    val background: Boolean = false,
    val counter: Boolean = false,
    val days: Int = 7,
    val exercise: ExerciseMode = ExerciseMode.ASK,
    val sleepGoal: Int = 450,
    val watchFirst: Boolean = true,
) {
    init { require(days in setOf(7, 14) && sleepGoal in 300..600) }
    val active get() = (connect && metrics.isNotEmpty()) || (counter && Metric.STEPS in metrics)
}

/** These values live only for the current read. Never add them to a persisted entity or receipt. */
internal enum class HealthOriginTier(val priority: Int) {
    WATCH(2), WEARABLE_APP(1), OTHER(0), PHONE(-1);
    val isWatchPreferred get() = this == WATCH || this == WEARABLE_APP
}

internal enum class HealthService { AVAILABLE, UPDATE_REQUIRED, UNAVAILABLE }
internal data class HealthAccess(
    val service: HealthService = HealthService.UNAVAILABLE,
    val grants: Set<Metric> = emptySet(),
    val supportsBackground: Boolean = false,
    val backgroundGranted: Boolean = false,
    val hasCounter: Boolean = false,
    val counterGranted: Boolean = false,
) {
    fun readable(prefs: HealthPrefs, background: Boolean): Set<Metric> {
        if (!prefs.connect || service != HealthService.AVAILABLE) return emptySet()
        if (background && !(prefs.background && supportsBackground && backgroundGranted)) return emptySet()
        return prefs.metrics intersect grants
    }
    fun useCounter(prefs: HealthPrefs, emptyDay: Boolean = false) =
        prefs.counter && Metric.STEPS in prefs.metrics && hasCounter && counterGranted &&
            (emptyDay || Metric.STEPS !in readable(prefs, false))
}

internal data class HealthWindow(
    val now: Long, val cutoff: Int, val days: Int, val zone: ZoneId = ZoneId.systemDefault(),
    val watchFirst: Boolean = true,
) {
    fun local(at: Long) = Instant.ofEpochMilli(at).atZone(zone).toLocalDateTime()
    fun day(at: Long) = EnergyEngine.logicalDate(local(at), cutoff)
    fun morning(start: Long, end: Long) = EnergyEngine.logicalDate(local(start), local(end), true, cutoff)
    fun boundary(date: LocalDate) = date.atMinute(cutoff).epoch(zone)
    val today = day(now)
    val first = today.minusDays(days - 1L)
    val dates = List(days) { first.plusDays(it.toLong()) }
    val since = boundary(first)
}

internal data class HealthNight(
    val id: String, val start: Long, val end: Long,
    val deep: Int? = null, val light: Int? = null, val rem: Int? = null, val awake: Int? = null,
    val priority: Int = 0,
) {
    val minutes get() = ((end - start) / MINUTE_MS).toInt() - (awake ?: 0)
    fun valid(now: Long): Boolean {
        val stages = listOfNotNull(deep, light, rem, awake)
        return id.length in 1..512 && end <= now && end - start in SleepEngine.MIN_SLEEP..86400000L &&
            stages.all { it in 0..1440 } && stages.sum() <= (end - start) / MINUTE_MS &&
            minutes * MINUTE_MS >= SleepEngine.MIN_SLEEP
    }
}

internal data class Measures(
    val steps: Long? = null, val heart: Int? = null, val resting: Int? = null, val hrv: Double? = null
)
internal data class HealthBatch(
    // Only complete columns can replace prior readings. A partial IPC response is not a deletion.
    val complete: Set<Metric> = emptySet(),
    val nights: List<HealthNight> = emptyList(),
    val exercises: List<Workout> = emptyList(),
    val measures: Map<LocalDate, Measures> = emptyMap(),
    val nextToken: String? = null,
    val failed: Boolean = false,
    // The durable Workout format is shared with v7. Only this in-memory batch knows priority.
    val exercisePriorities: Map<Workout, Int> = emptyMap(),
) {
    fun mainNights(window: HealthWindow) = nights.asSequence().filter { it.valid(window.now) }
        .groupBy { window.morning(it.start, it.end) }.mapValues { (_, list) ->
            if (window.watchFirst) list.maxWith(compareBy<HealthNight> { it.priority }
                .thenBy { it.deep != null }.thenBy { it.minutes }.thenBy { it.id })
            else list.maxWith(compareBy<HealthNight> { it.minutes }.thenBy { it.deep ?: -1 }.thenBy { it.id })
        }

    fun exercisesByDay(window: HealthWindow) = exercises.asSequence()
        .filter { it.start >= window.since && it.end <= window.now && runCatching { it.validate() }.isSuccess }
        .sortedWith(compareByDescending<Workout> { if (window.watchFirst) exercisePriorities[it] ?: 0 else 0 }
            .thenByDescending { it.minutes }.thenBy { it.id })
        .distinctBy { it.id }.distinctBy { it.start to it.end }
        .groupBy { window.day(it.start) }.mapValues { (_, ordered) ->
            val kept = mutableListOf<Workout>()
            for (next in ordered) {
                if (!window.watchFirst || kept.none { sameWorkout(it, next) }) kept += next
            }
            kept.sortedBy { it.start }
        }
}

/** Time overlap is evaluated on original intervals, never rounded duration labels. */
internal fun sameWorkout(a: Workout, b: Workout): Boolean {
    val overlap = minOf(a.end, b.end) - maxOf(a.start, b.start)
    return overlap > 0 && (overlap >= 5 * MINUTE_MS || overlap * 2 >= minOf(a.end - a.start, b.end - b.start))
}

internal data class CounterReading(val total: Long, val boot: Long)

/** First reading establishes a baseline. Do not attribute a whole reboot or an unobserved night to today. */
internal fun countedSteps(previous: HealthSnapshot?, date: String, sample: CounterReading): Long {
    if (previous?.date != date || previous.stepSource != HARDWARE) return 0
    val carried = previous.steps ?: 0
    val base = previous.lastCounter ?: return carried
    if (previous.counterBoot != sample.boot || sample.total < base) return carried
    return (carried + (sample.total - base).coerceIn(0, 1_000_000L)).coerceAtMost(10_000_000)
}

internal interface HealthDataSource {
    suspend fun access(): HealthAccess
    suspend fun read(window: HealthWindow, metrics: Set<Metric>, token: String?): HealthBatch
    suspend fun counter(): CounterReading? = null
}

internal data class BodyWeek(
    val rows: List<HealthSnapshot>,
    val meanSleep: Int?, val debt: Int?, val meanSteps: Int?, val exerciseCount: Int?,
    val restingBaseline: Double?, val heartBaseline: Double?, val hrvBaseline: Double?,
    val restingDelta: Int?, val shortNights: Boolean,
) {
    val elevated get() = (restingDelta ?: 0) >= 7
    val state get() = when {
        elevated -> "静息心率比平时高 $restingDelta 次/分"
        restingDelta != null && restingDelta < -6 -> "静息心率比平时低 ${-restingDelta} 次/分"
        restingDelta != null && shortNights -> "静息心率接近平时 · 连续两晚睡得少"
        restingDelta != null -> "静息心率接近平时"
        shortNights -> "连续两晚睡得少，今天留点余力"
        else -> null
    }
}

/** Real observations always take precedence over the demo, including on other days of the same chart. */
internal fun List<HealthSnapshot>.observations() =
    if (any { it.source != DEMO_HEALTH && it.hasData() }) filterNot { it.source == DEMO_HEALTH } else this

/** Compare today's readings with up to seven previous logical days. Missing readings never count as zero. */
internal fun bodyWeek(all: List<HealthSnapshot>, end: LocalDate, goal: Int = 450): BodyWeek {
    val days = all.filter { it.hasData() && it.date in end.minusDays(7).toString()..end.toString() }
        .observations().distinctBy { it.date }.sortedBy { it.date }
    val rows = days.filter { it.date > end.minusDays(7).toString() }
    val sleeps = rows.mapNotNull { it.sleepMin }
    val steps = rows.mapNotNull { it.steps }
    val today = rows.lastOrNull { it.date == end.toString() }
    val yesterday = rows.lastOrNull { it.date == end.minusDays(1).toString() }
    fun baseline(value: (HealthSnapshot) -> Number?) = days.filter { it.date < end.toString() }
        .mapNotNull { value(it)?.toDouble() }.takeIf { it.size >= 3 }?.average()
    val resting = baseline { it.restingBpm }
    return BodyWeek(rows, sleeps.takeIf { it.isNotEmpty() }?.average()?.roundToInt(),
        sleeps.takeIf { it.isNotEmpty() }?.sumOf { (goal - it).coerceAtLeast(0) },
        steps.takeIf { it.isNotEmpty() }?.average()?.roundToInt(),
        rows.takeIf { list -> list.any { it.exerciseJson != null } }?.sumOf { it.workouts().size },
        resting, baseline { it.heartBpm }, baseline { it.hrvMs },
        if (resting != null && today?.restingBpm != null) (requireNotNull(today.restingBpm) - resting).roundToInt() else null,
        (today?.sleepMin ?: goal) < goal && (yesterday?.sleepMin ?: goal) < goal)
}

internal fun showBodyRecap(rows: List<HealthSnapshot>, now: Long, viewed: Long) =
    rows.any { it.hasData() } && ((viewed > 0 && now - viewed >= 2 * 86_400_000L) ||
        rows.count { it.hasData() && it.changedAt > viewed } >= 2)
