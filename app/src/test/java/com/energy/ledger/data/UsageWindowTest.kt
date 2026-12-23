package com.energy.ledger.data

import com.energy.ledger.domain.*
import com.energy.ledger.domain.SignalKind.*
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class UsageWindowTest {
    private val date = LocalDate.of(2026, 12, 23)
    private val zone = ZoneId.systemDefault()
    private fun at(hour: Int) = date.atStartOfDay().plusHours(hour.toLong()).atZone(zone).toInstant().toEpochMilli()
    private val pkg = "tv.danmaku.bili"
    private val prefs = CollectionPrefs(screen = true, sleep = true)

    @Test fun windowsRespectCutoffEarlyReturnAndClosedNight() {
        val early = usageWindows(at(10), 240, prefs, zone)
        assertEquals(EventWindow(at(4), at(10)), early.screen)
        assertEquals(EventWindow(at(-4), at(10)), early.sleep)
        assertEquals(EventWindow(at(-4), at(14)), usageWindows(at(18), 240, prefs, zone).sleep)
        assertEquals(EventWindow(at(-20), at(2)), usageWindows(at(2), 240, prefs, zone).screen)
        assertNull(usageWindows(at(11), 240, prefs.copy(screen = false)).screen)
        assertNull(usageWindows(at(11), 240, prefs.copy(sleep = false)).sleep)
    }

    @Test fun cursorRetainsOpenStartAcrossPollsButNeverBillsTheTail() {
        val cursor = EventCursor()
        val events = listOf(Signal(at(10), RESUME, pkg), Signal(at(10)+8*MINUTE_MS, RESUME, "com.energy.ledger"))
        val requests = mutableListOf<EventWindow>()
        fun read(until: Long) = cursor.read(EventWindow(at(4), until)) { from, end ->
            requests += EventWindow(from, end)
            events.filter { it.at in from until end }
        }
        assertTrue(ScreenEngine.sessions(read(at(10)+6*MINUTE_MS), at(11)).isEmpty())
        val next = read(at(11))
        assertEquals(at(10)+4*MINUTE_MS, requests.last().from)
        assertEquals(8, ScreenEngine.sessions(next, at(11)).single().minutes)
        assertEquals(next, read(at(11)+MINUTE_MS))
        assertTrue(cursor.read(EventWindow(at(28), at(30))) { start, _ ->
            assertEquals(at(28), start)
            emptyList()
        }.isEmpty())
    }

    @Test fun separatedSubMinuteVisitsReachExactlySixtySecondsWithoutBookingEnergy() {
        val t = at(10)
        val first = listOf(Signal(t, RESUME, pkg), Signal(t+25_000L, PAUSE, pkg))
        val again = first + Signal(t+600_000L, RESUME, pkg)
        fun plan(end: Long) = planUsage(again + Signal(t+end, STOP, pkg), prefs, at(11), 240, emptySet())
        assertTrue(plan(634_999L).visits.isEmpty())
        val one = plan(635_000L)
        assertTrue(one.spans.none { it.minutes > 0 })
        assertEquals(listOf(ScreenSummary(pkg, 1, 2, 0.0)),
            screenSummaries(emptyList(), date.toString(), one.visits))
        assertEquals(2, dayRhythm(date, emptyList(), "sleep", zone, visits = one.visits).parts.size)
    }

    @Test fun postedIntervalsAreCountedOnceAndBreaksStayBlank() {
        val t = at(10)
        val events = listOf(Signal(t, RESUME, pkg), Signal(t + MINUTE_MS, RESUME, "home"),
            Signal(t + 3 * MINUTE_MS, RESUME, pkg), Signal(t + 5 * MINUTE_MS, PAUSE, pkg))
        val plan = planUsage(events, prefs, at(12), 240, setOf("home"))
        val span = plan.spans.single()
        val rule = Seed.rules(Seed.activities()).first { it.packageName == pkg }
        assertTrue(SyncPolicy.accepts(rule, span))
        assertEquals(3, span.minutes)
        assertEquals(setOf(SyncPolicy.key(span)), plan.visits.map { it.refKey }.toSet())
        val row = EnergyLog(logicalDate = date.toString(), activityId = "movie", activityNameSnapshot = "视频",
            polarity = "restore", feedbackTier = 2, startedAt = span.start, endedAt = span.end, durationMin = 3,
            source = "auto_screen_time", packageName = pkg, externalRefKey = SyncPolicy.key(span), deltaEnergy = .6)
        val summary = screenSummaries(listOf(row), date.toString(), plan.visits)
        assertEquals(listOf(ScreenSummary(pkg, 3, 2, .6)), summary)
        val chart = dayRhythm(date, listOf(row), "sleep", zone, listOf(rule), plan.visits)
        assertEquals(2, chart.parts.size)
        assertTrue(chart.parts.first().end < chart.parts.last().start)
    }
}
