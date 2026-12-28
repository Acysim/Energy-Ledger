package com.energy.ledger.data

import com.energy.ledger.ui.energyWord
import com.energy.ledger.ui.dialInk
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HealthPolicyTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val day = LocalDate.of(2026, 12, 26)
    private fun at(h: Int, m: Int = 0) = day.atTime(h, m).epoch(zone)
    private val now = at(19)
    private val window = HealthWindow(now, 240, 7, zone)
    private val prefs = HealthPrefs(connect = true, background = true, counter = true)

    @Test fun unavailableOutdatedDeniedAndBackgroundGatesAreIndependent() {
        val grants = setOf(Metric.SLEEP, Metric.HRV)
        val ok = HealthAccess(HealthService.AVAILABLE, grants, true, true, true, true)
        for (access in listOf(ok.copy(service = HealthService.UNAVAILABLE),
                ok.copy(service = HealthService.UPDATE_REQUIRED), ok.copy(grants = emptySet()))) {
            assertTrue(access.readable(prefs, false).isEmpty())
            assertTrue(access.readable(prefs, true).isEmpty())
            assertTrue(access.useCounter(prefs))
        }
        assertTrue(ok.readable(HealthPrefs(), false).isEmpty())
        assertFalse(ok.useCounter(HealthPrefs()))
        assertEquals(setOf(Metric.HRV), ok.readable(prefs.copy(metrics = setOf(Metric.HRV)), false))
        assertEquals(grants, ok.readable(prefs, true))
        assertTrue(ok.copy(backgroundGranted = false).readable(prefs, true).isEmpty())
        assertTrue(ok.copy(supportsBackground = false).readable(prefs, true).isEmpty())
        assertTrue(ok.readable(prefs.copy(background = false), true).isEmpty())
        assertFalse(ok.copy(counterGranted = false).useCounter(prefs))
        assertFalse(ok.copy(grants = setOf(Metric.STEPS), backgroundGranted = false).useCounter(prefs))
        assertFalse(ok.useCounter(prefs.copy(metrics = grants)))
    }

    @Test fun wakingAssignsTheWholeMainSleepEvenAtCustomBoundaries() {
        val start = day.minusDays(1).atTime(21, 55).epoch(zone)
        for (cut in listOf(0, 240, 297, 480)) {
            val w = window.copy(cutoff = cut)
            val boundary = w.boundary(day)
            assertEquals(day.minusDays(1), w.morning(start, boundary - 1))
            assertEquals(day, w.morning(start, boundary))
        }
        val valid = HealthNight("watch", start, at(7), deep = 62, light = 250, rem = 91, awake = 25)
        val input = HealthBatch(nights = listOf(valid, valid.copy(id = "nap", start = at(13), end = at(14)),
            HealthNight("later", at(14), at(18)), valid.copy(id = "future", end = at(22)),
            valid.copy(id = "bad", awake = 2000)))
        assertEquals(mapOf(day to valid), input.mainNights(window))
        assertEquals(520, valid.minutes)
    }

    @Test fun windowsUseLocalDaysEvenWhenClocksChange() {
        val ny = ZoneId.of("America/New_York")
        val march = LocalDate.parse("2026-03-08")
        val w = HealthWindow(march.atTime(12, 0).epoch(ny), 240, 14, ny)
        assertEquals(14, w.dates.size)
        assertEquals(23 * 3600000L, w.boundary(march) - w.boundary(march.minusDays(1)))
        assertEquals(march.minusDays(13), w.day(w.since))
    }

    @Test fun awakeTimeDoesNotQualifyAShortNapAsMainSleep() {
        val inBed = HealthNight("rest", now - 180 * 60000L, now, awake = 30)
        assertTrue(inBed.valid(now))
        assertFalse(inBed.copy(awake = 31).valid(now))
        assertFalse(inBed.copy(awake = 179).valid(now))
    }

    @Test fun sevenDayDemoPreservesMissingValuesAndExerciseDeduplication() = runBlocking {
        val source: HealthDataSource = Seed.healthSource()
        val data = source.read(window, Metric.entries.toSet(), null)
        assertEquals(7, data.mainNights(window).size)
        assertEquals(7, data.measures.size)
        assertTrue(data.measures.values.any { it.hrv == null })
        assertTrue(data.measures.values.any { it.heart == null })
        val sport = data.exercises.first()
        val duplicates = data.copy(exercises = data.exercises + sport + sport.copy(id = "second-phone") +
            sport.copy(id = "broken", end = sport.start - 1))
        assertEquals(4, duplicates.exercisesByDay(window).values.flatten().size)
    }

    @Test fun baselineExcludesTodayAndAveragesOnlyObservedDays() {
        val rows = (0..7).map { i ->
            HealthSnapshot(day.minusDays(i.toLong()).toString(), HEALTH_CONNECT, now,
                sleepMin = if (i == 4) null else if (i < 2) 390 else 480,
                steps = if (i == 1) null else i * 1000L, restingBpm = if (i == 0) 71 else 60,
                heartBpm = 77, hrvMs = if (i == 5) null else 39.0)
        }
        val week = bodyWeek(rows + rows.last(), day)
        assertEquals(7, week.rows.size)
        assertEquals(450, week.meanSleep)
        assertEquals(120, week.debt)
        assertEquals(3333, week.meanSteps)
        assertEquals(60.0, week.restingBaseline)
        assertEquals(77.0, week.heartBaseline)
        assertEquals(39.0, week.hrvBaseline)
        assertEquals(11, week.restingDelta)
        assertTrue(week.elevated && week.shortNights)
        assertNull(bodyWeek(rows.take(2), day).restingBaseline)
        assertFalse(bodyWeek(rows.filterIndexed { i, _ -> i != 1 }, day).shortNights)
        assertNull(bodyWeek(emptyList(), day).meanSteps)
        assertNull(bodyWeek(emptyList(), day).meanSleep)
    }

    @Test fun isolatedCounterNeverCountsTheDeviceLifetimeAndRebaselinesOnRebootOrNewDay() {
        val sample = CounterReading(43_200, 4)
        val key = day.toString()
        assertEquals(0L, countedSteps(null, key, sample))
        val old = HealthSnapshot(key, HARDWARE, now, steps = 300, stepSource = HARDWARE,
            lastCounter = 42_700, counterBoot = 4)
        assertEquals(800L, countedSteps(old, key, sample))
        assertEquals(300L, countedSteps(old, key, sample.copy(total = 9)))
        assertEquals(300L, countedSteps(old, key, sample.copy(boot = 5)))
        assertEquals(0L, countedSteps(old, day.plusDays(1).toString(), sample))
        assertEquals(0L, countedSteps(old.copy(stepSource = HEALTH_CONNECT), key, sample))
        assertEquals(300L, countedSteps(old.copy(lastCounter = null), key, sample))
    }

    @Test fun sampleDaysCannotContributeToPersonalBaselinesOrRetriggerAfterViewing() {
        val demo = window.dates.map { HealthSnapshot(it.toString(), DEMO_HEALTH, now, restingBpm = 54) }
        val real = HealthSnapshot(day.toString(), HEALTH_CONNECT, now, restingBpm = 71)
        assertEquals(7, bodyWeek(demo, day).rows.size)
        val week = bodyWeek(demo + real, day)
        assertEquals(listOf(real), week.rows)
        assertNull(week.restingBaseline)
        assertFalse(week.elevated)
        assertFalse(showBodyRecap(listOf(real), now, 0))
        assertTrue(showBodyRecap(demo, now, 0))
        assertFalse(showBodyRecap(demo, now + 1000L, now))
    }

    @Test fun quietRemindersAreBoundedByRecencyAndNeverFireForOrdinarySteps() {
        val key = day.toString()
        val rows = window.dates.map { HealthSnapshot(it.toString(), HEALTH_CONNECT, now, steps = 6200) }
        val week = bodyWeek(rows, day)
        val workout = HealthReceipt("ride", now - 20 * 60000, now, key, "骑行", "suggested", now)
        fun notice(w: BodyWeek = week, slot: HealthReceipt? = null, ago: Long = 0L) =
            bodyNotice(w, Metric.entries.toSet(), slot, key, now, now - ago)
        assertNull(notice())
        assertNull(notice(slot = workout.copy(start = workout.start + 1)))
        assertNull(notice(slot = workout.copy(state = "ignored")))
        assertNull(notice(slot = workout.copy(end = now - 7200001, start = now - 11_000_000)))
        assertEquals(workout.token(), notice(slot = workout)?.token)
        assertEquals("rest", notice(week.copy(shortNights = true))?.kind)
        assertEquals("rest", notice(week.copy(restingDelta = 7))?.kind)
        assertNull(notice(week.copy(restingDelta = 6)))
        assertNull(notice(ago = 3 * 86400000L - 1))
        assertEquals("recap", notice(ago = 3 * 86400000L)?.kind)
        assertNull(notice(week.copy(rows = rows.take(1)), ago = 4 * 86400000L))
        assertFalse(showBodyRecap(rows.take(1), now, now - 1))
        assertTrue(showBodyRecap(rows, now, now - 1))
        assertTrue(showBodyRecap(rows.take(1), now, now - 2 * 86400000L))
        val p = ReminderPrefs()
        assertFalse(canNotify(Scene.HEALTH, p, NoticeHistory(lastAt = now - 59 * 60000L), "w", now, zone))
        assertFalse(canNotify(Scene.HEALTH, p, NoticeHistory(count = p.dailyLimit), "w", now, zone))
        assertFalse(canNotify(Scene.HEALTH, p, NoticeHistory(), "w", at(23, 30), zone))
        assertTrue(canNotify(Scene.HEALTH, p, NoticeHistory(), "w", now, zone))
    }

    @Test fun semanticLevelsAndThreeColorBandsUseExactBoundaries() {
        assertEquals(listOf("告急", "偏低", "稳态", "稳态", "充沛", "满血"),
            listOf(0f,.15f,.30f,.69f,.70f,1f).map(::energyWord))
        assertNotEquals(dialInk(.2999f), dialInk(.30f))
        assertNotEquals(dialInk(.6999f), dialInk(.70f))
        assertEquals(dialInk(.99f), dialInk(.70f))
    }
}
