package com.energy.ledger.domain

import com.energy.ledger.data.SyncPolicy
import kotlin.test.*

class PresenceGateTest {
    private val browser = "com.android.chrome"
    private val song = "media:com.netease.cloudmusic"
    private val game = "game:chess"
    private fun span(key: String, start: Int, end: Int) =
        Span(key, start * MINUTE_MS, end * MINUTE_MS, end - start)

    @Test fun websiteOnlyMatchesWholeDomainAndNeverCopiesQuery() {
        val address = "https://M.BILIBILI.com:443/"
        val bounded = object : CharSequence {
            override val length get() = address.length + 1000
            override fun get(index: Int): Char = address[index]
            override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = error("must not copy text")
            override fun toString(): String = error("must not stringify")
        }
        assertEquals("web:bilibili.com", PresenceKeys.website(bounded))
        assertEquals("web:github.com", PresenceKeys.website("www.GitHub.com/a?q=do-not-store"))
        assertEquals("web:chatgpt.com", PresenceKeys.siteTitle("Anything - ChatGPT"))
        assertEquals("web:my.example.org", PresenceKeys.website("my.example.org", setOf("example.org","my.example.org")))
        listOf("bilibili.com.attacker.net", "badbilibili.com", "https://github.com@else.net",
            "search for github.com", "javascript:github.com", "http://unknown.site/").forEach {
            assertNull(PresenceKeys.website(it), it)
        }
        listOf("1.2.3.4", "localhost", "one..com", "bad.com?q=x", "https://site.com", ".net", "two.com/path",
            "web:foo.com", "cat .com").forEach { assertNull(PresenceKeys.domain(it), it) }
    }

    @Test fun gameThenSiteThenMusicAndSilence() {
        val pages = listOf(BrowserMark(0, browser, "web:bilibili.com"),
            BrowserMark(13 * MINUTE_MS, browser, "web:github.com"))
        val rows = PresenceGate.intervals(listOf(span(browser,0,20), span(game,5,10)),
            PresenceHistory(pages, listOf(span(song,0,30))))
        assertEquals(listOf(span("web:bilibili.com",0,5),span(game,5,10),
            span("web:bilibili.com",10,13),span("web:github.com",13,20),span(song,20,30)), rows)
        assertEquals("screen:web:bilibili.com:0", SyncPolicy.key(rows.first()))
        assertEquals("screen:media:com.netease.cloudmusic:1200000", SyncPolicy.key(rows.last()))
        assertEquals(30, rows.sumOf { it.minutes })
    }

    @Test fun priorBrowserVisitsDoNotContaminateNextSession() {
        val first = span(browser,0,10)
        val next = span(browser,15,25)
        val marks = listOf(BrowserMark(200,browser,"web:zhihu.com"), BrowserMark(8 * MINUTE_MS,browser,null))
        assertEquals(listOf(span("web:zhihu.com",0,8), span(browser,8,10),next),
            PresenceGate.intervals(listOf(first,next), PresenceHistory(pages = marks)))
        assertEquals(listOf(first, next), PresenceGate.intervals(listOf(first,next), PresenceHistory()))
    }

    @Test fun disableGateOnlyAllowsDistinctBackgroundSourceAndGapsNeverCount() {
        val music = span(song,0,30)
        val work = span("office",8,10)
        val grouped = ScreenEngine.mergeIntervals(PresenceGate.intervals(listOf(work), PresenceHistory(media = listOf(music))))
        assertEquals(28, grouped.single { it.pkg == song }.minutes)
        assertEquals(listOf(music,work), PresenceGate.intervals(listOf(work),
            PresenceHistory(media = listOf(music), exclusive = false)))
        val player = span(song.removePrefix("media:"),0,30)
        assertEquals(listOf(player), PresenceGate.intervals(listOf(player), PresenceHistory(media = listOf(music), exclusive = false)))
    }

    @Test fun repeatedPlayingEventsKeepStartAndPauseClosesImmediately() {
        val player = PlaybackTimeline()
        assertNull(player.change(song, 0))
        assertNull(player.change(song, 120000))
        assertEquals(span(song,1,3), player.read(60000,180000).single().span)
        assertEquals(span(song,0,4), player.change(null,240000))
        assertTrue(player.read(0,360000).isEmpty())
        assertNull(player.change(null,480000))
    }
}
