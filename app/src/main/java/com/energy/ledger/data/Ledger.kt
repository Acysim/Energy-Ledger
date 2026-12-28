package com.energy.ledger.data

import androidx.room.withTransaction
import com.energy.ledger.domain.EnergyEngine
import com.energy.ledger.domain.Entry
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

data class Draft(
    val activityId: String,
    val polarity: String,
    val tier: Int,
    val minutes: Int,
    val start: LocalDateTime,
    val note: String = "",
    val source: String = "manual_form",
    val wakeTime: LocalDateTime? = null
)

fun Long.localTime(): LocalDateTime =
    Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDateTime()

internal fun EnergyLog.entry(a: Activity) = Entry(
    id, startedAt, durationMin, polarity, feedbackTier, if (source == "auto_screen_time") "linear" else a.durationCurveType,
    usedRatePerHour, a.mentalWeight, a.physicalWeight, a.emotionalWeight, isDeleted, createdAt
)

internal fun ActivityModel.initial(now: Long) = copy(
    learnedRatePerHour = priorRatePerHour, emaAlpha = 0.30, emaAbsError = 0.0, sampleCount = 0,
    confidenceLevel = "low", lastCalibratedAt = null, updatedAt = now
)

private fun ActivityModel.learn(log: EnergyLog, activity: Activity): Pair<ActivityModel, CalibrationEvent> {
    val result = EnergyEngine.learn(learnedRatePerHour, priorRatePerHour, rateMin, rateMax,
        sampleCount, emaAbsError, log.entry(activity), log.energyBefore)
    val updated = copy(learnedRatePerHour = result.rate, emaAlpha = result.alpha,
        emaAbsError = result.emaAbsError, sampleCount = result.sampleCount,
        confidenceLevel = result.confidence, lastCalibratedAt = log.createdAt, updatedAt = System.currentTimeMillis())
    val event = CalibrationEvent(triggerType = "event_log", logicalDate = log.logicalDate,
        logId = log.id, activityId = activityId, polarity = polarity, oldValue = learnedRatePerHour,
        newValue = result.rate, residual = result.residual, alphaUsed = result.alpha)
    return updated to event
}

class Ledger(val db: LedgerDatabase) {
    val dao = db.dao()

    suspend fun initialize() {
        Seed.ensure(db, EnergyEngine.logicalDate(LocalDateTime.now()).toString())
        indexLegacyReports()
    }

    suspend fun save(draft: Draft, replaceId: String? = null): String =
        write(listOf(draft), replaceId).single()

    suspend fun delete(id: String) { write(emptyList(), id) }

    /** Serialize all edits, including both sides of a change of logical day. */
    suspend fun write(
        drafts: List<Draft>, replaceId: String? = null, batch: ParseBatch? = null
    ): List<String> = db.withTransaction {
        val profile = requireNotNull(dao.profile())
        val cutoff = profile.dayCutoffMinutes
        val now = System.currentTimeMillis()
        val activities = dao.activities().associateBy { it.id }
        val dates = mutableSetOf<String>()
        val rebuild = mutableSetOf<Pair<String, String>>()
        val replaced = replaceId?.let { requireNotNull(dao.log(it)) }
        if (replaced != null) {
            val old = replaced
            require(!old.isDeleted) { "流水已被删除" }
            val automated = old.source.startsWith("auto_")
            // On replacement, transfer the unique key to the locked successor. Deletion retains it on the tombstone.
            dao.putLogs(listOf(old.copy(isDeleted = true, deletedAt = now, updatedAt = now,
                isUserOverridden = old.isUserOverridden || automated,
                externalRefKey = if (drafts.isEmpty()) old.externalRefKey else null)))
            if (automated && drafts.isEmpty()) dao.linkedSession(old.id)?.let {
                dao.putSessions(listOf(it.copy(status = "discarded", updatedAt = Instant.now().toString())))
            }
            dates += old.logicalDate
            rebuild += old.activityId to old.polarity
            dao.putEvents(listOf(CalibrationEvent(triggerType = "replay", logicalDate = old.logicalDate,
                logId = old.id, activityId = old.activityId, polarity = old.polarity)))
        }
        if (batch != null) dao.putBatches(listOf(batch.copy(status = "confirmed", confirmedAt = now)))
        val added = mutableListOf<String>()
        // Each added record snapshots the model before that record teaches the model.
        for (d in drafts.sortedBy { it.start }) {
            require(d.minutes in 1..1440 && d.tier in 1..3)
            val a = requireNotNull(activities[d.activityId]) { "该活动已删除，请重新选择" }
            require(!a.isArchived) { "该活动已归档，请先恢复" }
            val automatic = replaced?.takeIf { it.source.startsWith("auto_") }
            val screen = automatic?.source == "auto_screen_time"
            if (automatic != null) require(automatic.activityId == a.id && drafts.size == 1)
            require(screen || a.isDualAttribute || d.polarity == a.defaultPolarity ||
                (replaced?.activityId == a.id && d.polarity == replaced.polarity)) { "活动极性已改变，请重新选择" }
            val storedModel = if (screen) ensureTrack(a, d.polarity) else requireNotNull(dao.model(a.id, d.polarity))
            val model = if ((a.id to d.polarity) in rebuild) {
                refit(storedModel, a, now)
            } else storedModel
            val start = d.start.atZone(ZoneId.systemDefault())
            val end = d.wakeTime?.atZone(ZoneId.systemDefault()) ?: start.plusMinutes(d.minutes.toLong())
            require(end.toInstant().toEpochMilli() - start.toInstant().toEpochMilli() >= d.minutes * 60000L)
            val date = EnergyEngine.logicalDate(start.toLocalDateTime(), end.toLocalDateTime(),
                a.durationCurveType == "sleep_cap", cutoff).toString()
            // A later explicit main sleep replaces only an untouched Health Connect estimate.
            // Preserve the receipt and tombstone even if the replacement is subsequently deleted.
            if (a.durationCurveType == "sleep_cap" && automatic?.source != HEALTH_SLEEP) {
                val superseded = db.health().sleeps(date, a.id).filter {
                    !it.isDeleted && !it.isUserOverridden && it.source == HEALTH_SLEEP
                }
                if (superseded.isNotEmpty()) dao.putLogs(superseded.map {
                    it.copy(isDeleted = true, deletedAt = now, updatedAt = now)
                })
            }
            if (automatic != null) ensureDailyStateExists(listOf(date), { dao.day(it) != null }, dao::putDays)
            val snapshot = replaced?.takeIf { it.activityId == a.id }?.activityNameSnapshot ?: a.name
            val log = EnergyLog(logicalDate = date, activityId = a.id, activityNameSnapshot = snapshot,
                polarity = d.polarity, feedbackTier = d.tier, startedAt = start.toInstant().toEpochMilli(),
                endedAt = end.toInstant().toEpochMilli(), durationMin = d.minutes, source = automatic?.source ?: d.source,
                externalRefKey = automatic?.externalRefKey, isUserOverridden = automatic != null, packageName = automatic?.packageName,
                batchId = batch?.id, note = d.note,
                usedRatePerHour = if (screen && automatic.polarity == d.polarity &&
                    d.minutes == automatic.durationMin && d.start == automatic.startedAt.localTime())
                    automatic.usedRatePerHour else model.learnedRatePerHour,
                modelConfidenceSnapshot = model.confidenceLevel,
                crossesDayCutoff = EnergyEngine.crossesCutoff(start.toLocalDateTime(), end.toLocalDateTime(), cutoff))
            dao.putLogs(listOf(log))
            val updated = replay(date, profile, activities, rebuild, log.id).first { it.id == log.id }
            if (automatic != null) dao.linkedSession(automatic.id)?.let { session ->
                val elapsed = ((log.endedAt - log.startedAt) / 60000).toInt()
                val awake = elapsed - log.durationMin
                dao.putSessions(listOf(session.copy(logicalDate = date, linkedLogId = log.id, status = "user_edited",
                    inferredBedtime = log.startedAt.localTime().toString(), inferredWaketime = log.endedAt.localTime().toString(),
                    rawSpanMin = elapsed, effectiveSleepMin = log.durationMin, midNightScreenMin = awake,
                    midNightWakeCount = if (awake == 0) 0 else session.midNightWakeCount,
                    updatedAt = Instant.now().toString())))
            }
            if (a.durationCurveType != "sleep_cap") {
                val (learned, event) = model.learn(updated, a)
                dao.putModels(listOf(learned))
                dao.putEvents(listOf(event))
            }
            dates.remove(date)
            added += log.id
        }
        for (date in dates) replay(date, profile, activities, rebuild)
        // When an edit changes a past low-energy multiplier, re-fit only affected model keys.
        for ((id, polarity) in rebuild) {
            val a = activities.getValue(id)
            if (a.durationCurveType == "sleep_cap") continue
            val model = refit(requireNotNull(dao.model(id, polarity)), a, now)
            dao.putModels(listOf(model))
        }
        added
    }

    internal suspend fun refit(stored: ActivityModel, a: Activity, now: Long): ActivityModel {
        var model = stored.initial(now)
        val reset = dao.lastReset(a.id, stored.polarity) ?: 0L
        for (record in dao.modelLogs(a.id, stored.polarity, reset)) {
            model = model.learn(record, a).first
        }
        return model
    }

    internal suspend fun replay(
        date: String, p: Profile, activities: Map<String, Activity>,
        rebuild: MutableSet<Pair<String, String>>, newId: String? = null
    ): List<EnergyLog> {
        val rows = dao.logsForDay(date).associateBy { it.id }
        // A bedtime adjustment takes effect the next day. Later calibrations cannot shift history.
        val result = EnergyEngine.replay(rows.values.map { it.entry(activities.getValue(it.activityId)) },
            dao.scaleBefore(date) ?: 1.0, p.baseMaxEnergy, p.minMaxEnergy)
        val now = System.currentTimeMillis()
        val changed = result.lines.mapNotNull { line ->
            val old = rows.getValue(line.id)
            if (EnergyEngine.amplifier(old.energyBefore, old.polarity) !=
                EnergyEngine.amplifier(line.energyBefore, old.polarity) && old.id != newId &&
                (!old.source.startsWith("auto_") || old.isUserOverridden)) {
                rebuild += old.activityId to old.polarity
            }
            old.copy(energyBefore = line.energyBefore, energyAfter = line.energyAfter,
                deltaEnergy = line.deltaEnergy, mentalDelta = line.mentalDelta,
                physicalDelta = line.physicalDelta, emotionalDelta = line.emotionalDelta)
                .takeIf { it != old }?.copy(updatedAt = now)
        }
        if (changed.isNotEmpty()) dao.putLogs(changed)
        val day = dao.day(date) ?: DailyState(date)
        dao.putDays(listOf(day.copy(maxEnergy = result.maxEnergy, sleepDebtPenalty = result.sleepDebtPenalty,
            sleepQualityBonus = result.sleepQualityBonus, sleepDurationMin = result.sleepDurationMin,
            sleepFeedbackTier = result.sleepFeedbackTier, totalDrain = result.totalDrain,
            totalRestore = result.totalRestore, predictedEndEnergy = result.predictedEndEnergy,
            unlockStage = EnergyEngine.stage(LocalDate.parse(p.onboardingStartDate), LocalDate.parse(date),
                dao.activeDays(date)), updatedAt = now)))
        return changed + rows.values
    }
}
