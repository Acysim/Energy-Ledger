package com.energy.ledger.data

import java.time.LocalDate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ReportTest {
    @Test fun reportsExcludeAppNamesAndRejectFabricatedValues() {
        val row = logs.first().copy(packageName = "org.example.hidden", activityNameSnapshot = "敏感应用")
        val m = metrics("daily", today, profile, days, listOf(row))
        assertFalse(m.json.contains("org.example"))
        assertFalse(m.json.contains("敏感应用"))
        assertThrows(IllegalArgumentException::class.java) {
            safeNarrative(m, Json.encodeToString(localNarrative(m).copy(headline = "今天结余八十点")))
        }
    }
    private val today = LocalDate.of(2026, 5, 30)
    private val profile = Profile(onboardingStartDate = "2026-05-01")
    private val days = (0..29).map {
        DailyState(today.minusDays(it.toLong()).toString(), sleepDurationMin = 420 - it,
            totalDrain = 10.0 + it, predictedEndEnergy = 90.0 - it)
    }
    private val logs = days.mapIndexed { i, d ->
        EnergyLog(logicalDate = d.logicalDate, activityId = "test", activityNameSnapshot = "阅读",
            polarity = "drain", feedbackTier = 2, startedAt = i.toLong(), endedAt = i + 60000L,
            durationMin = 1, deltaEnergy = -d.totalDrain)
    }

    @Test fun onlyActiveDaysUnlockReports() {
        val seven = logs.take(7) + logs[7].copy(isDeleted = true)
        assertThrows(IllegalArgumentException::class.java) { metrics("weekly", today, profile, days, seven) }
        val week = metrics("weekly", today, profile, days, logs.take(8))
        assertEquals(7, week.samples)
        assertEquals("calibrating", week.stage)
        assertThrows(IllegalArgumentException::class.java) { metrics("monthly", today, profile, days, logs.take(29)) }
        val month = localNarrative(metrics("monthly", today, profile, days, logs))
        assertTrue(month.alert.contains("相关系数"))
        assertTrue(month.suggestions.single().contains("置信区间"))
    }

    @Test fun hashTracksAggregateChangesAndIgnoresOrderAndNotes() {
        val month = metrics("monthly", today, profile, days, logs)
        val reordered = metrics("monthly", today, profile, days.reversed(), logs.reversed().map { it.copy(note = "私密备注") })
        assertEquals(month.hash, reordered.hash)
        assertFalse(reordered.json.contains("私密备注"))
        val edited = days.drop(1) + days.first().copy(totalDrain = 17.0)
        assertNotEquals(month.hash, metrics("monthly", today, profile, edited, logs).hash)
    }

    @Test fun modelCannotOverwriteLocalCalculations() {
        val m = metrics("weekly", today, profile, days, logs)
        val base = localNarrative(m)
        val tampered = base.copy(headline = "留点休息时间", breakdown = Breakdown(emptyList(), "恢复 999"),
            alert = "虚构趋势", suggestions = listOf("适当休息"), uncertainty = "", disclaimer = "")
        val safe = safeNarrative(m, Json.encodeToString(tampered))
        assertEquals(base.breakdown, safe.breakdown)
        assertEquals(MEDICAL_NOTE, safe.disclaimer)
        assertEquals(base.alert, safe.alert)
        assertEquals(base.uncertainty, safe.uncertainty)
        val cold = metrics("daily", today, profile, days, logs.take(1))
        assertEquals(localNarrative(cold), safeNarrative(cold, Json.encodeToString(tampered)))
        assertThrows(IllegalArgumentException::class.java) {
            safeNarrative(m, Json.encodeToString(tampered.copy(headline = "余 999")))
        }
    }
}
