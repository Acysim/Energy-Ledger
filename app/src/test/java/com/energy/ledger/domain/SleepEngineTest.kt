package com.energy.ledger.domain

import com.energy.ledger.domain.SignalKind.*
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class SleepEngineTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val day = LocalDate.of(2026, 12, 22)
    private fun at(hour: Int, min: Int = 0, offset: Long = 0) =
        day.plusDays(offset).atTime(hour, min).atZone(zone).toInstant().toEpochMilli()

    @Test fun eightMinuteNightWakeMergesAndRebuildsTodaysCeiling() {
        val events = listOf(
            Signal(at(0, 20), OFF), Signal(at(0, 20), POWER_ON), Signal(at(3, 10), ON),
            Signal(at(3, 10), UNLOCK), Signal(at(3, 18), OFF), Signal(at(7, 50), POWER_OFF),
            Signal(at(7, 50), UNLOCK)
        )
        val rest = SleepEngine.infer(events, at(7, 50), buffer = 10, zone = zone).single()
        assertEquals(at(0, 20), rest.bedAt)
        assertEquals(at(0, 30), rest.start)
        assertEquals(at(7, 50), rest.end)
        assertEquals(1, rest.wakes)
        assertEquals(8, rest.awakeMinutes)
        assertEquals(432, rest.minutes)
        assertFalse(rest.nap)
        val plain = SleepEngine.infer(events.filterNot { it.kind == POWER_ON }, at(8), zone = zone).single()
        assertTrue(rest.confidence > plain.confidence)
        assertEquals(day, EnergyEngine.logicalDate(day.atTime(0, 30), day.atTime(7, 50), true))
        val entry = Entry("sleep", rest.start, rest.minutes, "restore", 3, "sleep_cap", 17.0, 0.45, 0.4, 0.15)
        val replay = EnergyEngine.replay(listOf(entry))
        assertEquals(100.0, replay.maxEnergy, 0.0)
        assertEquals(rest.minutes, replay.sleepDurationMin)
        assertEquals(0.0, replay.totalRestore, 0.0)
    }

    @Test fun doNotCommitBriefUnlockBeforeRestOfNightIsKnown() {
        val events = listOf(Signal(at(23, offset = -1), OFF), Signal(at(3), UNLOCK),
            Signal(at(3, 15), OFF), Signal(at(4), UNLOCK), Signal(at(4, 2), OFF),
            Signal(at(7), UNLOCK), Signal(at(7, 2), INTERACTION))
        for (now in listOf(at(3, 5), at(3, 55), at(4, 1), at(4, 47), at(7, 1))) {
            assertTrue(SleepEngine.infer(events, now, zone = zone).isEmpty())
        }
        val rest = SleepEngine.infer(events, at(7, 20), zone = zone).single()
        assertEquals(2, rest.wakes)
        assertEquals(17, rest.awakeMinutes)
        assertEquals(463, rest.minutes)
    }

    @Test fun screenOnAloneCannotWakeButPairedSignalsCan() {
        val basic = listOf(Signal(at(0), OFF), Signal(at(7), ON))
        assertTrue(SleepEngine.infer(basic, at(8), zone = zone).isEmpty())
        val normal = basic + Signal(at(7), UNLOCK)
        assertTrue(SleepEngine.infer(normal, at(7, 3), zone = zone).isEmpty())
        assertEquals(at(7), SleepEngine.infer(normal + Signal(at(7, 2), INTERACTION), at(7, 4), zone = zone).single().end)
        val alarm = basic + Signal(at(6, 58), ALARM) + Signal(at(7), UNLOCK)
        assertEquals(at(7), SleepEngine.infer(alarm, at(7), zone = zone).single().end)
        val unplug = listOf(Signal(at(0), OFF), Signal(at(7), POWER_OFF), Signal(at(7, 1), MOTION))
        assertEquals(at(7, 1), SleepEngine.infer(unplug, at(7, 1), zone = zone).single().end)
        assertTrue(SleepEngine.infer(unplug.drop(1) + Signal(at(5), OFF), at(8), zone = zone).isEmpty())
    }

    @Test fun napsRequireDaytimeUsageOnBothSidesAndAreOptIn() {
        val events = listOf(Signal(at(12), UNLOCK), Signal(at(12, 30), OFF), Signal(at(12, 50), ON),
            Signal(at(13), OFF), Signal(at(13, 19), ON), Signal(at(14, 30), OFF),
            Signal(at(16, 30), UNLOCK))
        assertTrue(SleepEngine.infer(events, at(17), zone = zone).isEmpty())
        val result = SleepEngine.infer(events, at(17), naps = true, zone = zone)
        assertEquals(listOf(20, 120), result.map { it.minutes })
        assertTrue(result.all { it.nap })
        assertTrue(SleepEngine.infer(events.drop(1).take(2), at(17), naps = true, zone = zone).isEmpty())
        assertTrue(SleepEngine.infer(events.take(2), at(13), naps = true, zone = zone).isEmpty())
    }

    @Test fun customDaytimeWindowSupportsShiftWorkAndMultipleDays() {
        val events = listOf(-1L, 0L).flatMap {
            listOf(Signal(at(11, 30, it), OFF), Signal(at(18, offset = it), UNLOCK),
                Signal(at(18, 3, it), INTERACTION))
        }
        assertTrue(SleepEngine.infer(events, at(19), zone = zone).isEmpty())
        val rests = SleepEngine.infer(events, at(19), 600, 1200, buffer = 0, zone = zone)
        assertEquals(listOf(390, 390), rests.map { it.minutes })
    }

    @Test fun lateSleepWithOnlyForegroundEventsUpdatesTheSameDayCeiling() {
        val events = buildList {
            for (m in 0 until 296 step 4) {
                add(Signal(at(0) + m * MINUTE_MS, RESUME, "video"))
                add(Signal(at(0) + (m + 4) * MINUTE_MS, PAUSE, "video"))
            }
            add(Signal(at(9, 10), RESUME, "chat"))
            add(Signal(at(9, 20), PAUSE, "chat"))
        }
        assertTrue(SleepEngine.infer(events, at(9, 11), zone = zone).isEmpty())
        val rest = SleepEngine.infer(events.reversed(), at(9, 20), zone = zone).single()
        assertFalse(rest.nap)
        assertEquals(at(4, 56), rest.bedAt)
        assertEquals(rest.bedAt, rest.start)
        assertEquals(at(9, 10), rest.end)
        assertEquals(254, rest.minutes)
        assertEquals(day, EnergyEngine.logicalDate(day.atTime(4, 56), day.atTime(9, 10), true))
        val sleep = Entry("main_sleep", rest.start, rest.minutes, "restore", 1, "sleep_cap", 17.0, 0.45, 0.4, 0.15)
        val replay = EnergyEngine.replay(listOf(sleep))
        assertEquals(254, replay.sleepDurationMin)
        assertEquals(60.0, replay.maxEnergy, 0.0)
    }

    @Test fun shortUnlockBetweenTwoGapsCanBeMergedWithoutScreenOff() {
        val events = listOf(Signal(at(1), PAUSE), Signal(at(2, 45), INTERACTION),
            Signal(at(3), PAUSE), Signal(at(3, 45), RESUME), Signal(at(3, 47), INTERACTION))
        val rest = SleepEngine.infer(events, at(4), zone = zone).single()
        assertEquals(at(1), rest.start)
        assertEquals(150, rest.minutes)
        assertEquals(15, rest.awakeMinutes)
        assertEquals(1, rest.wakes)
        val tooLong = events.toMutableList().also { it[1] = Signal(at(2, 44), INTERACTION) }
        assertTrue(SleepEngine.infer(tooLong, at(4), zone = zone).isEmpty())
    }

    @Test fun longestCompletedGapWinsAndAnAfternoonWakeIsOutsideTheWindow() {
        val events = listOf(Signal(at(20, offset = -1), PAUSE), Signal(at(23, offset = -1), UNLOCK),
            Signal(at(4, 56), PAUSE), Signal(at(9, 10), RESUME), Signal(at(9, 13), PAUSE))
        val active = events + (0..350 step 10).map {
            Signal(at(23, offset = -1) + it * MINUTE_MS, INTERACTION)
        }
        val rest = SleepEngine.infer(active, at(17), zone = zone).single()
        assertEquals(at(4, 56), rest.start)
        assertEquals(254, rest.minutes)
        val shift = listOf(Signal(at(10), PAUSE), Signal(at(14, 1), RESUME), Signal(at(14, 3), PAUSE))
        assertTrue(SleepEngine.infer(shift, at(15), zone = zone).isEmpty())
    }
}
