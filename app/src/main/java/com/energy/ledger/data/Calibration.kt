package com.energy.ledger.data

import androidx.room.withTransaction
import com.energy.ledger.domain.EnergyEngine
import java.time.LocalDate
import java.time.LocalDateTime

suspend fun Ledger.calibrate(date: LocalDate, status: String) = db.withTransaction {
    require(status in setOf("higher_than_felt", "lower_than_felt", "accurate", "skipped"))
    val profile = requireNotNull(dao.profile())
    require(EnergyEngine.logicalDate(LocalDateTime.now(), profile.dayCutoffMinutes) == date) { "日切已更新，请重新校准" }
    val day = dao.day(date.toString()) ?: DailyState(date.toString())
    val now = System.currentTimeMillis()
    // Replacing an answer always starts from the prior day's scale.
    val original = dao.scaleBefore(day.logicalDate) ?: 1.0
    val scale = EnergyEngine.calibrate(original, status)
    dao.putDays(listOf(day.copy(calibrationStatus = status, calibratedAt = now, updatedAt = now)))
    dao.putProfile(profile.copy(globalDrainScale = scale, updatedAt = now))
    dao.putEvents(listOf(CalibrationEvent(triggerType = "bedtime_calibration", logicalDate = day.logicalDate,
        oldValue = profile.globalDrainScale, newValue = scale)))
}

suspend fun Ledger.resetModel(model: ActivityModel, date: LocalDate) = db.withTransaction {
    val now = System.currentTimeMillis()
    val current = requireNotNull(dao.model(model.activityId, model.polarity))
    dao.putModels(listOf(current.initial(now)))
    dao.putEvents(listOf(CalibrationEvent(triggerType = "manual_reset", logicalDate = date.toString(),
        activityId = current.activityId, polarity = current.polarity, oldValue = current.learnedRatePerHour,
        newValue = current.priorRatePerHour, createdAt = now)))
}

suspend fun Ledger.cutoff(minutes: Int) = db.withTransaction {
    require(minutes in 0..480) { "请选择 00:00 至 08:00 之间的时间" }
    val p = requireNotNull(dao.profile())
    dao.putProfile(p.copy(dayCutoffMinutes = minutes, updatedAt = System.currentTimeMillis()))
}
