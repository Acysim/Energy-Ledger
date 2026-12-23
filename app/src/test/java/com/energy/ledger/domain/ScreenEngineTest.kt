package com.energy.ledger.domain

import com.energy.ledger.domain.SignalKind.*
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ScreenEngineTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val day = LocalDate.of(2026, 12, 22)
    private val video = "tv.danmaku.bili"
    private fun at(hour: Int, min: Int = 0) = day.atTime(hour, min).atZone(zone).toInstant().toEpochMilli()
    private fun watch(start: Long, minutes: Int, flip: Boolean = true, decay: Int = 90): Effect {
        val end = start + minutes * MINUTE_MS
        val span = ScreenEngine.sessions(listOf(Signal(start, RESUME, video), Signal(end, PAUSE, video)), end).single()
        return ScreenEngine.effect(span, "restore", 12.0, decay, flip, zone)
    }

    @Test fun bilibiliTapersSaturatesAndFlipsBeforeDayCutoff() {
        assertEquals(Effect("restore", 12.0), watch(at(9), 60))
        assertEquals(Effect("restore", 13.5), watch(at(9), 75))
        assertEquals(Effect("restore", 15.0), watch(at(9), 90))
        assertEquals(watch(at(9), 90), watch(at(9), 150))
        assertEquals(Effect("restore", 13.0), watch(at(9), 150, decay = 70))
        assertEquals(Effect("drain", 6.0), watch(at(1, 30), 60))
        assertEquals(0.0, watch(at(1, 30), 60, flip = false).points, 0.0)
        assertEquals(day.minusDays(1), EnergyEngine.logicalDate(day.atTime(1, 30)))
    }

    @Test fun mixedSessionsOnlyFlipTheOvernightPortion() {
        assertEquals(Effect("restore", 3.0), watch(at(23, 30), 60))
        assertEquals(Effect("restore", 6.0), watch(at(3, 30), 60, flip = false))
        assertEquals(Effect("restore", 12.0), watch(at(4), 60))
        val work = Span("office", at(1), at(3), 120)
        assertEquals(Effect("drain", 36.0), ScreenEngine.effect(work, "drain", 18.0, zone = zone))
    }

    @Test fun samePackageMergesUpToThreeMinutesButExcludesGapsAndOtherApps() {
        val events = listOf(
            Signal(at(9), RESUME, video), Signal(at(9, 2), RESUME, "home"),
            Signal(at(9, 5), RESUME, video), Signal(at(9, 6), RESUME, video),
            Signal(at(9, 8), RESUME, "com.android.settings"), Signal(at(9, 12), RESUME, video),
            Signal(at(9, 13), PAUSE, "com.android.settings"), Signal(at(9, 17), OFF),
            Signal(at(9, 18), RESUME, video), Signal(at(9, 26), ON),
            Signal(at(9, 27), RESUME, "com.energy.ledger"), Signal(at(9, 32), RESUME, "music"),
            Signal(at(9, 40), PAUSE, "music")
        )
        val spans = ScreenEngine.sessions(events.reversed(), at(9, 40), setOf("home"))
        assertEquals(listOf(Span(video, at(9), at(9, 8), 5), Span(video, at(9, 12), at(9, 17), 5),
            Span("music", at(9, 32), at(9, 40), 8)), spans)
    }

    @Test fun fractionalFragmentsCombineBeforeRounding() {
        val t = at(8)
        val events = listOf(Signal(t, RESUME, video), Signal(t + 40_000, PAUSE, video),
            Signal(t + 50_000, RESUME, video), Signal(t + 80_000, PAUSE, video))
        assertEquals(1, ScreenEngine.sessions(events, at(9)).single().minutes)
        assertEquals(listOf(40_000L, 30_000L),
            ScreenEngine.closedIntervals(events, at(9)).map { it.end - it.start })
    }

    @Test fun launcherClosesVideoAtEightMinutesEvenThoughLauncherItselfIsIgnored() {
        val home = "com.oem.home"
        val events = listOf(Signal(at(10), RESUME, video), Signal(at(10, 8), RESUME, home))
        val expected = listOf(Span(video, at(10), at(10, 8), 8))
        assertEquals(expected, ScreenEngine.closedIntervals(events, at(10, 40), setOf(home)))
        assertEquals(expected, ScreenEngine.sessions(events, at(11), setOf(home)))
    }

    @Test fun returningToLedgerClosesGameAtFifteenMinutes() {
        val game = "com.tencent.tmgp.sgame"
        val events = listOf(Signal(at(11), RESUME, game), Signal(at(11, 15), RESUME, "com.energy.ledger"))
        assertEquals(listOf(Span(game, at(11), at(11, 15), 15)), ScreenEngine.sessions(events, at(11, 25)))
    }

    @Test fun screenOffLockAndShutdownEachStopWechatAtFiveMinutes() {
        val chat = "com.tencent.mm"
        for (kind in listOf(OFF, LOCK, SHUTDOWN)) {
            val events = listOf(Signal(at(12), RESUME, chat), Signal(at(12, 5), kind),
                Signal(at(12, 6), RESUME, chat))
            assertEquals(listOf(Span(chat, at(12), at(12, 5), 5)), ScreenEngine.sessions(events, at(12, 30)))
        }
    }

    @Test fun onlyObservedTransitionsCanCloseATail() {
        val open = listOf(Signal(at(12), RESUME, video), Signal(at(12, 1), INTERACTION, video))
        assertTrue(ScreenEngine.closedIntervals(open, at(13)).isEmpty())
        val events = open + Signal(at(12, 6), STOP, video)
        assertTrue(ScreenEngine.sessions(events, at(12, 5)).isEmpty())
        assertEquals(Span(video, at(12), at(12, 6), 6), ScreenEngine.sessions(events, at(13)).single())
    }

    @Test fun delayedStopIgnoresSuccessorAndSystemUiClosesItBeforeFiltering() {
        val events = listOf(Signal(at(9), RESUME, video), Signal(at(9, 6), RESUME, "game"),
            Signal(at(9, 7), STOP, video), Signal(at(9, 8), RESUME, "com.android.systemui"),
            Signal(at(9, 10), RESUME, "com.android.settings"), Signal(at(9, 12), LOCK),
            Signal(at(9, 13), RESUME, "game"), Signal(at(9, 15), UNLOCK),
            Signal(at(9, 16), RESUME, video), Signal(at(9, 20), PAUSE, video))
        assertEquals(listOf(Span(video, at(9), at(9, 6), 6), Span("game", at(9, 6), at(9, 8), 2),
            Span(video, at(9, 16), at(9, 20), 4)), ScreenEngine.closedIntervals(events, at(10)))
    }
}
