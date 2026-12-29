package com.energy.ledger.data

import com.energy.ledger.domain.*
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class PresenceImportTest {
    private val base = LocalDate.of(2026,12,26).atTime(10,0).epoch()
    private fun at(n: Int) = base + n * MINUTE_MS
    private val prefs = CollectionPrefs(screen = true)
    private val browser = "com.android.chrome"
    private val game = "com.tencent.tmgp.sgame"
    private val media = "media:com.netease.cloudmusic"
    private val web = "web:bilibili.com"
    private val events = listOf(Signal(at(0), SignalKind.RESUME, browser),
        Signal(at(15), SignalKind.RESUME, game), Signal(at(30), SignalKind.PAUSE, game))
    private val history = PresenceHistory(listOf(BrowserMark(base + 80, browser, web)),
        listOf(Span(media, base, at(50), 50)))
    private val activities = Seed.activities(0)
    private val defaults = AppRuleDefaults(activities)

    @Test fun webGameAndMusicTakeTurnsInTheExistingPlan() {
        val plan = planUsage(events, prefs, at(60), 240, emptySet(), presence = history)
        assertEquals(listOf(web, game, media), plan.spans.map { it.pkg })
        assertEquals(listOf(15,15,20), plan.spans.map { it.minutes })
        assertEquals(plan.spans.map(SyncPolicy::key), plan.visits.map { it.refKey })
        assertEquals(1, plan.dates.size)
        assertEquals(browser, planUsage(events, prefs, at(60),240, emptySet()).spans.first().pkg)
        assertTrue(planUsage(events, CollectionPrefs(), at(60),240,emptySet(),presence = history).spans.isEmpty())
    }

    @Test fun unknownGameEndCannotPostSpeculativeMusic() {
        val plan = planUsage(events.dropLast(1), prefs, at(60),240,emptySet(),presence = history)
        assertEquals(listOf(web), plan.spans.map { it.pkg })
    }

    @Test fun customDomainsAndUnifiedFiltersDoNotNeedVirtualPackagesInstalled() {
        assertEquals("restore", defaults.suggest(web, null).defaultPolarity)
        assertEquals("audio", defaults.suggest(media, null).categoryTag)
        assertEquals("game", defaults.suggest(game, AppInfo("王者", "other")).categoryTag)
        assertEquals("work", defaults.suggest("web:github.com", null).categoryTag)
        assertEquals("study", defaults.suggest("web:deepseek.com", null).categoryTag)
        val rule = defaults.suggest("web:docs.example.org", null)
        assertTrue("docs.example.org" in PresenceJournal.allowedSites(listOf(rule)))
        val pc = CatalogApp("win:code.exe", null, null, rule.copy(packageName = "win:code.exe"))
        assertTrue(pc.matches(AppFilter.PC, "code"))
        assertFalse(pc.matches(AppFilter.PHONE, ""))
        assertTrue(CatalogApp(web,null,null,null).matches(AppFilter.WEB, "哔哩"))
        assertTrue(CatalogApp(media,null,null,null).matches(AppFilter.MEDIA, "网易云"))
        assertTrue(CatalogApp(game,null,null,null).matches(AppFilter.GAME, ""))
        assertTrue(CatalogApp("example.app", AppInfo("游戏","game"), null, null).matches(AppFilter.GAME,""))
        assertFalse(PresenceOptions().media || PresenceOptions().web)
    }

    @Test fun lockedAndDeletedKeysRejectLongerIntervalsEvenAfterReclassification() {
        val span = Span(web,base,at(10),10)
        val row = EnergyLog(logicalDate = "2026-12-26", activityId = activities.first().id,
            activityNameSnapshot = "测试", polarity = "restore", feedbackTier = 2,
            startedAt = base, endedAt = at(5), durationMin = 5, source = "auto_screen_time",
            packageName = web, externalRefKey = SyncPolicy.key(span))
        assertTrue(SyncPolicy.acceptsScreen(row,span))
        for (record in listOf(row.copy(isDeleted = true), row.copy(isUserOverridden = true))) {
            assertFalse(SyncPolicy.acceptsScreen(record, span))
            assertTrue(record.locksPresence(span.copy(pkg = browser)))
            assertFalse(record.locksPresence(span.copy(start = at(6), pkg = browser)))
            assertTrue(record.copy(packageName = browser).locksPresence(span))
        }
    }
}
