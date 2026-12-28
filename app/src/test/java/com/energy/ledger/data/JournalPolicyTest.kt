package com.energy.ledger.data

import com.energy.ledger.domain.EnergyEngine
import com.energy.ledger.domain.Signal
import com.energy.ledger.domain.SignalKind.*
import java.net.SocketTimeoutException
import java.time.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class JournalPolicyTest {
    private val date = LocalDate.of(2026,12,27)
    private val zone = ZoneId.of("Asia/Shanghai")
    private val key = date.toString()
    private val p = ReminderPrefs()
    private val catalog = Seed.activities(0)
    private fun at(h: Int, m: Int = 0) = date.atTime(h,m).epoch(zone)
    private fun entry(id: String = "id", time: Long = at(9)) = EnergyLog(id,key,"study","学习",
        "drain",2,time,time+60*60_000,60, energyBefore = 90.0, energyAfter = 72.0,
        deltaEnergy = -18.0, usedRatePerHour = 18.0)

    @Test fun cutoffAndAfterMidnightSummaryAreOnTheRightLedgerDay() {
        val late = date.atTime(3,59,59,999_000_000)
        val start = date.atTime(4,0)
        assertEquals(date.minusDays(1),EnergyEngine.logicalDate(late))
        assertEquals(date,EnergyEngine.logicalDate(start))
        assertEquals(date,EnergyEngine.logicalDate(late,start,true))
        assertEquals(date.minusDays(1),EnergyEngine.logicalDate(late,start,false))
        assertTrue(summaryDue(late,240,1380))
        assertFalse(summaryDue(start,240,1380))
        assertFalse(summaryDue(date.atTime(23,0),240,60))
        assertTrue(summaryDue(date.plusDays(1).atTime(1,0),240,60))
        assertFalse(summaryDue(date.plusDays(1).atTime(0,59),240,60))
        assertTrue(summaryDue(date.atTime(4,5),300,1380))
    }

    @Test fun alarmsRecomputeAcrossSundayAndNewYear() {
        assertEquals(date.atTime(21,0),nextPulse(date.atTime(20,59),240,p))
        assertEquals(date.atTime(23,0),nextPulse(date.atTime(21,0),240,p))
        assertEquals(date.plusDays(1).atTime(4,0),nextPulse(date.atTime(23,59),240,p))
        assertEquals(date.atTime(5,0),nextPulse(date.atTime(4,59),300,p))
        assertEquals(LocalDateTime.parse("2027-01-01T04:00"),nextPulse(LocalDateTime.parse("2026-12-31T23:59"),240,p))
        assertEquals(date.atTime(8,0),nextPulse(date.atTime(6,0),240,p.copy(onUnlock=false)))
    }

    @Test fun catchupStopsAtYesterdayAndSkipsBeforeOnboarding() {
        assertTrue(pendingDays(null,date,date).isEmpty())
        assertEquals(listOf(date.minusDays(1)),pendingDays(null,date,date.minusDays(7)))
        assertEquals(3,pendingDays(date.minusDays(4),date,date.minusDays(30)).size)
        assertEquals(14,pendingDays(date.minusDays(30),date,date.minusDays(30)).size)
        assertTrue(pendingDays(date.minusDays(1),date,date.minusDays(60)).isEmpty())
    }

    @Test fun snapshotHashIgnoresOrderAndSystemRewritesButDetectsEditsAndDeletion() {
        val a = entry()
        val b = entry("id-2")
        val h = dayHash(key,listOf(a,b))
        assertEquals(h,dayHash(key,listOf(b,a.copy(updatedAt = 123))))
        assertEquals(h,dayHash(key,listOf(a,b,entry("old").copy(logicalDate = "2026-12-26"))))
        assertNotEquals(h,dayHash(key,listOf(a,b.copy(note="调整描述"))))
        assertNotEquals(h,dayHash(key,listOf(a,b.copy(isDeleted=true))))
        assertNotEquals(h,dayHash(key,listOf(a,b.copy(startedAt=at(8)))))
    }

    @Test fun freshLogsAndReloadedLogsUseTheSameCanonicalFields() {
        val canonical = Json { encodeDefaults = true }
        repeat(20) {
            val log = entry()
            val text = canonical.encodeToString(log.copy(updatedAt = 0))
            val expected = fingerprint(key + text)
            assertEquals(expected, dayHash(key, listOf(log)))
            val restored = canonical.decodeFromString<EnergyLog>(text)
            assertEquals(expected, dayHash(key, listOf(restored.copy(updatedAt = log.createdAt + 5000))))
        }
    }

    @Test fun sealReusesExistingBodyAndDoesNotNeedTheCurrentPersonaOrKey() {
        val rows = listOf(entry())
        val day = DailyState(key,maxEnergy=90.0,predictedEndEnergy=72.0)
        val m = metrics("daily",date,Profile(onboardingStartDate=key),listOf(day),rows)
        val body = localDailyReport(m,CompanionProfile())
        val hash = dayHash(key,rows)
        val draft = DailyArchive(key,"report",Json.encodeToString(body),"offline","local",null,
            Json.encodeToString(captureEnergy(day,rows,240)),hash,1L)
        draft.validate()
        assertEquals(SummaryAction.SKIP,summaryAction(draft,hash,false))
        assertEquals(SummaryAction.SEAL,summaryAction(draft,hash,true))
        assertEquals(SummaryAction.SKIP,summaryAction(draft.copy(sealedAt=42),hash,true))
        assertEquals(SummaryAction.GENERATE,summaryAction(draft,"different",true))
        assertEquals(SummaryAction.GENERATE,summaryAction(null,hash,false))
        assertEquals(body,draft.body())
        assertEquals(72.0,draft.snapshot().low,.001)
    }

    @Test fun missingKeyNetworkAndTimeoutSelectOffline() = runBlocking {
        assertTrue(autoConfig { ApiConfig() }.key.isBlank())
        assertTrue(autoConfig { throw SocketTimeoutException() }.key.isBlank())
        assertTrue(autoConfig { ApiConfig(key="test", networkUnavailable = { true }) }.key.isBlank())
        val working = ApiConfig(key = "test")
        assertSame(working,autoConfig { working })
    }

    @Test fun overnightQuietHoursAllowOnlyNightAndNeverOverrideSleepAction() {
        val h = NoticeHistory()
        fun may(s: Scene, time: Long, config: ReminderPrefs = p, state: NoticeHistory = h) =
            canNotify(s,config,state,"event",time,zone)
        assertTrue(may(Scene.DAILY,at(23,14)))
        assertFalse(may(Scene.GAP,at(23,15)))
        assertFalse(may(Scene.RETURN,at(6,59)))
        assertTrue(may(Scene.MORNING,at(7)))
        assertTrue(may(Scene.NIGHT,at(0,5)))
        assertFalse(may(Scene.NIGHT,at(0,5),p.copy(nightThrough=false)))
        assertFalse(may(Scene.NIGHT,at(0,5),state = h.copy(mutedUntil=at(7))))
        assertFalse(may(Scene.GAP,at(12),p.copy(quietStart=10*60,quietEnd=13*60)))
        assertTrue(may(Scene.GAP,at(12),p.copy(quiet=false)))
        assertEquals(date.plusDays(1).atTime(7,0), nextMorning(date.atTime(23,36),p))
        assertEquals(date.atTime(7,0), nextMorning(date.atTime(1,0),p))
    }

    @Test fun cooldownDailyCapDuplicateAndDisabledChannels() {
        val h = NoticeHistory(lastAt=at(11),event="yesterday")
        fun may(t: Long, state: NoticeHistory = h, settings: ReminderPrefs = p) =
            canNotify(Scene.LOW,settings,state,"today",t,zone)
        assertFalse(may(at(11,59)))
        assertTrue(may(at(12)))
        assertFalse(may(at(12),h.copy(count=p.dailyLimit)))
        assertFalse(may(at(12),h.copy(event="today")))
        assertFalse(may(at(12),settings=p.copy(enabled=p.enabled-Scene.LOW)))
        assertNull(lowScene(.30))
        assertEquals(Scene.LOW,lowScene(.15))
        assertEquals(Scene.CRITICAL,lowScene(.149))
    }

    @Test fun unlockAndLiveWarningsCannotBillAnOpenOrLockedScreen() {
        val signals = listOf(Signal(at(7),OFF),Signal(at(7,1),LOCK),Signal(at(8),UNLOCK),
            Signal(at(8,1),RESUME,"video"),Signal(at(8,4),RESUME,"video"),Signal(at(8,6),STOP,"other"))
        assertEquals(60,recentUnlock(signals,at(8,10))?.minutes)
        assertNull(recentUnlock(signals,at(9)))
        assertEquals(at(8,1),activeScreenSession(signals,at(9))?.at)
        assertNull(activeScreenSession(signals+Signal(at(8,40),LOCK),at(9)))
        assertNull(activeScreenSession(signals+Signal(at(8,40),PAUSE,"video"),at(9)))
        assertNull(activeScreenSession(signals+Signal(at(8,40),SHUTDOWN),at(9)))
    }

    @Test fun screenWarningFollowsEnabledRulesAndUsesTheConfiguredDeadline() {
        val game = AppRuleDefaults(catalog).suggest("pkg",AppInfo("游戏","game"))
        assertEquals(at(9,45), screenDeadline(at(9),game,p))
        assertEquals(at(9,15), screenDeadline(at(9),game,p.copy(screenMinutes = 15)))
        assertNull(screenDeadline(at(9),game.copy(isIgnored = true),p))
        assertNull(screenDeadline(at(9),game.copy(autoImportEnabled = false),p))
        assertNull(screenDeadline(at(9),game,p.copy(enabled = p.enabled - Scene.SCREEN)))
        assertNull(screenDeadline(at(9),game.copy(categoryTag = "other",defaultRatePerHour = 10.0),p))
    }

    @Test fun protectiveToneOverridesAnyPersonaAndAddress() {
        val sharp = officialPresets.first().person.copy(userCallName = "小笨蛋")
        val gentle = officialPresets[1].person
        assertNotEquals(gentle.voice(p,.7,Scene.NIGHT),sharp.voice(p,.7,Scene.NIGHT))
        assertEquals(gentle.voice(p,.1,Scene.NIGHT),sharp.voice(p,.1,Scene.NIGHT))
        assertEquals(gentle.voice(p,.8,Scene.SCREEN),sharp.voice(p.copy(gentle=true),.8,Scene.SCREEN))
        assertEquals(Scene.NIGHT.label,sharp.voice(p.copy(noRoast=true),.2,Scene.NIGHT))
    }

    @Test fun allFivePresetsHaveDistinctOfflineVoicesButRespectProtection() {
        for (scene in Scene.entries) {
            assertEquals(scene.name, 5, officialPresets.map { it.person.voice(p, .8, scene) }.distinct().size)
            assertEquals(scene.name, 1, officialPresets.map { it.person.voice(p, .1, scene) }.distinct().size)
            assertEquals(scene.name, 1, officialPresets.map {
                it.person.voice(p.copy(noRoast = true), .7, scene)
            }.distinct().size)
        }
    }

    @Test fun roundedScreenDrainNeverDisplaysNegativeZero() {
        assertEquals("0", drainText(0.0))
        assertEquals("0", drainText(-0.0))
        assertEquals("0", drainText(.001))
        assertEquals("−2.3", drainText(2.3))
    }

    @Test fun weeklyPosterIncludesShortVisitsAndDoesNotInventMissingDates() {
        val start = date.minusDays(6).toString()
        val mid = date.minusDays(3).toString()
        val states = listOf(DailyState(start), DailyState(mid))
        val logs = listOf(entry().copy(logicalDate = start), entry("b").copy(logicalDate = mid,
            source = "auto_screen_time", packageName = "sample", externalRefKey = "logged"))
        val visits = listOf(ScreenVisit(mid, "sample", at(8), at(9), "logged"),
            ScreenVisit(key, "short", at(10), at(10, 3), "short"))
        val summary = metrics("weekly",date,Profile(onboardingStartDate = start),states,logs,allowEarlyWeek = true)
        val card = weeklyCard(summary,states,logs,visits,CompanionProfile(),p,null)
        assertEquals(listOf(0,720),card.curve.map { it.minute })
        assertEquals("1时3分",card.stats[1].second)
        assertEquals("−18",card.stats[2].second)
        assertEquals("12.27",card.labels.second)
    }

    @Test fun replyUsesTheExistingOfflineParserAndNeverPostsAPartialBatch() {
        val now = date.atTime(4,15)
        val parsed = parseReply("写代码 1h，散步 20 分钟",catalog,now,240)
        assertEquals(2,parsed.drafts.size)
        val work = parsed.drafts.first()
        assertEquals(60,work.minutes)
        assertEquals(now.minusMinutes(80),work.start)
        assertEquals(work.start.plusMinutes(60),parsed.drafts.last().start)
        assertEquals(20,parseReply("休息二十分钟", catalog, now, 240).drafts.single().minutes)
        assertEquals("nl_batch",work.source)
        assertEquals(date.minusDays(1),EnergyEngine.logicalDate(work.start,240))
        assertEquals("local_rule",parsed.batch?.modelName)
        for (bad in listOf("","散步","写代码1h，外星语 50 分钟","学习 20 分钟，".repeat(14),
            "学习 -5 分钟", "写代码 −1h", "学习 0 分钟", "学习 25h", "学习 100015min", "散步 0.5 分钟",
            "写代码 -1h20分钟", "学习1小时-20分钟", "散步15分钟学习30分钟")) {
            assertThrows(IllegalArgumentException::class.java) { parseReply(bad,catalog,now,240) }
        }
        assertEquals(45,quickAway("study",catalog,AwaySpan(at(8),at(8,45))).drafts.single().minutes)
        assertTrue(entryText(listOf(entry()),DailyState(key,maxEnergy=92.0,predictedEndEnergy=62.0)).contains("当前 62/92"))
    }
}
