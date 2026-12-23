package com.energy.ledger.data

import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class DayRhythmTest {
    private val date = LocalDate.of(2026, 12, 23)
    private val midnight = date.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
    private fun night(start: Int, minutes: Int) = EnergyLog(
        logicalDate = date.toString(), activityId = "sleep", activityNameSnapshot = "主睡眠",
        polarity = "restore", feedbackTier = 2, startedAt = midnight + start * 60000L,
        endedAt = midnight + (start + minutes) * 60000L, durationMin = minutes, source = "auto_sleep"
    )

    @Test fun comparisonExcludesTodayAndMissingOrOlderNights() {
        fun state(ago: Long, minutes: Int?) = DailyState(date.minusDays(ago).toString(), sleepDurationMin = minutes)
        val days = listOf(state(14, 390), state(1, 400), state(0, 254), state(15, 120), state(3, null))
        assertNull(usualSleepDifference(date, 254, days))
        assertEquals(-142, usualSleepDifference(date, 254, days + state(5, 398)))
        assertEquals(35, usualSleepDifference(date, 431, days + state(5, 398)))
    }

    @Test fun calendarChartIncludesPriorLogicalDaysPhoneUsageAndLongestSleep() {
        val sleep = night(296, 254)
        val phone = night(60, 30).copy(logicalDate = date.minusDays(1).toString(),
            activityId = "video", source = "auto_screen_time")
        val result = dayRhythm(date, listOf(sleep, phone, night(0, 100), night(1, 400).copy(isDeleted = true)), "sleep", ZoneOffset.UTC)
        assertEquals(sleep, result.sleep)
        assertEquals(listOf(RhythmKind.RESTORE, RhythmKind.SLEEP), result.parts.map { it.kind })
        assertEquals(1f / 24, result.parts.first().start, 0.0001f)
        assertEquals(296f / 1440, result.parts.last().start, 0.0001f)
        assertEquals(550f / 1440, result.parts.last().end, 0.0001f)
    }

    @Test fun crossingMidnightClipsDisplayWithoutChangingNetDuration() {
        val sleep = night(-60, 480).copy(durationMin = 472)
        val result = dayRhythm(date, listOf(sleep), "sleep", ZoneOffset.UTC)
        assertEquals(472, result.sleep?.durationMin)
        assertEquals(0f, result.parts.single().start, 0f)
        assertEquals(7f / 24, result.parts.single().end, 0.0001f)
    }
    private fun screen(start: Int, minutes: Int, polarity: String = "drain") = night(start, minutes)
        .copy(activityId = "video", source = "auto_screen_time", packageName = "example.video", polarity = polarity)

    private val rule = AppEnergyRule("example.video", "视频", "video", "video", "restore", 12.0)

    @Test fun splitAutomaticReversalAtFourEvenWhenNetBookedAsRecovery() {
        val session = screen(210, 60, "restore")
        val result = dayRhythm(date, listOf(session), "sleep", ZoneOffset.UTC, listOf(rule))
        assertEquals(listOf(
            RhythmPart(RhythmKind.NIGHT_DRAIN, 210f / 1440, 4f / 24),
            RhythmPart(RhythmKind.RESTORE, 4f / 24, 270f / 1440)
        ), result.parts)
        assertFalse(result.isSleepAt(4f / 24))
    }

    @Test fun manualEditsAndOrdinaryNightConsumptionKeepTheirPostedPolarity() {
        val logs = listOf(
            screen(30, 45).copy(isUserOverridden = true),
            screen(75, 15).copy(packageName = "other"),
            screen(100, 30, "restore").copy(isUserOverridden = true),
            night(400, 30).copy(activityId = "study", source = "quick_tap", polarity = "drain"),
            night(430, 20).copy(activityId = "walk", source = "manual_form")
        )
        val result = dayRhythm(date, logs, "sleep", ZoneOffset.UTC, listOf(rule))
        assertEquals(listOf(RhythmKind.DRAIN, RhythmKind.RESTORE, RhythmKind.DRAIN, RhythmKind.RESTORE),
            result.parts.map { it.kind })
        assertEquals(90f / 1440, result.parts.first().end, 0.0001f)
        val disabled = dayRhythm(date, listOf(screen(0, 60, "restore")), "sleep", ZoneOffset.UTC,
            listOf(rule.copy(lateNightFlipDrain = false)))
        assertEquals(RhythmKind.RESTORE, disabled.parts.single().kind)
    }

    @Test fun sleepingWinsOverOverlappingActivityAndTheEndBelongsToTheNextSegment() {
        val logs = listOf(screen(0, 600), night(60, 480), screen(180, 60, "restore"))
        val result = dayRhythm(date, logs, "sleep", ZoneOffset.UTC)
        assertEquals(result, dayRhythm(date, logs.reversed(), "sleep", ZoneOffset.UTC))
        assertEquals(listOf(RhythmKind.DRAIN, RhythmKind.SLEEP, RhythmKind.DRAIN), result.parts.map { it.kind })
        assertFalse(result.isSleepAt(0f))
        assertTrue(result.isSleepAt(1f / 24))
        assertTrue(result.isSleepAt(3f / 24))
        assertFalse(result.isSleepAt(9f / 24))
        assertFalse(result.isSleepAt(1f))
        assertTrue(result.parts.zipWithNext().all { (left, right) -> left.end <= right.start })
    }
}
