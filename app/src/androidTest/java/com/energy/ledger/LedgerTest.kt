package com.energy.ledger

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.energy.ledger.data.*
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@org.junit.runner.RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
class LedgerTest {
    private lateinit var db: LedgerDatabase
    private lateinit var ledger: Ledger
    private val day = LocalDateTime.of(2026, 6, 12, 9, 0)

    @Before fun start() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        ledger = Ledger(db)
        runBlocking { ledger.initialize() }
    }

    @After fun close() = db.close()

    @Test fun cacheCalibrationAndDualTracks() = runBlocking {
        val dao = db.dao()
        val today = com.energy.ledger.domain.EnergyEngine.logicalDate(LocalDateTime.now())
        val a = dao.activities().first { it.code == "game" }
        ledger.save(Draft(a.id, "drain", 3, 60, today.atTime(10, 0)))
        ledger.save(Draft(a.id, "restore", 1, 30, today.atTime(13, 0)))
        val p = dao.profile()!!
        assertEquals(1, dao.model(a.id, "drain")!!.sampleCount)
        assertEquals(1, dao.model(a.id, "restore")!!.sampleCount)
        val m = metrics("daily", today, p, dao.days(), dao.logs())
        val report = ledger.generateReport(m, ApiConfig())
        assertEquals("fallback_rule", report.generationStatus)
        assertEquals(report.id, ledger.generateReport(m, ApiConfig()).id)
        assertEquals(1, dao.reports().size)
        val extra = ledger.save(Draft(a.id, "drain", 1, 15, today.atTime(15, 0)))
        ledger.generateReport(metrics("daily", today, p, dao.days(), dao.logs()), ApiConfig())
        ledger.delete(extra)
        assertTrue(ledger.generateReport(m, ApiConfig()).isLatest)
        assertEquals(report.id, dao.reports().single { it.isLatest }.id)
        ledger.calibrate(today, "higher_than_felt")
        ledger.calibrate(today, "higher_than_felt")
        assertEquals(1.03, dao.profile()!!.globalDrainScale, 1e-7)
        ledger.calibrate(today, "accurate")
        assertEquals(1.0, dao.profile()!!.globalDrainScale, 1e-7)
        ledger.resetModel(dao.model(a.id, "restore")!!, today)
        assertEquals(0, dao.model(a.id, "restore")!!.sampleCount)
        assertEquals(1, dao.model(a.id, "drain")!!.sampleCount)
    }

    @Test fun quickWritesOnDisk() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "timing-${java.util.UUID.randomUUID()}.db"
        val disk = Room.databaseBuilder(context, LedgerDatabase::class.java, name).build()
        try {
            val book = Ledger(disk)
            book.initialize()
            val a = book.dao.activities().first { it.code == "work" }
            val costs = (0L until 20L).map { offset ->
                val draft = Draft(a.id, "drain", 2, 15, day.plusMinutes(offset * 15), source = "quick_tap")
                val start = System.nanoTime()
                book.save(draft)
                (System.nanoTime() - start) / 1e6
            }.sorted()
            android.util.Log.i("LedgerTiming", "20 on-disk transactions, median=${costs[10]} ms, max=${costs.last()} ms")
            assertEquals(20, book.dao.logsForDay(day.toLocalDate().toString()).size)
            assertTrue(book.dao.batches().isEmpty())
        } finally {
            disk.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun offlineBatchToReportRoundTrip() = runBlocking {
        val dao = db.dao()
        val catalog = dao.activities()
        val raw = "上午学了两小时数学很累，午睡半小时回血一般，晚上跑步 40 分钟很爽"
        val parsed = Parser.parse(raw, catalog, 240, ApiConfig(), day)
        val drafts = parsed.items.map { item -> item.toDraft(catalog.single { it.code == item.code }) }
        ledger.write(drafts, batch = parsed.batch)
        assertEquals(3, dao.logs().size)
        assertEquals("confirmed", dao.batches().single().status)
        assertTrue(dao.logs().all { it.batchId == parsed.batch.id })
        val metrics = metrics("daily", day.toLocalDate(), dao.profile()!!, dao.days(), dao.logs())
        ledger.generateReport(metrics, ApiConfig())
        val backup = Backup.capture(db)
        val output = java.io.ByteArrayOutputStream()
        backup.write(output)
        ledger.clear()
        Backup.read(output.toByteArray().inputStream()).restore(db)
        assertEquals(backup, Backup.capture(db))
    }

    @Test fun backfillSleepUndoAndRollback() = runBlocking {
        val dao = db.dao()
        val ids = dao.activities().associate { it.code to it.id }
        val morning = Draft(ids.getValue("exercise"), "drain", 3, 60, day)
        val first = ledger.save(morning)
        val original = dao.log(first)!!
        val sleep = ledger.save(Draft(ids.getValue("sleep"), "restore", 2, 330, day.minusHours(8)))
        assertEquals(84.0, dao.log(first)!!.energyBefore, 0.00001)
        assertTrue(dao.log(sleep)!!.crossesDayCutoff)
        ledger.delete(sleep)
        assertEquals(original.energyAfter, dao.log(first)!!.energyAfter, 0.00001)
        assertTrue(dao.log(sleep)!!.isDeleted)
        assertTrue(dao.events().any { it.triggerType == "replay" })
        assertEquals(0, dao.model(morning.activityId, "restore")!!.sampleCount)
        val failure = runCatching { ledger.write(listOf(morning, morning.copy(minutes = 0))) }
        assertTrue(failure.isFailure)
        assertEquals(1, dao.model(morning.activityId, "drain")!!.sampleCount)
        assertEquals(1, dao.logsForDay("2026-06-12").size)
        ledger.delete(first)
        assertEquals(0, dao.model(morning.activityId, "drain")!!.sampleCount)
        assertEquals(100.0, dao.day("2026-06-12")!!.predictedEndEnergy, 0.00001)
    }

    @Test fun editAcrossDatesDoesNotCountTwice() = runBlocking {
        val dao = db.dao()
        val a = dao.activities().first { it.code == "work" }
        val old = Draft(a.id, "drain", 2, 60, day.withHour(1).withMinute(15))
        val id = ledger.save(old)
        val updated = ledger.save(old.copy(start = day, minutes = 45), id)
        assertEquals("2026-06-11", dao.log(id)!!.logicalDate)
        assertTrue(dao.log(id)!!.isDeleted)
        assertEquals("2026-06-12", dao.log(updated)!!.logicalDate)
        assertEquals(0.0, dao.day("2026-06-11")!!.totalDrain, 0.00001)
        assertEquals(1, dao.model(a.id, "drain")!!.sampleCount)
    }
}
