package com.energy.ledger.domain

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EnergyEngineTest {
    private val engine = EnergyEngine
    private val midnight = LocalDateTime.of(2026, 1, 1, 0, 0)
    private val today = midnight.toLocalDate()
    private val work = Entry("work", 100, 60, "drain", 2, "linear", 18.0, 0.8, 0.1, 0.1)
    private val sleep = Entry("sleep", 1, 330, "restore", 2, "sleep_cap", 17.0, 0.45, 0.4, 0.15)
    private val nap = sleep.copy(id = "nap", startedAt = 200, durationMin = 25, curve = "inverted_u_recovery")
    private fun near(expected: Double, actual: Double) = assertEquals(expected, actual, 1e-8)

    @Test fun lateNightAndCutoffEdges() {
        val yesterday = LocalDate.of(2025, 12, 31)
        assertEquals(yesterday, engine.logicalDate(midnight.plusMinutes(90)))
        assertEquals(yesterday, engine.logicalDate(midnight.plusMinutes(239)))
        assertEquals(today, engine.logicalDate(midnight.plusMinutes(240)))
        assertEquals(today, engine.logicalDate(midnight, 0))
        assertEquals(yesterday, engine.logicalDate(midnight.plusHours(7), 480))
        assertFalse(engine.crossesCutoff(midnight.minusMinutes(1), midnight.plusMinutes(90)))
        assertTrue(engine.crossesCutoff(midnight.minusMinutes(1), midnight, 0))
    }

    @Test fun mainSleepStraddlingFourAMChangesOnlyNextDaysCeiling() {
        val start = midnight.plusHours(1)
        val end = start.plusMinutes(sleep.durationMin.toLong())
        assertTrue(engine.crossesCutoff(start, end))
        val activityDay = engine.logicalDate(start, end, false)
        val sleepDay = engine.logicalDate(start, end, true)
        assertEquals(today.minusDays(1), activityDay)
        assertEquals(today, sleepDay)
        val days = mapOf(activityDay to listOf(work), sleepDay to listOf(sleep, work))
        val yesterday = engine.replay(days.getValue(today.minusDays(1)))
        val next = engine.replay(days.getValue(today))
        near(100.0, yesterday.maxEnergy)
        near(82.0, yesterday.predictedEndEnergy)
        near(84.0, next.maxEnergy)
        near(84.0, next.lines.first().energyBefore)
        near(0.0, next.lines.first().deltaEnergy)
        near(0.0, next.totalRestore)
        near(66.0, next.predictedEndEnergy)
    }

    @Test fun sleepBoundsAndQuality() {
        val tiny = sleep.copy(durationMin = 100, feedbackTier = 1)
        val good = sleep.copy(id = "good", durationMin = 420, feedbackTier = 3)
        near(60.0, engine.replay(listOf(tiny)).maxEnergy)
        near(100.0, engine.replay(listOf(good)).maxEnergy)
        near(100.0, engine.replay(listOf(good, tiny)).maxEnergy)
        near(93.0, engine.replay(listOf(good.copy(feedbackTier = 1))).maxEnergy)
        assertNull(engine.replay(listOf(tiny.copy(isDeleted = true))).sleepDurationMin)
    }

    @Test fun durationCurves() {
        near(0.5, engine.durationFactor(30, "linear"))
        near(1.5, engine.durationFactor(90, "convex_fatigue"))
        near(2.62, engine.durationFactor(150, "convex_fatigue"))
        near(0.5, engine.durationFactor(10, "inverted_u_recovery"))
        for (min in 20..35) near(1.0, engine.durationFactor(min, "inverted_u_recovery"))
        val taper = (35..60).map { engine.durationFactor(it, "inverted_u_recovery") }
        assertTrue(taper.zipWithNext().all { (a, b) -> a > b })
        near(0.65, engine.durationFactor(90, "inverted_u_recovery"))
        near(0.5, engine.durationFactor(225, "sleep_cap"))
        near(1.0, engine.durationFactor(510, "sleep_cap"))
    }

    @Test fun lowEnergyAmplifiesDrainOnly() {
        near(1.28, engine.amplifier(19.99, "drain"))
        near(1.15, engine.amplifier(20.0, "drain"))
        near(1.15, engine.amplifier(34.99, "drain"))
        near(1.0, engine.amplifier(35.0, "drain"))
        near(1.0, engine.amplifier(1.0, "restore"))
        val result = engine.replay(listOf(work, nap), scale = 1.2)
        near(21.6, result.totalDrain)
        near(17.0, result.totalRestore)
    }

    @Test fun feedbackAccountsForFatigueAndDurationBeforeLearning() {
        val short = work.copy(durationMin = 30, feedbackTier = 3)
        val update = engine.learn(18.0, 18.0, 6.0, 38.0, 2, 0.0, short, 10.0)
        near(32.0, update.residual) // 32 / (0.5 * 1.28) - 18
        near(0.3, update.alpha)
        near(27.6, update.rate)
        near(9.6, update.emaAbsError)
        assertEquals(3, update.sampleCount)
        assertEquals("medium", update.confidence)
        val restore = engine.learn(17.0, 17.0, 5.0, 35.0, 3, 0.0, nap.copy(feedbackTier = 3), 10.0)
        near(0.18, restore.alpha)
        near(19.16, restore.rate)
    }

    @Test fun repeatedVeryTiredFeedbackCannotExceedRateMax() {
        val short = work.copy(durationMin = 5, feedbackTier = 3)
        var rate = 18.0
        var error = 0.0
        repeat(500) { count ->
            val update = engine.learn(rate, 18.0, 6.0, 38.0, count, error, short, 70.0)
            rate = update.rate
            error = update.emaAbsError
            assertTrue(rate in 6.0..38.0)
            assertTrue(error.isFinite())
        }
        near(38.0, rate)
        val easy = work.copy(durationMin = 300, feedbackTier = 1)
        near(6.0, engine.learn(6.0, 18.0, 6.0, 38.0, 4, 1.0, easy, 65.0).rate)
    }

    @Test fun highConfidenceNeedsBothSampleCountAndLowError() {
        assertEquals("low", engine.confidence(2, 0.0, 18.0))
        assertEquals("medium", engine.confidence(3, 0.0, 18.0))
        assertEquals("medium", engine.confidence(9, 0.0, 18.0))
        assertEquals("medium", engine.confidence(10, 4.51, 18.0))
        assertEquals("high", engine.confidence(10, 4.5, 18.0))
    }

    @Test fun softDeleteThenReplayMatchesOriginalSequence() {
        val last = work.copy(id = "last", startedAt = 300)
        val original = engine.replay(listOf(sleep, work, nap, last))
        val inserted = work.copy(id = "extra", startedAt = 150, durationMin = 215)
        val extra = engine.replay(listOf(last, work, sleep, inserted, nap))
        assertTrue(extra.predictedEndEnergy < original.predictedEndEnergy)
        val undone = engine.replay(listOf(last, work, sleep, inserted.copy(isDeleted = true), nap))
        assertEquals(original, undone)
        assertEquals(listOf("sleep", "work", "nap", "last"), undone.lines.map { it.id })
        assertEquals(original, engine.replay(listOf(nap, last, work, sleep)))
    }

    @Test fun clippingAndChannelTotalsReconcile() {
        val exhausted = work.copy(durationMin = 600)
        val result = engine.replay(listOf(sleep, exhausted, nap))
        near(84.0, result.totalDrain)
        near(17.0, result.totalRestore)
        near(17.0, result.predictedEndEnergy)
        result.lines.forEach {
            near(it.energyAfter - it.energyBefore, it.deltaEnergy)
            near(it.deltaEnergy, it.mentalDelta + it.physicalDelta + it.emotionalDelta)
        }
        near(0.0, engine.replay(listOf(nap)).totalRestore)
        near(100.0, engine.replay(emptyList()).predictedEndEnergy)
    }

    @Test fun sameStartUsesCreationOrderBeforeUuid() {
        val first = work.copy(id = "z", createdAt = 500L)
        val second = nap.copy(id = "a", startedAt = first.startedAt, createdAt = 501L)
        val result = engine.replay(listOf(second, first))
        assertEquals(listOf("z", "a"), result.lines.map { it.id })
        near(99.0, result.predictedEndEnergy)
    }

    @Test fun bedtimeBoundsAndDirection() {
        near(1.03, engine.calibrate(1.0, "higher_than_felt"))
        near(0.97, engine.calibrate(1.0, "lower_than_felt"))
        near(1.35, engine.calibrate(1.34, "higher_than_felt"))
        near(0.7, engine.calibrate(0.71, "lower_than_felt"))
        near(1.08, engine.calibrate(1.08, "accurate"))
        near(1.08, engine.calibrate(1.08, "skipped"))
    }

    @Test fun stageNeedsElapsedAndActiveDays() {
        assertEquals("cold_start", engine.stage(today, today.plusDays(6), 7))
        assertEquals("cold_start", engine.stage(today, today.plusDays(29), 7))
        assertEquals("cold_start", engine.stage(today, today, 30))
        assertEquals("calibrating", engine.stage(today, today.plusDays(7), 8))
        assertEquals("calibrating", engine.stage(today, today.plusDays(30), 29))
        assertEquals("mature", engine.stage(today, today.plusDays(29), 30))
    }
}
