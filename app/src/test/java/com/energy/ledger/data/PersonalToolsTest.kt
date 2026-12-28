package com.energy.ledger.data

import java.time.LocalDate
import java.time.ZoneId
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PersonalToolsTest {
    private val today = LocalDate.of(2026,12,27)
    private val key = today.toString()
    private val zone = ZoneId.systemDefault()
    private fun t(h: Int, m: Int=0) = today.atTime(h,m).epoch(zone)
    private fun row(name: String, delta: Double, start: Long = t(9), minutes: Int = 60, before: Double = 65.0) =
        EnergyLog(logicalDate=key, activityId=name,activityNameSnapshot=name,polarity=if (delta < 0) "drain" else "restore",
            feedbackTier=2,startedAt=start,endedAt=start+minutes*60_000L,durationMin=minutes,energyBefore=before,
            energyAfter=before+delta,deltaEnergy=delta,usedRatePerHour=18.0)

    @Test fun topThreeUseActualDeltasOverTheInclusiveWindowAndGroupApps() {
        val rows = listOf(row("学习",-10.0),row("学习",-18.0),row("工作",-22.0),
            row("工作",-40.0).copy(isDeleted=true),row("休息",9.0,minutes=10),row("散步",12.0),
            row("娱乐",-24.0).copy(packageName="video",source="auto_screen_time"),row("其他",-2.0),
            row("上周",-50.0).copy(logicalDate = today.minusDays(7).toString()),
            row("未来",-50.0).copy(logicalDate = today.plusDays(1).toString()))
        val week = insights(today,7,listOf(DailyState(key)),rows,mapOf("video" to "视频"))
        assertEquals(listOf("学习","视频","工作"),week.drains.map { it.name })
        assertEquals(28.0,week.drains.first().points,0.0)
        assertEquals(2,week.drains.first().count)
        assertEquals("休息",week.recovery?.name)
        assertEquals(27.0,requireNotNull(week.recovery).perHalfHour,0.0)
        assertEquals("上周",insights(today,30,listOf(),rows).drains.first().name)
        assertEquals(1,week.days)
    }

    @Test fun rhythmUsesLocalClockAndEqualDailyWeight() {
        val yesterday = today.minusDays(1).toString()
        val rows = List(10) { row("学习",-2.0,t(9),before=99.0) } +
            listOf(row("工作",-2.0,t(9),before=11.0).copy(logicalDate=yesterday),
                row("散步",2.0,t(16),before=70.0),row("散步",2.0,t(16),before=80.0).copy(logicalDate=yesterday),
                row("主睡眠",0.0,t(1),before=100.0))
        val stats = insights(today,7,emptyList(),rows,sleepIds=setOf("主睡眠"))
        assertEquals(16,stats.peak?.hour)
        assertEquals(.54,stats.hours[9].ratio,1e-6)
        assertEquals(0,stats.hours[1].samples)
        assertNull(insights(today,30,emptyList(),emptyList()).peak)
        assertNull(insights(today,7,emptyList(),listOf(row("过量休息",0.0))).recovery)
    }

    @Test fun previewUsesTheSameLowEnergyAmplifierAndClippingAsReplay() {
        val work = Seed.activities().first { it.code=="work" }
        val day = DailyState(key,maxEnergy=80.0,predictedEndEnergy=32.0)
        val trial = forecast(day,work,60,18.0,17.0,1.0)
        assertEquals(32.0-18.0*1.15,trial.straight,1e-8)
        assertEquals(31.0,trial.withRest,1e-8)
        assertEquals(23,trial.reserveMinutes)
        val empty = forecast(day.copy(predictedEndEnergy=0.0),work,240,18.0,17.0,1.2)
        assertEquals(0,empty.reserveMinutes)
        assertEquals(0.0,empty.withRest,1e-8)
        val full = forecast(day.copy(predictedEndEnergy=80.0),work,30,18.0,17.0,1.0)
        assertEquals(full.straight,full.withRest,1e-8)
    }

    @Test fun gapsMergeOverlapsExcludeScreenVisitsAndNeverInventAnOpenTail() {
        val a = row("上课",-8.0,t(8),50)
        val b = row("刷题",-10.0,t(8,30),60)
        val c = row("午休",9.0,t(11),25)
        val hidden = row("已删除",-3.0,t(10)).copy(isDeleted=true)
        val logs = listOf(c,b,a,hidden)
        assertEquals(listOf(OpenGap(t(9,30),t(11))),findGaps(today,240,logs,emptyList(),t(18)))
        val visit = ScreenVisit(key,"phone",t(10),t(10,45),"r")
        assertEquals(listOf(OpenGap(t(9,30),t(10))),findGaps(today,240,logs,listOf(visit),t(18)))
        assertTrue(findGaps(today,240,logs,emptyList(),t(9,58)).isEmpty())
        assertTrue(findGaps(today,240,listOf(a),emptyList(),t(22)).isEmpty())
    }

    @Test fun badgesUseConsecutiveDatesAndRealRecoveries() {
        val days = (0..6).map { DailyState(today.minusDays(it.toLong()).toString(), sleepDurationMin=440) }
        val rows = days.map { row("study",-18.0,minutes=90).copy(logicalDate=it.logicalDate) } +
            row("nap",15.0,before=25.0).copy(note=REST_NOTE)
        val earned = earnedBadges(days,rows,mapOf("study" to "study","nap" to "nap"),days.map { it.logicalDate }.toSet())
        assertTrue(earned.containsAll(setOf("steady","full","collection","focus","rest","comeback")))
        assertFalse("steady" in earnedBadges(days.drop(1),rows,emptyMap(),emptySet()))
        assertEquals(10,survivalBadges.distinctBy { it.code }.size)
    }

    @Test fun synthesizedNoiseIsBoundedAndThePinkOutputIsSmoother() {
        fun data(pink: Boolean) = ShortArray(16000).also { Noise(pink,Random(5)).fill(it) }
        val white = data(false)
        val pink = data(true)
        assertTrue(white.any { it > 0 } && white.any { it < 0 })
        assertTrue(pink.all { kotlin.math.abs(it.toInt()) < 3000 })
        fun movement(x: ShortArray) = (1 until x.size).sumOf { kotlin.math.abs(x[it]-x[it-1]) }
        assertTrue(movement(pink) < movement(white))
    }
}
