package com.energy.ledger.data

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PersonalHistoryTest {
    private val today = LocalDate.of(2024, 3, 1)
    private val now = today.atTime(18, 0).epoch()
    private val profile = Profile(onboardingStartDate = today.minusDays(60).toString())

    private fun log(name: String, delta: Double, ago: Long = 0) = EnergyLog(
        logicalDate = today.minusDays(ago).toString(), activityId = name, activityNameSnapshot = name,
        polarity = if (delta < 0) "drain" else "restore", feedbackTier = 2,
        startedAt = now - ago * 86_400_000 - 1_800_000, endedAt = now - ago * 86_400_000,
        durationMin = 30, deltaEnergy = delta, mentalDelta = delta / 2, physicalDelta = delta / 4,
        emotionalDelta = delta / 4, usedRatePerHour = 18.0
    )

    @Test fun dateAndTextTermsMatchAcrossFieldsAndKeepTheStoredCutoff() {
        val row = log("旧名", -4.0, 1).copy(note = "复习 Unit 2", source = "auto_screen_time",
            packageName = "local.sample", startedAt = today.atTime(2, 0).epoch(), endedAt = today.atTime(2, 30).epoch())
        val rows = listOf(row, log("备考", 2.0), row.copy(isDeleted = true),
            row.copy(startedAt = now+1, endedAt = now + 2000), row.copy(logicalDate = "2024-03-02"))
        for (whenText in listOf("2月29日", "2024/2/29", "2.29", "2024-02-29")) {
            val result = searchLogs(rows, today, now, "$whenText　备考  屏幕时间 VIDEO unit 旧名",
                appLabels = mapOf("local.sample" to "Video"), activityNames = mapOf("旧名" to "备考"))
            assertEquals(listOf(row), result.rows)
            assertEquals(30L, result.minutes)
        }
        assertEquals(2, searchLogs(rows, today, now).rows.size)
        assertTrue(searchLogs(rows, today, now, "2023/2/29").rows.isEmpty())
    }

    @Test fun windowIsInclusiveAndPagedResultsHaveConsistentTotals() {
        val rows = (0L..30L).map { log("日报", when (it) { 0L -> 1.5; 1L -> 0.0; else -> -2.0 }, it) }
        val month = searchLogs(rows.reversed(), today, now, window = LogWindow.MONTH)
        assertEquals(3, month.pages)
        assertEquals(rows.take(30), (0..2).flatMap { month.page(it) })
        assertTrue(month.page(-1).isEmpty() && month.page(3).isEmpty())
        assertEquals(900L, month.minutes)
        assertEquals(56.0, month.drain, 0.0)
        assertEquals(1.5, month.restore, 0.0)
        assertEquals(5, searchLogs(rows, today, now, window = LogWindow.WEEK, change = LogChange.DRAIN).rows.size)
        assertEquals(listOf(rows[1]), searchLogs(rows, today, now, change = LogChange.FLAT).rows)
        assertEquals(listOf(rows[0]), searchLogs(rows, today, now, change = LogChange.RESTORE).rows)
    }

    @Test fun allocationsReconcileAndGroupByAppUsingActualCappedGains() {
        val first = log("娱乐", -8.0, 6).copy(packageName = "local.video")
        val last = log("视频", -4.0).copy(packageName = "local.video")
        val gain = log("散步", 2.0).copy(energyBefore = 98.0, energyAfter = 100.0)
        val logs = listOf(first, last, gain, log("工作", -10.0), log("过期", -99.0, 7),
            first.copy(isDeleted = true), last.copy(startedAt = now + 1, endedAt = now + 1000),
            log("满血休息", 0.0), log("主睡眠", 0.0))
        val week = energyBreakdown(logs, today, 7, mapOf("local.video" to "视频站"), now = now)
        assertEquals(4, week.entries)
        assertEquals(2, week.days)
        assertEquals(-20.0, week.channels.sumOf { it.net }, 1e-9)
        assertEquals(2.0, week.channels.sumOf { it.restored }, 1e-9)
        assertEquals(Contribution("视频站", 6.0), week.channels[0].largestCost)
        assertEquals(Contribution("散步", .5), week.channels[1].largestGain)
        assertEquals(3, energyBreakdown(logs, today, 1, now = now).entries)
        assertEquals(5, energyBreakdown(logs, today, 30, now = now).entries)
    }

    @Test fun mainSleepAloneNeverClaimsAHighEnergyDayOrAStreakButNapsCount() {
        val nights = (0L..6L).map { log("custom-id", 0.0, it).copy(activityNameSnapshot = "夜间休息") }
        val ids = setOf("custom-id")
        val states = nights.map { DailyState(it.logicalDate, sleepDurationMin = 440) }
        val stats = insights(today, 7, states, nights, sleepIds = ids)
        assertEquals(0, stats.days)
        assertNull(stats.peak)
        assertTrue(observedDates(nights.map { it.copy(source = HEALTH_SLEEP) }, today).isEmpty())
        val badges = earnedBadges(states, nights, mapOf("custom-id" to "main_sleep"), emptySet())
        assertTrue("full" in badges)
        assertFalse("steady" in badges)
        val naps = nights.mapIndexed { i, _ -> log("午休", 0.0, i.toLong()).copy(source = "auto_sleep") }
        assertTrue("steady" in earnedBadges(states, nights + naps, mapOf("custom-id" to "main_sleep"), emptySet()))
        fun week(logs: List<EnergyLog>) = metrics("weekly", today, profile, states, logs,
            allowEarlyWeek = true, sleepIds = ids)
        assertEquals(0, week(nights).samples)
        val single = week(nights + naps.first())
        assertEquals(1, single.days.size)
        assertEquals(440, single.days.single().sleep)
        assertEquals(2, single.samples)
        assertEquals(1, metrics("daily", today, profile, states, nights).samples)
    }

    @Test fun restRecommendationUsesShortestSafeOptionOrAdvisesReducingWork() {
        val work = Seed.activities().first { it.code == "work" }
        fun trial(energy: Double) = forecast(DailyState(today.toString(), maxEnergy = 80.0,
            predictedEndEnergy = energy), work, 60, 18.0, 17.0, 1.0)
        assertEquals(0, trial(65.0).minimumRest)
        assertEquals(10, trial(39.0).minimumRest)
        assertEquals(20, trial(32.0).minimumRest)
        assertNull(trial(1.0).minimumRest)
        assertEquals(listOf(10, 20, 30), restOptions)
        assertEquals(trial(32.0).afterBreak[1], trial(32.0).afterBreak[2], 1e-9)
        assertTrue(trial(80.0).afterBreak.all { it == trial(80.0).straight })
    }
}
