package com.energy.ledger

import android.os.Build
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.energy.ledger.data.*
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Same offline source, transaction code and Room schema run in Robolectric and on the isolated device. */
@RunWith(AndroidJUnit4::class)
class HealthIntegrationTest {
    private val day = LocalDate.of(2026, 11, 16)
    private val date = day.toString()
    private val now = day.atTime(20, 0).epoch()
    private val window = HealthWindow(now, 240, 7)
    private val prefs = HealthPrefs(connect = true)
    private val ride = Workout("ride", day.atTime(17, 0).epoch(), day.atTime(17, 45).epoch(), "骑行")
    private val night = HealthNight("watch", day.minusDays(1).atTime(23, 0).epoch(), day.atTime(7, 0).epoch(),
        80, 280, 100, 20)
    private val data = HealthBatch(Metric.entries.toSet(), listOf(night), listOf(ride),
        mapOf(day to Measures(8500, 76, 57, 40.0)))
    private lateinit var ledger: Ledger
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val health get() = ledger.db.health()

    @Before fun setup() {
        ledger = Ledger(Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).allowMainThreadQueries().build())
        runBlocking { ledger.initialize() }
    }
    @After fun finish() = ledger.db.close()

    private inner class Source(var access: HealthAccess, var batch: HealthBatch = data) : HealthDataSource {
        var reads = 0
        var counterReads = 0
        var granted = emptySet<Metric>()
        var throws = false
        var total = 900L
        override suspend fun access() = access
        override suspend fun read(window: HealthWindow, metrics: Set<Metric>, token: String?): HealthBatch {
            reads++
            if (throws) throw SecurityException("revoked")
            granted = metrics
            return batch
        }
        override suspend fun counter(): CounterReading {
            counterReads++
            return CounterReading(total, 33)
        }
    }

    @Test fun sdkAvailabilityNoGrantAndRevocationKeepManualLedgerWorking() = runBlocking {
        if (Build.VERSION.SDK_INT < 28) assertEquals(HealthService.UNAVAILABLE, SystemHealth(context).access().service)
        val fake = Source(HealthAccess())
        for (service in HealthService.entries) {
            fake.access = HealthAccess(service)
            ledger.syncHealth(fake, prefs, window, false)
        }
        fake.access = HealthAccess(HealthService.AVAILABLE, Metric.entries.toSet(), true, false)
        ledger.syncHealth(fake, prefs.copy(background = true), window, true)
        assertEquals(0, fake.reads)
        fake.throws = true
        assertTrue(ledger.syncHealth(fake, prefs, window, false).result.partial)
        assertTrue(health.snapshots().isEmpty())
        val activity = ledger.dao.activities().first { it.code == "study" }
        ledger.save(Draft(activity.id, "drain", 2, 30, day.atTime(12, 0)))
        assertEquals(30, ledger.dao.logsForDay(date).single().durationMin)
    }

    @Test fun permissionRevokedDuringAPageReadDiscardsBothDataAndCursor() = runBlocking {
        var revoked = false
        val source = object : HealthDataSource {
            override suspend fun access() = if (revoked) HealthAccess() else
                HealthAccess(HealthService.AVAILABLE, Metric.entries.toSet())
            override suspend fun read(window: HealthWindow, metrics: Set<Metric>, token: String?): HealthBatch {
                revoked = true
                return data.copy(nextToken = "must-not-commit")
            }
        }
        val pass = ledger.syncHealth(source, prefs, window, false)
        assertNull(pass.nextToken)
        assertTrue(pass.result.partial && pass.read.isEmpty())
        assertTrue(health.snapshots().isEmpty())
        assertTrue(health.receipts().isEmpty())
        assertTrue(ledger.dao.logs().isEmpty())
    }

    @Test fun limitedGrantsAndHardwareDoNotLeakOrDoubleCountMetrics() = runBlocking {
        val p = prefs.copy(counter = true)
        val fake = Source(HealthAccess(HealthService.AVAILABLE, setOf(Metric.RESTING), hasCounter = true, counterGranted = true))
        ledger.syncHealth(fake, p, window, false)
        fake.total += 370
        ledger.syncHealth(fake, p, window.copy(now = now + 60000), false)
        val sample = health.snapshots().single()
        assertEquals(370L, sample.steps)
        assertEquals(HARDWARE, sample.stepSource)
        assertEquals(57, sample.restingBpm)
        assertNull(sample.heartBpm)
        assertNull(sample.sleepMin)
        assertTrue(ledger.dao.logs().isEmpty())
        assertEquals(setOf(Metric.RESTING), fake.granted)
        fake.access = fake.access.copy(grants = setOf(Metric.STEPS))
        ledger.syncHealth(fake, p, window.copy(now = now + 120000), false)
        assertEquals(2, fake.counterReads)
        val connected = health.snapshots().single()
        assertEquals(8500L, connected.steps)
        assertEquals(HEALTH_CONNECT, connected.stepSource)
        assertNull(connected.lastCounter)
        assertNull(connected.hrvMs)
        assertEquals(57, connected.restingBpm)
    }

    @Test fun retiredSampleCannotPostFromAnOldNotificationAndUsesActualArrivalTime() = runBlocking {
        val today = com.energy.ledger.domain.EnergyEngine.logicalDate(java.time.LocalDateTime.now())
        ledger.demo(today, legacyReceipt = true)
        val snapshots = health.snapshots()
        val viewed = System.currentTimeMillis()
        assertEquals(7, snapshots.size)
        assertTrue(snapshots.all { it.source == DEMO_HEALTH && it.changedAt <= viewed })
        assertFalse(showBodyRecap(snapshots, viewed, viewed))
        val walk = health.receipts().single()
        assertEquals("suggested", walk.state)
        assertTrue(ledger.resolveWorkout(walk.token(), true, viewed).contains("历史样本"))
        assertTrue(ledger.dao.logs().none { it.source == HEALTH_EXERCISE })
        assertNull(health.receipts().single().logId)
    }

    @Test fun demoLeavesDatesWithRealObservationsOrManualEntriesUntouched() = runBlocking {
        ledger.applyHealth(window, prefs, data)
        val before = health.snapshots().single()
        val beforeLogs = ledger.dao.logsForDay(date)
        ledger.demo(day)
        assertEquals(before, health.snapshots().single { it.date == date })
        assertEquals(beforeLogs, ledger.dao.logsForDay(date))
        assertEquals(listOf(before), health.snapshots().observations())
    }

    @Test fun sevenDaysAreIdempotentWithConcurrentAndPartialSyncAndBackup() = runBlocking {
        val source = Seed.healthSource()
        val first = ledger.syncHealth(source, prefs, window, false)
        assertEquals(7, first.result.updated)
        val original = health.snapshots()
        val bookings = ledger.dao.logs()
        assertEquals(7, bookings.size)
        assertEquals(11, health.receipts().size)
        assertEquals(4, health.receipts().count { it.state == "suggested" })
        coroutineScope {
            List(3) { async(Dispatchers.IO) { ledger.syncHealth(source, prefs, window.copy(now = now + 2000), false) } }
                .awaitAll().forEach { assertEquals(0, it.result.posted) }
        }
        assertEquals(original, health.snapshots())
        assertEquals(bookings, ledger.dao.logs())
        val capture = Backup.capture(ledger.db)
        val bytes = ByteArrayOutputStream().also { capture.write(it) }.toByteArray()
        val decoded = Backup.read(bytes.inputStream())
        assertEquals(7, decoded.schemaVersion)
        assertEquals(capture, decoded)
        ledger.clear()
        assertEquals(0, health.receipts().size)
        decoded.restoreAndReplay(ledger, false)
        assertEquals(original, health.snapshots())
        assertEquals(11, health.receipts().size)
        assertEquals(0, ledger.syncHealth(source, prefs, window, false).result.posted)
        val stepChange = HealthBatch(setOf(Metric.STEPS), measures = mapOf(day to Measures(12010)), failed = true)
        ledger.applyHealth(window, prefs, stepChange)
        assertEquals(12010L, health.snapshots().last().steps)
        assertEquals(original.last().sleepMin, health.snapshots().last().sleepMin)
        assertEquals(11, health.receipts().size)
    }

    @Test fun watchSleepSupersedesOnlyUnconfirmedInferenceAndManualAlwaysWins() = runBlocking {
        ledger.simulateUsage(day, sleep = true)
        val estimated = ledger.dao.logsForDay(date).single()
        assertEquals("auto_sleep", estimated.source)
        ledger.applyHealth(window, prefs, data)
        val watch = ledger.dao.logsForDay(date).single()
        assertEquals(HEALTH_SLEEP, watch.source)
        assertEquals(estimated.id, watch.id)
        assertEquals(460, ledger.dao.day(date)?.sleepDurationMin)
        assertTrue(watch.crossesDayCutoff)
        assertEquals(80, health.snapshots().single().deepMin)
        assertEquals("discarded", ledger.dao.sessions().single().status)
        ledger.simulateUsage(day, sleep = true)
        assertEquals(watch, ledger.dao.logsForDay(date).single())
        val manualId = ledger.save(Draft(watch.activityId, "restore", 2, 360, day.atTime(0, 15)))
        ledger.applyHealth(window, prefs, data)
        assertEquals(manualId, ledger.dao.logsForDay(date).single().id)
        assertEquals(360, ledger.dao.day(date)?.sleepDurationMin)
        ledger.delete(manualId)
        ledger.applyHealth(window, prefs, data)
        ledger.simulateUsage(day, sleep = true)
        assertTrue(ledger.dao.logsForDay(date).isEmpty())
    }

    @Test fun confirmedEstimateAndPreviouslyManualNightsAreNotReplaced() = runBlocking {
        ledger.simulateUsage(day, sleep = true)
        val old = ledger.dao.logsForDay(date).single()
        ledger.confirmSleep(old)
        ledger.applyHealth(window, prefs, data)
        assertEquals(old, ledger.dao.logsForDay(date).single())
        ledger.clear()
        val main = ledger.dao.activities().single { it.code == "sleep" }
        val id = ledger.save(Draft(main.id, "restore", 1, 250, day.atTime(1, 0)))
        ledger.applyHealth(window, prefs, data)
        assertEquals(id, ledger.dao.logsForDay(date).single().id)
    }

    @Test fun wakeBeforeCustomBoundaryGoesToYesterdayAndEditedSleepStaysLocked() = runBlocking {
        ledger.cutoff(480)
        val w = window.copy(cutoff = 480)
        ledger.applyHealth(w, prefs, data)
        val key = day.minusDays(1).toString()
        val before = ledger.dao.logsForDay(key).single()
        assertEquals(460, before.durationMin)
        val id = ledger.save(Draft(before.activityId, "restore", 3, 425, night.start.localTime(),
            note = "我的实际睡眠", wakeTime = night.end.localTime()), before.id)
        ledger.applyHealth(w, prefs, data.copy(nights = listOf(night.copy(awake = 40))))
        assertEquals(460, health.snapshots().single { it.date == key }.sleepMin)
        ledger.applyHealth(w, prefs, data.copy(nights = listOf(night.copy(light = 260, awake = 40))))
        val after = ledger.dao.logsForDay(key).single()
        assertEquals(id, after.id)
        assertEquals(425, after.durationMin)
        assertEquals(440, health.snapshots().single { it.date == key }.sleepMin)
        ledger.delete(after.id)
        ledger.applyHealth(w, prefs, data)
        assertTrue(ledger.dao.logsForDay(key).isEmpty())
    }

    @Test fun referenceSuggestionAutoAndStaleCallbacksShareOneReceipt() = runBlocking {
        ledger.applyHealth(window, prefs.copy(exercise = ExerciseMode.REFERENCE), data)
        assertEquals("reference", health.receipts().last().state)
        ledger.applyHealth(window, prefs, data)
        val option = health.receipts().single { it.state == "suggested" }
        val replies = coroutineScope { List(3) { async(Dispatchers.IO) {
            ledger.resolveWorkout(option.token(), true, now)
        } }.awaitAll() }
        assertEquals(1, replies.count { it.startsWith("已入账") })
        val booked = ledger.dao.logsForDay(date).single { it.source == HEALTH_EXERCISE }
        assertEquals(45, booked.durationMin)
        assertEquals(0, ledger.dao.model(booked.activityId, booked.polarity)?.sampleCount)
        val id = ledger.save(Draft(booked.activityId, "drain", 3, 60, day.atTime(14, 0), "私有备注"), booked.id)
        val auto = prefs.copy(exercise = ExerciseMode.AUTO)
        val correction = data.copy(exercises = listOf(ride.copy(end = ride.end + 60000)))
        ledger.applyHealth(window, auto, correction)
        assertEquals("私有备注", ledger.dao.log(id)?.note)
        assertEquals(1, ledger.dao.logsForDay(date).count { it.source == HEALTH_EXERCISE })
        ledger.delete(id)
        ledger.applyHealth(window, auto, data.copy(exercises = listOf(ride.copy(id = "other-watch"))))
        assertEquals(0, ledger.dao.logsForDay(date).count { it.source == HEALTH_EXERCISE })
        assertEquals("booked", health.receipts().last().state)
    }

    @Test fun rejectOverlapDeletionRevocationAndIgnoreCannotBeOverwritten() = runBlocking {
        val study = ledger.dao.activities().single { it.code == "study" }
        ledger.applyHealth(window, prefs, data)
        val t = health.receipts().last().token()
        ledger.save(Draft(study.id, "drain", 2, 40, day.atTime(17, 20)))
        assertTrue(ledger.resolveWorkout(t, true, now).contains("未重复"))
        assertEquals("occupied", health.receipts().last().state)
        ledger.clear()
        ledger.applyHealth(window, prefs, data)
        ledger.resolveWorkout(t, false, now)
        ledger.applyHealth(window, prefs.copy(exercise = ExerciseMode.AUTO), data)
        assertEquals("ignored", health.receipts().last().state)
        ledger.clear()
        ledger.applyHealth(window, prefs, data)
        ledger.applyHealth(window, prefs, data.copy(exercises = emptyList()))
        assertEquals("withdrawn", health.receipts().last().state)
        assertFalse(ledger.resolveWorkout(t, true, now).startsWith("已入账"))
        ledger.clear()
        val source = Source(HealthAccess(HealthService.AVAILABLE, Metric.entries.toSet()))
        ledger.syncHealth(source, prefs, window, false, stillAllowed = { false })
        assertTrue(health.snapshots().isEmpty())
        assertTrue(ledger.dao.logs().isEmpty())
    }

    @Test fun automaticExercisePostsOnlyOnceAndMapsWalkingToRecovery() = runBlocking {
        val walk = Workout("walk", day.atTime(12, 0).epoch(), day.atTime(12, 30).epoch(), "步行")
        val input = data.copy(exercises = listOf(ride, walk))
        val auto = prefs.copy(exercise = ExerciseMode.AUTO)
        repeat(3) { ledger.applyHealth(window, auto, input) }
        val logs = ledger.dao.logsForDay(date).filter { it.source == HEALTH_EXERCISE }
        assertEquals(2, logs.size)
        assertEquals("restore", logs.first().polarity)
        assertEquals("drain", logs.last().polarity)
        assertEquals(3, health.receipts().size)
        ledger.delete(logs.last().id)
        ledger.applyHealth(window, auto, input)
        assertEquals(1, ledger.dao.logsForDay(date).count { it.source == HEALTH_EXERCISE })
    }

    @Test fun officialRecordsMapStagesDurationsAndSportKinds() {
        val start = Instant.ofEpochMilli(night.start)
        fun t(minutes: Long) = start.plusSeconds(minutes * 60)
        val record = SleepSessionRecord(start, null, t(480), null, Metadata.manualEntryWithId("sleep1"),
            stages = listOf(SleepSessionRecord.Stage(start, t(90), SleepSessionRecord.STAGE_TYPE_DEEP),
                SleepSessionRecord.Stage(t(90), t(390), SleepSessionRecord.STAGE_TYPE_LIGHT),
                SleepSessionRecord.Stage(t(390), t(410), SleepSessionRecord.STAGE_TYPE_AWAKE),
                SleepSessionRecord.Stage(t(410), t(420), SleepSessionRecord.STAGE_TYPE_OUT_OF_BED),
                SleepSessionRecord.Stage(t(420), t(480), SleepSessionRecord.STAGE_TYPE_REM)))
        assertEquals(HealthNight("sleep1", night.start, night.end, 90, 300, 60, 30), record.night())
        val examples = mapOf(ExerciseSessionRecord.EXERCISE_TYPE_WALKING to "步行",
            ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING to "力量",
            ExerciseSessionRecord.EXERCISE_TYPE_BIKING to "骑行", ExerciseSessionRecord.EXERCISE_TYPE_RUNNING to "跑步")
        examples.forEach { (kind, label) ->
            val source = ExerciseSessionRecord(start, null, t(35), null, Metadata.manualEntryWithId("type"), kind)
            assertEquals(label, source.workout().type)
        }
    }

    @Test fun delayedWatchReplacesPhoneOnceButNotAnIgnoredOrCorrectedWorkout() = runBlocking {
        val run = Workout("run-1", day.atTime(18,0).epoch(), day.atTime(18,30).epoch(), "跑步")
        val mobile = Workout("run-2", day.atTime(18,1).epoch(), day.atTime(18,29).epoch(), "跑步")
        val one = HealthBatch(setOf(Metric.EXERCISE), exercises = listOf(mobile),
            exercisePriorities = mapOf(mobile to HealthOriginTier.PHONE.priority))
        val both = one.copy(exercises = listOf(mobile, run), exercisePriorities =
            one.exercisePriorities + (run to HealthOriginTier.WATCH.priority))
        val auto = prefs.copy(exercise = ExerciseMode.AUTO)
        ledger.applyHealth(window, auto, one)
        val first = ledger.dao.logsForDay(date).single()
        assertEquals(28, first.durationMin)
        repeat(2) { ledger.applyHealth(window, auto, both) }
        assertEquals(listOf(run), health.snapshots().single().workouts())
        val saved = ledger.dao.logsForDay(date).single()
        assertEquals(first.id, saved.id)
        assertEquals(30, saved.durationMin)
        ledger.delete(saved.id)
        ledger.applyHealth(window, auto, both)
        assertTrue(ledger.dao.logsForDay(date).isEmpty())
        ledger.clear()
        ledger.applyHealth(window, prefs, one)
        val option = health.receipts().single()
        ledger.resolveWorkout(option.token(), false, now)
        ledger.applyHealth(window, auto, both)
        assertTrue(ledger.dao.logsForDay(date).isEmpty())
        assertEquals("ignored", health.receipts().single().state)
        ledger.clear()
        ledger.applyHealth(window, prefs, one)
        ledger.applyHealth(window, prefs, both)
        assertEquals(run, health.receipts().single { it.state == "suggested" }.exercise())
    }

    @Test fun watchBeatsHardwareAcrossPartialReadsAndSwitchInvalidatesToken() = runBlocking {
        val all = setOf(Metric.STEPS)
        val source = Source(HealthAccess(HealthService.AVAILABLE, all, hasCounter = true, counterGranted = true))
        val enabled = prefs.copy(counter = true)
        val counter = CounterReading(8000, 1)
        ledger.applyHealth(window, enabled, HealthBatch(), counter)
        ledger.applyHealth(window, enabled, HealthBatch(), counter.copy(total = 10000))
        val batch = HealthBatch(all, measures = mapOf(day to Measures(steps = 2000)))
        ledger.applyHealth(window, enabled, batch, counter.copy(total = 12500))
        ledger.applyHealth(window, enabled, HealthBatch(failed = true), counter.copy(total = 14000))
        val saved = health.snapshots().single()
        assertEquals(2000L, saved.steps)
        assertEquals(HEALTH_CONNECT, saved.stepSource)
        assertNull(saved.lastCounter)
        assertNull(saved.counterBoot)
        val watch = ledger.syncHealth(source, enabled, window, false)
        val phone = ledger.syncHealth(source, enabled.copy(watchFirst = false), window, false)
        assertNotEquals(watch.key, phone.key)
    }

    @Test fun grantedButEmptyStepDayCanUseCounterUntilWatchPublishes() = runBlocking {
        val allowed = setOf(Metric.STEPS)
        val fake = Source(HealthAccess(HealthService.AVAILABLE, allowed, hasCounter = true, counterGranted = true),
            HealthBatch(allowed, nextToken = "empty"))
        val p = prefs.copy(counter = true)
        ledger.syncHealth(fake, p, window, false)
        fake.total += 3500
        fake.batch = HealthBatch(nextToken = "still-empty")
        ledger.syncHealth(fake, p, window, false)
        assertEquals(3500L, health.snapshots().single().steps)
        fake.batch = HealthBatch(allowed, measures = mapOf(day to Measures(steps = 2000)))
        ledger.syncHealth(fake, p, window, false)
        assertEquals(2000L, health.snapshots().single().steps)
        assertEquals(2, fake.counterReads)
        fake.batch = HealthBatch(failed = true)
        ledger.syncHealth(fake, p, window, false)
        assertEquals(2000L, health.snapshots().single().steps)
        assertEquals(2, fake.counterReads)
    }
}
