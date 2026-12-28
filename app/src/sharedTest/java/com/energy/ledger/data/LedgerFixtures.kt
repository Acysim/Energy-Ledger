package com.energy.ledger.data

import androidx.room.withTransaction
import com.energy.ledger.domain.EnergyEngine
import com.energy.ledger.domain.Signal
import com.energy.ledger.domain.SignalKind.*
import java.time.LocalDate
import java.time.ZoneId
import java.time.LocalDateTime
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Reproducible offline source. No device permissions or synthetic values are mixed into real reads. */
internal fun Seed.healthSource(): HealthDataSource = object : HealthDataSource {
    override suspend fun access() = HealthAccess(HealthService.AVAILABLE, Metric.entries.toSet(), true, true)
    override suspend fun read(window: HealthWindow, metrics: Set<Metric>, token: String?): HealthBatch {
        val sleep = listOf(435, 310, 460, 392, 355, 485, 427)
        val steps = listOf(6218L, 3983L, 9742L, 7152L, 4320L, 11782L, 8128L)
        val beats = listOf(62, 68, 59, 61, 64, 58, 60)
        val nights = mutableListOf<HealthNight>()
        val sports = mutableListOf<Workout>()
        val values = window.dates.takeLast(7).associateWith { date ->
            val i = (window.today.toEpochDay() - date.toEpochDay()).toInt()
            val wake = date.atTime(8, 10).epoch(window.zone)
            val minutes = sleep[i]
            nights += HealthNight("demo:night:$date", wake - (minutes + 15) * 60000L, wake,
                minutes / 5, minutes - minutes / 5 - minutes / 4, minutes / 4, 15)
            if (i in setOf(1, 2, 4, 5)) {
                val start = date.atTime(19, 12).epoch(window.zone)
                val kind = mapOf(1 to "步行", 2 to "跑步", 4 to "骑行", 5 to "力量").getValue(i)
                sports += Workout("demo:exercise:$date", start, start + (22 + i * 3) * 60000L, kind)
            }
            Measures(steps[i], if (i == 2) null else beats[i] + 15, beats[i],
                if (i == 4) null else 109.0 - beats[i])
        }
        return HealthBatch(metrics, nights, sports, values)
    }
}

suspend fun Ledger.demo(today: LocalDate, legacyReceipt: Boolean = false) = db.withTransaction {
    val rows = dao.activities().associateBy { if (it.code == "main_sleep") "sleep" else it.code }
    val tag = "演示记录"
    val existing = dao.logs().filterNot { it.isDeleted }
    require(existing.none { it.note == tag }) { "已有演示记录" }
    val occupied = existing.mapTo(hashSetOf()) { it.logicalDate }
    val health = db.health()
    val observed = health.range(today.minusDays(6).toString(), today.toString())
        .mapTo(hashSetOf()) { it.date }
    val dates = (5L downTo 0L).map { today.minusDays(it) }
        .filterNot { it.toString() in occupied || it.toString() in observed || db.journal().archive(it.toString()) != null }
    require(dates.isNotEmpty()) { "这几天已有记录，已保留原账本" }
    val person = dao.companionProfile() ?: CompanionProfile()
    for (date in dates) {
        val i = (today.toEpochDay() - date.toEpochDay()).toInt()
        val drafts = mutableListOf<Draft>()
        fun record(code: String, time: LocalDateTime, duration: Int, tier: Int) {
            val a = rows[code] ?: return
            if (!a.isArchived) drafts += Draft(a.id, a.defaultPolarity, tier, duration, time, tag)
        }
        val minutes = listOf(435, 310, 460, 392, 355, 485)[i]
        record("sleep", date.atTime(8, 10).minusMinutes(minutes.toLong()), minutes,
            if (minutes < 350) 1 else if (minutes >= 420) 3 else 2)
        // Vary the dominant task and recovery so that trends, search and the heatmap are useful.
        when (i) {
            5 -> record("exercise", date.atTime(9, 0), 45, 1)
            4 -> record("math", date.atTime(9, 0), 125, 3)
            3 -> record("commute", date.atTime(9, 0), 40, 2)
            2 -> record("study", date.atTime(9, 0), 130, 3)
            else -> record("study", date.atTime(9, 0), 70 + i * 10, 2 + i % 2)
        }
        record("meal", date.atTime(12, 0), 30, 2)
        record("nap", date.atTime(13, 5), 25, if (i == 5) 3 else 2)
        when (i) {
            5 -> record("read", date.atTime(14, 30), 35, 1)
            4 -> record("work", date.atTime(14, 30), 115, 3)
            3 -> record("social", date.atTime(14, 30), 95, 2)
            else -> record("work", date.atTime(14, 30), 120 - i * 9, 3)
        }
        record("walk", date.atTime(17, 15), 30, if (i == 5) 3 else 2)
        if (i != 5) record("read", date.atTime(20, 10), 50, 1)
        if (i == 2 || i == 4) record("math", date.atTime(21, 0), 80, 3)
        if (i == 2 && requireNotNull(dao.profile()).dayCutoffMinutes > 75)
            record("game", date.plusDays(1).atTime(1, 15), 35, 2)
        write(drafts)
        fun at(h: Int) = date.atTime(h, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val pkg = "com.ss.android.ugc.aweme"
        val screenMinutes = listOf(25, 58, 86, 31, 98, 12)[i]
        importUsage(listOf(Signal(at(18), RESUME, pkg), Signal(at(18) + screenMinutes * 60_000L, PAUSE, pkg)),
            CollectionPrefs(screen = true), at(20), emptyMap())
        if (i == 0) continue
        val m = dayMetrics(date)
        val body = localDailyReport(m, person)
        val report = AiReport(reportType = "daily", periodStart = m.start, periodEnd = m.end,
            inputHash = m.editionHash(person, dayHash(m.end, dao.logsForDay(m.end))),
            metricsSnapshotJson = m.json, reportJson = Json.encodeToString(body),
            modelName = "local", promptVersion = DAILY_PROMPT, confidenceNote = body.credibility.analysis,
            generationStatus = "fallback_rule")
        dao.clearLatest("daily", m.start, m.end)
        dao.putReports(listOf(report))
        archive(report, person, "demo", true)
    }
    val cutoff = requireNotNull(dao.profile()).dayCutoffMinutes
    val window = HealthWindow(today.atTime(23, 59).epoch(), cutoff, 7)
    val batch = Seed.healthSource().read(window, Metric.entries.toSet(), null)
    val sampleDays = dates.toMutableSet()
    val first = window.first.toString()
    if (first !in occupied && first !in observed && db.journal().archive(first) == null) sampleDays += window.first
    val samples = batch.copy(
        nights = batch.nights.filter { window.morning(it.start, it.end) in sampleDays },
        exercises = batch.exercises.filter { window.day(it.start) in sampleDays },
        measures = batch.measures.filterKeys { it in sampleDays }
    )
    val nights = samples.mainNights(window)
    val workouts = samples.exercisesByDay(window)
    for (date in sampleDays) {
        val night = nights[date]
        val totals = samples.measures[date]
        val sports = workouts[date].orEmpty()
        val row = HealthSnapshot(date.toString(), DEMO_HEALTH, System.currentTimeMillis(),
            sleepStart = night?.start, sleepEnd = night?.end, sleepMin = night?.minutes,
            deepMin = night?.deep, lightMin = night?.light, remMin = night?.rem, awakeMin = night?.awake,
            steps = totals?.steps, stepSource = totals?.steps?.let { DEMO_HEALTH },
            heartBpm = totals?.heart, restingBpm = totals?.resting, hrvMs = totals?.hrv,
            exerciseJson = sports.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) })
        row.validate()
        if (row.hasData()) health.put(row)
    }
    // Exercise both historical and current receipt handling without a connected watch.
    val walk = samples.exercises.firstOrNull { it.type == "步行" }
    val activity = rows["walk"]?.takeUnless { it.isArchived }
    if (walk != null && activity != null && !health.occupied(walk.start, walk.end, activity.id) &&
        health.matching(walk.id, walk.start, walk.end).isEmpty()) {
        health.record(HealthReceipt(if (legacyReceipt) walk.id else "test-walk", walk.start, walk.end, window.day(walk.start).toString(),
            walk.type, "suggested", System.currentTimeMillis()))
    }
    dates.size
}

/** Use the live importer with separate keys. No access to system usage records is needed. */
suspend fun Ledger.simulateUsage(today: LocalDate, sleep: Boolean): Int {
    fun at(h: Int, m: Int = 0) = today.atTime(h, m).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val events = if (sleep) listOf(
        Signal(at(0, 20), OFF), Signal(at(3, 10), UNLOCK), Signal(at(3, 18), OFF),
        Signal(at(7, 50), POWER_OFF), Signal(at(7, 50), UNLOCK)
    ) else listOf(
        Signal(at(9), RESUME, "com.tencent.mm"), Signal(at(10, 20), PAUSE, "com.tencent.mm"),
        Signal(at(12), RESUME, "tv.danmaku.bili"), Signal(at(13), PAUSE, "tv.danmaku.bili"),
        Signal(at(17), RESUME, "com.ss.android.ugc.aweme"), Signal(at(17, 35), OFF)
    )
    return importUsage(events, CollectionPrefs(screen = !sleep, sleep = sleep, custom = true),
        at(18), emptyMap())
}
