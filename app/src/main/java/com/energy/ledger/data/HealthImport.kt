package com.energy.ledger.data

import androidx.room.withTransaction
import com.energy.ledger.domain.Rest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal data class HealthResult(val updated: Int = 0, val posted: Int = 0, val partial: Boolean = false)

/** The read happens outside Room. Snapshot, booking, replay and receipt commit together. */
internal suspend fun Ledger.applyHealth(
    window: HealthWindow, prefs: HealthPrefs, batch: HealthBatch,
    counter: CounterReading? = null,
): HealthResult = db.withTransaction {
    val profile = requireNotNull(dao.profile())
    check(window.cutoff == profile.dayCutoffMinutes) { "日切已更改，下次同步会重新读取" }
    val health = db.health()
    val from = window.first.toString()
    val until = window.today.toString()
    val existing = health.range(from, until).associateBy { it.date }
    val metrics = batch.complete intersect prefs.metrics
    val policy = window.copy(watchFirst = prefs.watchFirst)
    val nights = batch.mainNights(policy)
    // Invalid or still-open sessions are not evidence of a deletion. Keep the last usable night.
    val uncertain = batch.nights.filter { !it.valid(window.now) }
        .map { window.morning(it.start, it.end) }.toSet()
    val exercises = batch.exercisesByDay(policy)
    val receipts = if (prefs.watchFirst && Metric.EXERCISE in metrics)
        health.during(from, until).filter { it.type != "主睡眠" }.groupBy { it.date } else emptyMap()
    val source = HEALTH_CONNECT
    val synced = window.now
    val writer = HealthWriter(this, profile, policy, dao.activities().associateBy { it.id })
    val current = mutableSetOf<String>()
    var updated = 0
    for (date in window.dates) {
        val key = date.toString()
        val previous = existing[key]
        val totals = batch.measures[date]
        val night = nights[date]
        val sports = exercises[date].orEmpty()
        val reading = counter.takeIf { date == window.today && it != null && it.total >= 0 &&
            Metric.STEPS in prefs.metrics && (Metric.STEPS !in metrics || totals?.steps == null) }
        val hasRemote = night != null || sports.isNotEmpty() || totals != null
        if (!hasRemote && previous == null && reading == null) continue
        // Never merge a pre-upgrade sample with live data.
        val base = previous?.takeUnless { it.source == DEMO_HEALTH && (hasRemote || reading != null) }
        if (base?.source == DEMO_HEALTH) continue
        var row = base ?: HealthSnapshot(key, if (hasRemote) source else HARDWARE, synced)
        if (hasRemote) row = row.copy(source = source)
        if (Metric.SLEEP in metrics && (night != null || date !in uncertain)) {
            row = row.copy(sleepStart = night?.start, sleepEnd = night?.end, sleepMin = night?.minutes,
                deepMin = night?.deep, lightMin = night?.light, remMin = night?.rem, awakeMin = night?.awake)
            if (night != null) writer.night(key, night)
        }
        if (Metric.HEART in metrics) row = row.copy(heartBpm = totals?.heart?.takeIf { it in 1..300 })
        if (Metric.RESTING in metrics) row = row.copy(restingBpm = totals?.resting?.takeIf { it in 1..300 })
        if (Metric.HRV in metrics) row = row.copy(hrvMs = totals?.hrv?.takeIf { it in 0.0..5000.0 })
        if (Metric.STEPS in metrics && (totals?.steps != null || row.stepSource != HARDWARE)) {
            val steps = totals?.steps?.takeIf { it in 0..10_000_000L }
            row = row.copy(steps = steps, stepSource = steps?.let { source }, lastCounter = null, counterBoot = null)
        }
        if (reading != null && row.stepSource != HEALTH_CONNECT) {
            row = row.copy(steps = countedSteps(base, key, reading), stepSource = HARDWARE,
                lastCounter = reading.total, counterBoot = reading.boot)
        }
        if (Metric.EXERCISE in metrics) {
            row = row.copy(exerciseJson = sports.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) })
            for (sport in sports) {
                val receipt = HealthReceipt(sport.id, sport.start, sport.end, key, sport.type, "reference", window.now)
                current += receipt.token()
                val prior = receipts[key].orEmpty().filter { sameWorkout(it.exercise(), sport) }
                writer.workout(receipt, prefs.exercise, prior, batch.exercisePriorities)
            }
        }
        if (row == previous) continue
        if (row.hasData()) {
            row = row.copy(syncedAt = synced, changedAt = synced)
            row.validate()
            health.put(row)
            updated++
        } else if (previous != null) {
            health.remove(key)
            updated++
        }
    }
    if (Metric.EXERCISE in metrics) {
        for (receipt in health.during(from, until)) {
            if (receipt.state in setOf("suggested", "reference") && receipt.token() !in current)
                health.record(receipt.copy(state = "withdrawn"))
        }
    }
    writer.finish()
    HealthResult(updated, writer.posted, batch.failed)
}

private class HealthWriter(
    val ledger: Ledger, val profile: Profile, val window: HealthWindow, val activities: Map<String, Activity>,
) {
    private val dao = ledger.dao
    private val health = ledger.db.health()
    private val changed = sortedSetOf<String>()
    var posted = 0
        private set

    private suspend fun save(date: String, item: Activity, receipt: HealthReceipt, minutes: Int, tier: Int,
                             key: String, old: EnergyLog? = null) {
        val polarity = item.defaultPolarity
        val model = ledger.ensureTrack(item, polarity)
        ensureDailyStateExists(listOf(date), { dao.day(it) != null }, dao::putDays)
        val sleep = item.durationCurveType == "sleep_cap"
        var row = EnergyLog(logicalDate = date, activityId = item.id, activityNameSnapshot = item.name,
            polarity = polarity, feedbackTier = tier, startedAt = receipt.start, endedAt = receipt.end,
            durationMin = minutes, source = if (sleep) HEALTH_SLEEP else HEALTH_EXERCISE,
            externalRefKey = key, crossesDayCutoff = window.day(receipt.start) != window.day(receipt.end),
            usedRatePerHour = model.learnedRatePerHour, modelConfidenceSnapshot = model.confidenceLevel,
            note = when {
                sleep -> "来自系统健康"
                else -> "系统健康 · ${receipt.type}"
            })
        if (old != null) row = row.copy(id = old.id, createdAt = old.createdAt)
        dao.putLogs(listOf(row))
        health.record(receipt.copy(state = "booked", logId = row.id))
        changed += date
        posted++
    }

    suspend fun night(date: String, night: HealthNight) {
        val main = activities.values.singleOrNull { it.durationCurveType == "sleep_cap" && it.protectedSleep } ?: return
        val existing = health.sleeps(date, main.id)
        // A manual night, its tombstone, a confirmed estimate or a corrected automatic log wins forever.
        if (existing.any { it.isDeleted || it.isUserOverridden || it.source !in setOf("auto_sleep", HEALTH_SLEEP) }) return
        val old = existing.singleOrNull()
        if (existing.size > 1) return
        val receipt = HealthReceipt(night.id, night.start, night.end, date, "主睡眠", "reference", window.now)
        val prior = health.matching(night.id, night.start, night.end).filter { it.type == receipt.type }
        if (prior.any { it.logId != old?.id }) return
        if (old?.source == HEALTH_SLEEP && old.startedAt == night.start && old.endedAt == night.end &&
            old.durationMin == night.minutes) {
            if (prior.none { it.token() == receipt.token() }) health.record(receipt.copy(state = "booked", logId = old.id))
            return
        }
        val session = old?.let { dao.linkedSession(it.id) }
        if (session != null) {
            if (session.status != "auto_imported") return
            dao.putSessions(listOf(session.copy(status = "discarded", linkedLogId = null)))
        }
        val rest = Rest(night.start, night.end, night.minutes, 0, night.awake ?: 0, 1.0)
        save(date, main, receipt, night.minutes, SyncPolicy.tier(rest), "health:sleep:$date", old)
    }

    suspend fun workout(input: HealthReceipt, mode: ExerciseMode,
                        overlap: List<HealthReceipt> = emptyList(), priorities: Map<Workout, Int> = emptyMap()): Boolean {
        val matched = health.matching(input.recordId, input.start, input.end).filter { it.type != "主睡眠" }
        if ((matched + overlap).any { it.state == "ignored" || it.state == "occupied" }) return false
        val old = matched.firstOrNull { it.token() == input.token() }
        if (old?.state == "booked") return false
        val receipt = input.copy(seenAt = old?.seenAt ?: window.now)
        val code = if (input.type == "步行") "walk" else "exercise"
        val activity = activities.values.firstOrNull { it.code == code && !it.isArchived }
        val booked = (matched + overlap).filter { it.state == "booked" }.distinctBy { it.token() }
        if (booked.isNotEmpty()) {
            // A delayed watch upload can replace an untouched automatic phone estimate in place.
            // Demand evidence of both sources in THIS read. Never infer an old source from its ID.
            if (mode != ExerciseMode.AUTO || activity == null || !window.watchFirst) return false
            val incoming = priorities[input.exercise()] ?: return false
            if (incoming < HealthOriginTier.WEARABLE_APP.priority) return false
            val id = booked.mapNotNull { it.logId }.distinct().singleOrNull() ?: return false
            val log = dao.log(id) ?: return false
            if (log.isDeleted || log.isUserOverridden || log.source != HEALTH_EXERCISE) return false
            val previous = booked.singleOrNull { log.externalRefKey == "health:exercise:${it.token()}" } ?: return false
            val prior = priorities[previous.exercise()] ?: return false
            if (prior >= incoming || previous.date != input.date ||
                health.occupiedExcept(input.start, input.end, activity.id, id)) return false
            save(receipt.date, activity, receipt, receipt.exercise().minutes, 2, "health:exercise:${receipt.token()}", log)
            return true
        }
        val state = when {
            mode == ExerciseMode.REFERENCE || activity == null -> "reference"
            health.occupied(input.start, input.end, activity.id) -> "occupied"
            mode == ExerciseMode.ASK -> "suggested"
            else -> {
                save(receipt.date, activity, receipt, receipt.exercise().minutes, 2, "health:exercise:${receipt.token()}")
                return true
            }
        }
        val next = receipt.copy(state = state)
        if (old != next) health.record(next)
        return false
    }

    suspend fun finish() {
        val rebuild = mutableSetOf<Pair<String, String>>()
        for (date in changed) ledger.replay(date, profile, activities, rebuild)
        for ((id, polarity) in rebuild) {
            val activity = activities.getValue(id)
            if (activity.durationCurveType != "sleep_cap") {
                val model = requireNotNull(dao.model(id, polarity))
                dao.putModels(listOf(ledger.refit(model, activity, System.currentTimeMillis())))
            }
        }
    }
}

/** Shared by UI and notification actions. Revalidate both the suggestion and time slot under one lock. */
internal suspend fun Ledger.resolveWorkout(
    token: String, accept: Boolean, now: Long = System.currentTimeMillis(), days: Int = 14,
): String = db.withTransaction {
    val profile = requireNotNull(dao.profile())
    val window = HealthWindow(now, profile.dayCutoffMinutes, days)
    val receipt = db.health().during(window.first.toString(), window.today.toString())
        .firstOrNull { it.state == "suggested" && it.token() == token }
        ?: return@withTransaction "这条运动已处理或已过期"
    if (accept && receipt.recordId.startsWith("demo:")) return@withTransaction "历史样本不能计入当前账本"
    if (!accept) {
        db.health().record(receipt.copy(state = "ignored"))
        return@withTransaction "已忽略这次运动"
    }
    if (receipt.end > now || window.day(receipt.start).toString() != receipt.date)
        return@withTransaction "时间已变化，请重新同步"
    val writer = HealthWriter(this, profile, window, dao.activities().associateBy { it.id })
    if (!writer.workout(receipt, ExerciseMode.AUTO))
        return@withTransaction "该时段已有记录或活动已归档，未重复入账"
    writer.finish()
    "已入账 · ${receipt.type} ${receipt.exercise().minutes} 分钟"
}
