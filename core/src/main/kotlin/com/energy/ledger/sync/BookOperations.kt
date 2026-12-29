package com.energy.ledger.sync

import com.energy.ledger.data.*
import com.energy.ledger.domain.EnergyEngine
import com.energy.ledger.domain.ScreenEngine
import com.energy.ledger.domain.Span
import java.time.LocalDate

fun newDesktopBook(now: Long = System.currentTimeMillis()): Backup {
    val catalog = Seed.activities(now)
    val p = Profile(onboardingStartDate = EnergyEngine.logicalDate(now.localTime()).toString(), updatedAt = now)
    return Backup(7, listOf(p), catalog, catalog.flatMap { Seed.models(it, now) },
        emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
}

/** Rebuild projections from immutable rate snapshots. Never teach on unconfirmed machine data. */
fun Backup.replayed(now: Long = System.currentTimeMillis()): Backup {
    val profile = profiles.single()
    val catalog = activities.associateBy { it.id }
    val oldDays = days.associateBy { it.logicalDate }
    val groups = logs.groupBy { it.logicalDate }
    val calibrations = events.filter { it.triggerType == "bedtime_calibration" }
        .sortedWith(compareBy({ it.logicalDate }, { it.createdAt }, { it.id }))
    val resets = events.filter { it.triggerType == "manual_reset" }
        .groupBy { it.activityId to it.polarity }.mapValues { (_, rows) -> rows.maxOf { it.createdAt } }
    val updated = mutableMapOf<String, EnergyLog>()
    val enrolled = LocalDate.parse(profile.onboardingStartDate)
    var active = 0
    val calendar = (groups.keys + oldDays.keys).sorted().map { date ->
        val rows = groups[date].orEmpty().filterNot { it.isDeleted }.associateBy { it.id }
        if (rows.isNotEmpty()) active++
        val scale = calibrations.lastOrNull { it.logicalDate < date }?.newValue ?: 1.0
        val result = EnergyEngine.replay(rows.values.map { it.entry(catalog.getValue(it.activityId)) },
            scale, profile.baseMaxEnergy, profile.minMaxEnergy)
        for (line in result.lines) {
            val old = rows.getValue(line.id)
            val row = old.copy(energyBefore = line.energyBefore, energyAfter = line.energyAfter,
                deltaEnergy = line.deltaEnergy, mentalDelta = line.mentalDelta,
                physicalDelta = line.physicalDelta, emotionalDelta = line.emotionalDelta)
            if (row != old) updated[row.id] = row.copy(updatedAt = now)
        }
        val old = oldDays[date] ?: DailyState(date, updatedAt = now)
        val day = old.copy(maxEnergy = result.maxEnergy, sleepDebtPenalty = result.sleepDebtPenalty,
            sleepQualityBonus = result.sleepQualityBonus, sleepDurationMin = result.sleepDurationMin,
            sleepFeedbackTier = result.sleepFeedbackTier, totalDrain = result.totalDrain,
            totalRestore = result.totalRestore, predictedEndEnergy = result.predictedEndEnergy,
            unlockStage = EnergyEngine.stage(enrolled, LocalDate.parse(date), active))
        if (day == old) old else day.copy(updatedAt = now)
    }
    val rows = logs.map { updated[it.id] ?: it }
    val samples = rows.filter { !it.isDeleted && (!it.source.startsWith("auto_") || it.isUserOverridden) }
        .sortedWith(compareBy({ it.createdAt }, { it.id })).groupBy { it.activityId to it.polarity }
    val tracks = models.map { old ->
        val a = catalog.getValue(old.activityId)
        if (a.durationCurveType == "sleep_cap") return@map old
        val key = old.activityId to old.polarity
        val reset = resets[key] ?: 0L
        var m = old.initial(old.updatedAt)
        for (log in samples[key].orEmpty()) {
            if (log.createdAt <= reset) continue
            val learned = EnergyEngine.learn(m.learnedRatePerHour, m.priorRatePerHour, m.rateMin,
                m.rateMax, m.sampleCount, m.emaAbsError, log.entry(a), log.energyBefore)
            m = m.copy(learnedRatePerHour = learned.rate, emaAlpha = learned.alpha,
                emaAbsError = learned.emaAbsError, sampleCount = learned.sampleCount,
                confidenceLevel = learned.confidence, lastCalibratedAt = log.createdAt)
        }
        if (m == old) old else m.copy(updatedAt = now)
    }
    return copy(logs = rows, days = calendar, models = tracks)
}

fun Backup.quickEntry(activityId: String, polarity: String, tier: Int, minutes: Int, note: String = "",
                      now: Long = System.currentTimeMillis()): Backup {
    require(minutes in 1..1440 && tier in 1..3 && note.length <= 4096)
    val a = activities.single { it.id == activityId && !it.isArchived }
    require(a.isDualAttribute || a.defaultPolarity == polarity)
    val model = models.single { it.activityId == a.id && it.polarity == polarity }
    val start = now - minutes * 60000L
    val cutoff = profiles.single().dayCutoffMinutes
    val sleep = a.durationCurveType == "sleep_cap"
    val date = EnergyEngine.logicalDate(start.localTime(), now.localTime(), sleep, cutoff).toString()
    val row = EnergyLog(logicalDate = date, activityId = a.id, activityNameSnapshot = a.name,
        polarity = polarity, feedbackTier = tier, startedAt = start, endedAt = now, durationMin = minutes,
        source = "quick_tap", crossesDayCutoff = EnergyEngine.crossesCutoff(start.localTime(), now.localTime(), cutoff),
        usedRatePerHour = model.learnedRatePerHour, modelConfidenceSnapshot = model.confidenceLevel,
        note = note, createdAt = now)
    val before = if (!sleep) logs else logs.map {
        if (it.logicalDate == date && it.source == HEALTH_SLEEP && !it.isDeleted && !it.isUserOverridden)
            it.copy(isDeleted = true, deletedAt = now, updatedAt = now) else it
    }
    val result = copy(logs = before + row).replayed(now)
    if (sleep) return result
    val sample = result.logs.last()
    val learned = EnergyEngine.learn(model.learnedRatePerHour, model.priorRatePerHour, model.rateMin,
        model.rateMax, model.sampleCount, model.emaAbsError, sample.entry(a), sample.energyBefore)
    return result.copy(events = events + CalibrationEvent(triggerType = "event_log", logicalDate = date,
        logId = row.id, activityId = a.id, polarity = polarity, oldValue = model.learnedRatePerHour,
        newValue = learned.rate, residual = learned.residual, alphaUsed = learned.alpha, createdAt = now))
}

fun Backup.deleteEntry(id: String, now: Long = System.currentTimeMillis()): Backup {
    val old = logs.single { it.id == id && !it.isDeleted }
    val tombstone = old.copy(isDeleted = true, deletedAt = now, updatedAt = now,
        isUserOverridden = old.isUserOverridden || old.source.startsWith("auto_"))
    val event = CalibrationEvent(triggerType = "replay", logicalDate = old.logicalDate, logId = id,
        activityId = old.activityId, polarity = old.polarity, createdAt = now)
    return copy(logs = logs.map { if (it.id == id) tombstone else it }, events = events + event,
        sessions = sessions.map { if (it.linkedLogId == id)
            it.copy(status = "discarded", updatedAt = java.time.Instant.ofEpochMilli(now).toString()) else it }
    ).replayed(now)
}

fun Backup.importWindows(spans: List<Span>, now: Long = System.currentTimeMillis()): Backup {
    val cutoff = profiles.single().dayCutoffMinutes
    val rows = logs.associateBy { it.id }.toMutableMap()
    val external = logs.filter { it.externalRefKey != null }.associateBy { it.externalRefKey }.toMutableMap()
    val tracks = models.associateBy { it.activityId to it.polarity }.toMutableMap()
    val policy = rules.associateBy { it.packageName }
    var changed = false
    for (span in spans.sortedBy { it.start }) {
        if (!span.pkg.startsWith("win:") || span.minutes !in 1..1440 ||
            span.end - span.start < span.minutes * 60000L) continue
        val rule = policy[span.pkg] ?: continue
        val key = SyncPolicy.key(span)
        val old = external[key]
        if (!SyncPolicy.accepts(rule, span) || !SyncPolicy.acceptsScreen(old, span)) continue
        val activity = activities.singleOrNull { it.id == rule.mappedActivityId && !it.isArchived } ?: continue
        val effect = ScreenEngine.effect(span, rule.defaultPolarity, rule.defaultRatePerHour,
            rule.overtimeDecayMin, rule.lateNightFlipDrain)
        val track = tracks.getOrPut(activity.id to effect.polarity) {
            Seed.models(activity.copy(isDualAttribute = true), now).single { it.polarity == effect.polarity }
        }
        val day = EnergyEngine.logicalDate(span.start.localTime(), cutoff)
        val record = EnergyLog(logicalDate = day.toString(), activityId = activity.id,
            activityNameSnapshot = activity.name, polarity = effect.polarity, feedbackTier = rule.defaultFeedbackTier,
            startedAt = span.start, endedAt = span.end, durationMin = span.minutes, source = "auto_screen_time",
            packageName = span.pkg, externalRefKey = key, crossesDayCutoff = day != EnergyEngine.logicalDate(span.end.localTime(), cutoff),
            usedRatePerHour = effect.points * 60 / span.minutes, modelConfidenceSnapshot = track.confidenceLevel,
            createdAt = old?.createdAt ?: now, updatedAt = now)
        val saved = if (old == null) record else record.copy(id = old.id)
        rows[saved.id] = saved
        external[key] = saved
        changed = true
    }
    return if (!changed) this else copy(logs = rows.values.toList(), models = tracks.values.toList()).replayed(now)
}
