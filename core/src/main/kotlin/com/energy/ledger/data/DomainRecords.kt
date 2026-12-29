package com.energy.ledger.data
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

fun EnergyLog.entry(a: Activity) = Entry(
    id, startedAt, durationMin, polarity, feedbackTier, if (source == "auto_screen_time") "linear" else a.durationCurveType,
    usedRatePerHour, a.mentalWeight, a.physicalWeight, a.emotionalWeight, isDeleted, createdAt
)

fun ActivityModel.initial(now: Long) = copy(
    learnedRatePerHour = priorRatePerHour, emaAlpha = 0.30, emaAbsError = 0.0, sampleCount = 0,
    confidenceLevel = "low", lastCalibratedAt = null, updatedAt = now
)
