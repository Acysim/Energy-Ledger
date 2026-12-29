package com.energy.ledger

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.energy.ledger.data.*
import com.energy.ledger.domain.Signal
import com.energy.ledger.domain.BrowserMark
import com.energy.ledger.domain.PresenceHistory
import com.energy.ledger.domain.Span
import com.energy.ledger.sync.SyncEngine
import com.energy.ledger.sync.newDesktopBook
import com.energy.ledger.domain.SignalKind.*
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@org.junit.runner.RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
class UsageImportTest {
    private lateinit var db: LedgerDatabase
    private lateinit var ledger: Ledger
    private val dao get() = ledger.dao
    private val day = LocalDate.of(2026, 12, 22)
    private val bili = "tv.danmaku.bili"
    private val screen = CollectionPrefs(screen = true)
    private val sleep = CollectionPrefs(sleep = true)

    @Before fun start() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        ledger = Ledger(db)
        runBlocking { ledger.initialize() }
    }

    @After fun close() = db.close()

    private fun at(hour: Int, minute: Int = 0) =
        day.atStartOfDay().plusHours(hour.toLong()).plusMinutes(minute.toLong())
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun video(minutes: Int, start: Long = at(10)) = listOf(
        Signal(start, RESUME, bili), Signal(start + minutes * 60_000L, PAUSE, bili)
    )

    private fun night() = listOf(
        Signal(at(0, 20), OFF), Signal(at(3, 10), UNLOCK), Signal(at(3, 18), OFF),
        Signal(at(7, 50), POWER_OFF), Signal(at(7, 50), UNLOCK)
    )

    private suspend fun work(hour: Int): String {
        val activity = dao.activities().single { it.code == "work" }
        return ledger.save(Draft(activity.id, "drain", 2, 90, day.atTime(hour, 0)))
    }

    private suspend fun restoreSnapshot() {
        val before = Backup.capture(db)
        val bytes = ByteArrayOutputStream()
        before.write(bytes)
        ledger.clear()
        Backup.read(bytes.toByteArray().inputStream()).restore(db)
        assertEquals(before, Backup.capture(db))
        db.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
    }

    @Test fun concurrentSyncAndContinuingSessionUseOneKeyAndApplyDiminishingReturns() = runBlocking {
        work(8) // Leave room below the cap to measure the actual credit.
        val counts = List(3) {
            async(Dispatchers.IO) { ledger.importUsage(video(60), screen, at(11), emptyMap()) }
        }.awaitAll()
        assertEquals(1, counts.sum())
        val first = dao.logs().single { it.packageName == bili }
        assertEquals("auto_screen_time", first.source)
        assertEquals("restore", first.polarity)
        assertEquals(2, first.feedbackTier)
        assertEquals(12.0, first.deltaEnergy, 1e-6)
        assertFalse(first.isUserOverridden)
        val key = requireNotNull(first.externalRefKey)
        ledger.importUsage(video(150), screen, at(13), emptyMap())
        val extended = dao.logs().single { it.packageName == bili }
        assertEquals(key, extended.externalRefKey)
        assertEquals(150, extended.durationMin)
        assertEquals(15.0, extended.deltaEnergy, 1e-6)
        assertEquals(0, ledger.importUsage(video(150), screen, at(14), emptyMap()))
        assertEquals(extended, dao.imported(key))
    }

    @Test fun lateVideoBelongsToPreviousLogicalDayAndNeverAddsEnergy() = runBlocking {
        // 01:30–02:30 on the following calendar day still belongs to this ledger day.
        ledger.importUsage(video(60, at(25, 30)), screen, at(27), emptyMap())
        val row = dao.logs().single()
        assertEquals(day.toString(), row.logicalDate)
        assertEquals("drain", row.polarity)
        assertTrue(row.deltaEnergy < 0.0)
    }

    @Test fun correctedVideoLocksTheKeyReplaysLaterEntriesAndLearnsOnlyOnce() = runBlocking {
        work(8)
        val later = work(14)
        val originalBefore = dao.log(later)!!.energyBefore
        ledger.importUsage(video(60), screen, at(16), emptyMap())
        assertTrue(dao.log(later)!!.energyBefore > originalBefore)
        val first = dao.logs().single { it.packageName == bili }
        val key = requireNotNull(first.externalRefKey)
        val id = ledger.save(Draft(first.activityId, "drain", 3, 45, day.atTime(10, 0), "很累"), first.id)
        val edited = dao.log(id)!!
        assertTrue(edited.isUserOverridden)
        assertEquals(key, edited.externalRefKey)
        assertEquals(bili, edited.packageName)
        assertEquals("drain", edited.polarity)
        assertEquals(3, edited.feedbackTier)
        assertEquals(45, edited.durationMin)
        assertEquals("很累", edited.note)
        assertTrue(dao.log(later)!!.energyBefore < originalBefore)
        val model = dao.model(first.activityId, "drain")!!
        assertEquals(1, model.sampleCount)
        assertTrue(model.learnedRatePerHour > model.priorRatePerHour)
        assertEquals(0, dao.model(first.activityId, "restore")!!.sampleCount)
        restoreSnapshot()
        assertEquals(0, ledger.importUsage(video(150), screen, at(17), emptyMap()))
        assertEquals(edited, dao.imported(key))
        assertEquals(model, dao.model(first.activityId, "drain"))
        ledger.delete(id)
        assertEquals(0, ledger.importUsage(video(150), screen, at(18), emptyMap()))
        assertTrue(dao.imported(key)!!.isDeleted)
        assertEquals(0, dao.model(first.activityId, "drain")!!.sampleCount)
        assertEquals(originalBefore, dao.log(later)!!.energyBefore, 1e-6)
    }

    @Test fun deletingAnUneditedSessionNeverResurrectsIt() = runBlocking {
        ledger.importUsage(video(60), screen, at(12), emptyMap())
        val first = dao.logs().single()
        ledger.delete(first.id)
        val deleted = dao.logs().single()
        assertTrue(deleted.isDeleted && deleted.isUserOverridden)
        assertNotNull(deleted.externalRefKey)
        assertEquals(first.externalRefKey, deleted.externalRefKey)
        assertEquals(0, ledger.importUsage(video(90), screen, at(13), emptyMap()))
        assertEquals(deleted, dao.logs().single())
        assertTrue(dao.logsForDay(day.toString()).isEmpty())
    }

    @Test fun categoryFallbackNoiseAndIgnoredRulesAreAppliedBeforeWriting() = runBlocking {
        val player = "test.player"
        val home = "test.home"
        val other = "test.unknown"
        val apps = mapOf(player to AppInfo("播放器", "video"))
        val events = listOf(
            Signal(at(9), RESUME, home), Signal(at(10), RESUME, bili),
            Signal(at(10, 2), PAUSE, bili), Signal(at(11), RESUME, player),
            Signal(at(11, 30), PAUSE, player), Signal(at(12), RESUME, other),
            Signal(at(12, 10), PAUSE, other)
        )
        assertEquals(0, ledger.importUsage(events, CollectionPrefs(), at(13), apps, setOf(home)))
        assertNull(dao.rule(player))
        assertEquals(2, ledger.importUsage(events, screen, at(13), apps, setOf(home)))
        assertNull(dao.rule(home))
        assertEquals("播放器", dao.rule(player)!!.appLabel)
        assertEquals("restore", dao.rule(player)!!.defaultPolarity)
        val fallback = dao.rule(other)!!
        assertEquals("drain", fallback.defaultPolarity)
        assertEquals("其他手机使用", dao.activity(fallback.mappedActivityId)!!.name)
        ledger.updateRule(fallback.copy(isIgnored = true))
        val later = listOf(Signal(at(14), RESUME, other), Signal(at(14, 30), PAUSE, other))
        assertEquals(0, ledger.importUsage(later, screen, at(15), apps))
        assertEquals(setOf(player, other), dao.logs().map { it.packageName }.toSet())
    }

    @Test fun earlyExitBelowThresholdReplaysThenReusesTheExternalKey() = runBlocking {
        work(8)
        val base = requireNotNull(dao.day(day.toString())).predictedEndEnergy
        ledger.importUsage(video(40), screen, at(11), emptyMap())
        assertTrue(requireNotNull(dao.day(day.toString())).predictedEndEnergy > base)
        val corrected = video(2)
        ledger.importUsage(corrected, screen, at(11), emptyMap())
        assertEquals(base, requireNotNull(dao.day(day.toString())).predictedEndEnergy, 1e-8)
        assertEquals(1, dao.visitsForDay(day.toString()).size)
        assertEquals(0, ledger.importUsage(corrected, screen, at(11), emptyMap()))
        val actual = corrected + video(1, at(10, 3))
        assertEquals(1, ledger.importUsage(actual, screen, at(11), emptyMap()))
        assertEquals(3, dao.logsForDay(day.toString()).single { it.packageName == bili }.durationMin)
    }

    @Test fun screenCacheReplacesOneDayAndExpiresOldVisitsWithoutCreatingLogs() = runBlocking {
        fun visit(ago: Long, minute: Int) = ScreenVisit(day.minusDays(ago).toString(), bili,
            at(10, minute) - ago * 86400000L, at(10, minute + 1) - ago * 86400000L, "test:$ago:$minute")
        val expired = visit(30, 0)
        val recent = visit(29, 0)
        val first = visit(0, 1)
        val second = visit(0, 3)
        db.withTransaction {
            for (row in listOf(expired, recent, first)) dao.replaceVisits(row.logicalDate, listOf(row))
            dao.replaceVisits(first.logicalDate, listOf(second, first))
        }
        assertEquals(listOf(first, second), dao.visitsForDay(first.logicalDate))
        assertTrue(dao.visitsForDay(expired.logicalDate).isEmpty())
        assertEquals(listOf(recent), dao.visitsForDay(recent.logicalDate))
        assertEquals(listOf(recent, first, second),
            dao.observeVisits(first.logicalDate, recent.startedAt, recent.endedAt).first())
        assertTrue(dao.logs().isEmpty())
        ledger.clear()
        assertTrue(dao.visitsForDay(first.logicalDate).isEmpty())
    }

    @Test fun napRequiresOptInAndLeavesTheDailySleepCapUntouched() = runBlocking {
        work(9)
        val events = listOf(Signal(at(12), ON), Signal(at(12, 35), OFF),
            Signal(at(13), ON), Signal(at(13), UNLOCK))
        assertEquals(0, ledger.importUsage(events, sleep, at(14), emptyMap()))
        val optedIn = sleep.copy(naps = true)
        assertEquals(1, ledger.importUsage(events, optedIn, at(14), emptyMap()))
        assertEquals(0, ledger.importUsage(events, optedIn, at(15), emptyMap()))
        val nap = dao.sessions().single()
        assertEquals("nap", nap.sleepType)
        assertEquals(25, nap.effectiveSleepMin)
        val log = dao.log(requireNotNull(nap.linkedLogId))!!
        assertEquals("nap", dao.activity(log.activityId)!!.code)
        assertEquals(17.0, log.deltaEnergy, 1e-6)
        assertNull(dao.day(day.toString())!!.sleepDurationMin)
    }

    @Test fun oneInterruptedNightCanBeConfirmedCorrectedRestoredAndDiscarded() = runBlocking {
        val later = work(9)
        assertEquals(1, ledger.importUsage(night(), sleep, at(11), emptyMap()))
        val session = dao.pendingSleep().first().single()
        assertEquals("main_sleep", session.sleepType)
        assertEquals(day.atTime(0, 20), LocalDateTime.parse(session.inferredBedtime))
        assertEquals(day.atTime(7, 50), LocalDateTime.parse(session.inferredWaketime))
        assertEquals(1, session.midNightWakeCount)
        assertEquals(8, session.midNightScreenMin)
        assertEquals(450, session.rawSpanMin)
        assertEquals(442, session.effectiveSleepMin)
        val log = dao.log(requireNotNull(session.linkedLogId))!!
        val key = requireNotNull(log.externalRefKey)
        assertEquals("auto_sleep", log.source)
        assertEquals(3, log.feedbackTier)
        assertTrue(log.crossesDayCutoff)
        assertEquals(day.toString(), log.logicalDate)
        val initial = dao.day(day.toString())!!
        assertEquals(442, initial.sleepDurationMin)
        assertEquals(100.0, initial.maxEnergy, 1e-6)
        ledger.confirmSleep(log)
        assertTrue(dao.pendingSleep().first().isEmpty())
        assertEquals(0, ledger.importUsage(night(), sleep, at(12), emptyMap()))
        assertEquals("user_confirmed", dao.sessions().single().status)

        val correctedId = ledger.save(Draft(log.activityId, "restore", 2, 330,
            day.atTime(2, 0), wakeTime = day.atTime(7, 38)), log.id)
        val corrected = dao.imported(key)!!
        assertTrue(corrected.isUserOverridden)
        assertEquals(correctedId, corrected.id)
        val revised = dao.sessions().single()
        assertEquals("user_edited", revised.status)
        assertEquals(correctedId, revised.linkedLogId)
        assertEquals(330, revised.effectiveSleepMin)
        assertEquals(8, revised.midNightScreenMin)
        assertEquals(84.0, dao.day(day.toString())!!.maxEnergy, 1e-6)
        assertEquals(84.0, dao.log(later)!!.energyBefore, 1e-6)
        restoreSnapshot()
        assertEquals(0, ledger.importUsage(night(), sleep, at(13), emptyMap()))
        assertEquals(corrected, dao.imported(key))
        assertEquals(revised, dao.sessions().single())
        ledger.delete(correctedId)
        assertEquals(0, ledger.importUsage(night(), sleep, at(14), emptyMap()))
        assertEquals("discarded", dao.sessions().single().status)
        assertTrue(dao.imported(key)!!.isDeleted)
        assertNull(dao.day(day.toString())!!.sleepDurationMin)
        assertEquals(100.0, dao.log(later)!!.energyBefore, 1e-6)
    }

    @Test fun browserAndMusicAreReclassifiedOnceAndUserOverridesStayLocked() = runBlocking {
        val chrome = "com.android.chrome"
        val game = "com.tencent.tmgp.sgame"
        val media = "media:com.tencent.qqmusic"
        val web = "web:bilibili.com"
        val events = listOf(Signal(at(10), RESUME, chrome), Signal(at(10,15), RESUME, game),
            Signal(at(10,30), PAUSE, game))
        val history = PresenceHistory(listOf(BrowserMark(at(10)+100, chrome, web)),
            listOf(Span(media, at(10), at(11), 60)))
        suspend fun poll(input: PresenceHistory) =
            ledger.importUsage(events, screen, at(12), emptyMap(), presence = input)
        poll(PresenceHistory())
        assertTrue(dao.logsForDay(day.toString()).any { it.packageName == chrome })
        poll(history)
        val result = dao.logsForDay(day.toString())
        assertEquals(listOf(web,game,media), result.map { it.packageName })
        assertEquals(listOf(15,15,30), result.map { it.durationMin })
        assertEquals("screen:web:bilibili.com:${at(10)}", result.first().externalRefKey)
        assertEquals("restore", result.first().polarity)
        assertEquals("game", dao.rule(game)?.categoryTag)
        assertEquals(0, poll(history))
        val corrected = ledger.save(Draft(result.first().activityId,"restore",2,8,
            day.atTime(10,0),"已核对"),result.first().id)
        ledger.delete(result.last().id)
        poll(history.copy(media = listOf(Span(media, at(10), at(11,30), 90))))
        assertEquals(8, dao.log(corrected)?.durationMin)
        assertEquals(2, dao.logsForDay(day.toString()).size)
        val backup = Backup.capture(db)
        backup.validate()
        val out = ByteArrayOutputStream().also { backup.write(it) }
        assertEquals(backup, Backup.read(out.toByteArray().inputStream()))
    }

    @Test fun lanReturnsNewPhoneSiteRuleAndProtectsLocalCounters() = runBlocking {
        val site = "web:docs.example.org"
        val rule = AppRuleDefaults(dao.activities()).suggest(site, null).copy(defaultRatePerHour = 19.0)
        ledger.updateRule(rule)
        db.health().put(HealthSnapshot(day.toString(), HARDWARE, at(11), steps = 2500,
            stepSource = HARDWARE, lastCounter = 77544, counterBoot = 10))
        var remote = newDesktopBook(at(11))
        var watermark: String? = null
        fun send(message: String): String {
            assertFalse(message.contains("lastCounter") || message.contains("counterBoot"))
            val response = SyncEngine.receive(remote, watermark, message)
            val commit = requireNotNull(response.commit)
            remote = commit.book
            watermark = commit.cursor
            return response.response
        }
        val first = ledger.exchangeLan(null, ::send)
        assertEquals(19.0, remote.rules.single { it.packageName == site }.defaultRatePerHour, .001)
        remote = remote.copy(rules = remote.rules.map { if (it.packageName == site) it.copy(defaultRatePerHour = 8.0) else it })
        ledger.exchangeLan(first.cursor, ::send)
        assertEquals(8.0, requireNotNull(dao.rule(site)).defaultRatePerHour, .001)
        assertEquals(77544L, db.health().snapshots().single().lastCounter)
        assertNull(remote.health.single().lastCounter)
    }
}
