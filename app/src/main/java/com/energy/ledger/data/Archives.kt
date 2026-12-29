package com.energy.ledger.data

import androidx.room.withTransaction
import com.energy.ledger.domain.EnergyEngine
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

fun captureEnergy(day: DailyState, logs: List<EnergyLog>, cutoff: Int,
                  visits: List<ScreenVisit> = emptyList()): EnergySnapshot {
    val rows = logs.filter { !it.isDeleted && it.logicalDate == day.logicalDate }
        .sortedWith(compareBy(EnergyLog::startedAt, EnergyLog::createdAt, EnergyLog::id))
    val date = LocalDate.parse(day.logicalDate)
    val start = date.atStartOfDay().plusMinutes(cutoff.toLong())
    val points = buildList<TrendPoint> {
        add(TrendPoint(0, day.maxEnergy))
        for (log in rows) {
            val end = java.time.Duration.between(start, log.endedAt.localTime()).toMinutes().toInt()
            add(TrendPoint(end.coerceIn(last().minute, 1440), log.energyAfter))
        }
    }
    return EnergySnapshot(day.sleepDurationMin, rows.any { it.source == "auto_sleep" &&
        !it.isUserOverridden && it.durationMin == day.sleepDurationMin }, day.maxEnergy,
        points.minOf { it.energy }, day.predictedEndEnergy, rows.size,
        screenSummaries(rows, day.logicalDate, visits).sumOf { it.minutes },
        rows.filter { it.source == "auto_screen_time" && it.deltaEnergy < 0 }.sumOf { -it.deltaEnergy },
        points, cutoff, day.totalDrain, day.totalRestore)
}

/** A short visit can arrive after bedtime without creating a billable row or changing the narrative. */
internal suspend fun Ledger.sealArchive(saved: DailyArchive) {
    val visits = dao.visibleVisits(saved.date)
    val before = saved.snapshot()
    val after = if (visits.isEmpty()) before else before.copy(screenMinutes =
        screenSummaries(dao.logsForDay(saved.date), saved.date, visits).sumOf { it.minutes })
    db.journal().put(saved.copy(sealedAt = System.currentTimeMillis(), snapshotJson = Json.encodeToString(after)))
}

internal suspend fun Ledger.snapshot(date: String, rows: List<EnergyLog>): EnergySnapshot {
    val visible = dao.visibleVisits(date)
    return captureEnergy(dao.day(date) ?: DailyState(date), rows, dao.profile()?.dayCutoffMinutes ?: 240, visible)
}

/** Called inside the report transaction on both cache hits and new generations. */
internal suspend fun Ledger.archive(report: AiReport, person: CompanionProfile?, origin: String,
                                    seal: Boolean, expectedHash: String? = null, legacyChanged: Boolean = false) {
    val date = report.periodEnd
    val rows = dao.logsForDay(date)
    val hash = dayHash(date, rows)
    require(expectedHash == null || expectedHash == hash) { "当日数据已变动，请重新生成复盘" }
    val previous = db.journal().archive(date)
    val sealed = if (seal) previous?.sealedAt ?: System.currentTimeMillis() else previous?.sealedAt
    if (previous?.reportId == report.id && previous.dataHash == hash) {
        if (previous.sealedAt != sealed) sealArchive(previous)
        return
    }
    db.journal().put(DailyArchive(date, report.id, report.reportJson,
        if (report.generationStatus == "ok") "ai" else "offline", report.modelName,
        person?.let { archiveJson.encodeToString(it) }, Json.encodeToString(snapshot(date, rows)),
        if (legacyChanged) "legacy" else hash, report.createdAt, sealed, origin))
}

/** V2/V3 cached reports did not store their author's full persona. Never attribute them to a new one. */
internal suspend fun Ledger.indexLegacyReports() = db.withTransaction {
    val profile = dao.profile() ?: return@withTransaction
    for (report in db.journal().previousEditions().distinctBy { it.periodEnd }) {
        if (report.dailyBody() == null && report.legacyBody() == null) continue
        val date = runCatching { LocalDate.parse(report.periodEnd) }.getOrNull() ?: continue
        val current = dayMetrics(date, profile)
        val changed = report.metricsSnapshotJson != current.json &&
            report.metricsSnapshotJson != current.copy(facts = null).json
        archive(report, null, "legacy", date < EnergyEngine.logicalDate(LocalDateTime.now(), profile.dayCutoffMinutes),
            legacyChanged = changed)
    }
}

internal suspend fun Ledger.dayMetrics(date: LocalDate, profile: Profile? = null): Metrics {
    val key = date.toString()
    return metrics("daily", date, profile ?: requireNotNull(dao.profile()), listOfNotNull(dao.day(key)), dao.logsForDay(key), dao.activeDays(key))
}

enum class SummaryAction { SKIP, SEAL, GENERATE }

internal fun summaryAction(saved: DailyArchive?, dataHash: String, seal: Boolean): SummaryAction = when {
    saved == null || saved.dataHash != dataHash || saved.body() == null -> SummaryAction.GENERATE
    seal && saved.sealedAt == null -> SummaryAction.SEAL
    else -> SummaryAction.SKIP
}

internal suspend fun autoConfig(load: suspend () -> ApiConfig): ApiConfig = try {
    load().let { if (it.key.isBlank() || it.networkUnavailable()) ApiConfig() else it }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) { ApiConfig() }

/** Never hold a write transaction across the network. Re-check inside the daily generation lock. */
suspend fun Ledger.autoSummary(date: LocalDate, seal: Boolean, load: suspend () -> ApiConfig): DailyArchive {
    val key = date.toString()
    val snapshot = db.withTransaction {
        val saved = db.journal().archive(key)
        when (summaryAction(saved, dayHash(key, dao.logsForDay(key)), seal)) {
            SummaryAction.SKIP -> null
            SummaryAction.SEAL -> {
                sealArchive(requireNotNull(saved))
                null
            }
            SummaryAction.GENERATE -> dayMetrics(date)
        }
    }
    if (snapshot != null) {
        try {
            val api = if (snapshot.samples == 0) ApiConfig() else autoConfig(load)
            val bounded = ApiConfig(api.baseUrl, api.key, api.model, api.unavailableReason, api.revision,
                api.preferNoThinking, api.networkUnavailable, api.callLimitSeconds.takeIf { it in 1..35L } ?: 35L)
            generateReport(snapshot, bounded, origin = if (seal) "close" else "bedtime", seal = seal)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A concurrent write or a failing credential store must not leave a missing day.
            generateReport(db.withTransaction { dayMetrics(date) }, ApiConfig(),
                origin = if (seal) "close" else "bedtime", seal = seal)
        }
    }
    return requireNotNull(db.journal().archive(key))
}
