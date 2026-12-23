package com.energy.ledger.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenSummaryTest {
    private val date = "2026-12-22"
    private fun slice(pkg: String, minutes: Int, delta: Double) = EnergyLog(
        logicalDate = date, activityId = "a", activityNameSnapshot = "娱乐",
        polarity = if (delta < 0) "drain" else "restore", feedbackTier = 2,
        startedAt = 1, endedAt = 1 + minutes * 60000L, durationMin = minutes,
        source = "auto_screen_time", packageName = pkg, usedRatePerHour = 3.0,
        energyBefore = 50.0, energyAfter = 50.0 + delta, deltaEnergy = delta
    )
    @Test fun totalsUsePostedNetEnergyAndSortAfterCombiningAppVisits() {
        val rows = listOf(slice("b", 100, -4.5), slice("a", 60, -12.0), slice("c", 10, 1.0),
            slice("a", 75, 5.0).copy(isUserOverridden = true),
            slice("b", 120, -4.0).copy(isDeleted = true),
            slice("b", 120, -4.0).copy(logicalDate = "2026-12-21"),
            slice("a", 30, 4.0).copy(source = "manual_form"))
        val expected = listOf(ScreenSummary("a", 135, 2, -7.0), ScreenSummary("b", 100, 1, -4.5),
            ScreenSummary("c", 10, 1, 1.0))
        assertEquals(expected, screenSummaries(rows, date))
        assertEquals(expected, screenSummaries(rows.reversed(), date))
    }
}
