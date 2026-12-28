package com.energy.ledger

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.energy.ledger.data.*
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@org.junit.runner.RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
class ActivityCatalogTest {
    private lateinit var db: LedgerDatabase
    private lateinit var book: Ledger
    private val dao get() = book.dao
    private val day = LocalDate.of(2026, 12, 21)

    @Before fun init() {
        db = Room.inMemoryDatabaseBuilder(InstrumentationRegistry.getInstrumentation().targetContext,
            LedgerDatabase::class.java).build()
        book = Ledger(db)
        runBlocking { book.initialize() }
    }

    @After fun verify() {
        try {
            db.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
        } finally { db.close() }
    }

    private suspend fun custom(): Activity {
        val a = Activity(name = "练琴", defaultDurationMin = 40, category = "兴趣")
        book.saveActivity(a)
        return dao.activity(a.id)!!
    }

    @Test fun physicalDeleteCascadesUnusedModelsIncludingResetCase() = runBlocking {
        val a = custom()
        book.resetModel(dao.model(a.id, "drain")!!, day)
        assertTrue(book.removeActivity(a.id, 0, 0))
        assertNull(dao.activity(a.id))
        assertNull(dao.model(a.id, "drain"))
        assertNull(dao.events().single().activityId)
    }

    @Test fun renameKeepsCodeSnapshotsAndLearnedRatesUnlessExplicitSync() = runBlocking {
        val a = custom()
        val log = book.save(Draft(a.id, "drain", 3, 40, day.atTime(8, 0)))
        val oldRate = dao.model(a.id, "drain")!!
        book.saveActivity(a.copy(name = "乐器练习", defaultDurationMin = 25, defaultPolarity = "restore"))
        val edited = dao.activity(a.id)!!
        assertEquals(a.code, edited.code)
        assertEquals(25, edited.defaultDurationMin)
        assertEquals("练琴", dao.log(log)!!.activityNameSnapshot)
        assertEquals(oldRate, dao.model(a.id, "drain"))
        assertEquals(0, dao.model(a.id, "restore")!!.sampleCount)
        val next = book.save(Draft(a.id, "restore", 2, 25, day.atTime(10, 0)))
        assertEquals("乐器练习", dao.log(next)!!.activityNameSnapshot)
        val balance = dao.day(day.toString())
        book.saveActivity(edited.copy(name = "钢琴"), syncHistory = true)
        assertEquals(listOf("钢琴", "钢琴"), dao.logs().map { it.activityNameSnapshot })
        assertEquals(balance, dao.day(day.toString()))
        assertFalse(book.removeActivity(a.id))
        assertTrue(dao.activity(a.id)!!.isArchived)
        assertEquals(2, dao.logs().size)
        book.delete(next)
        assertEquals(dao.log(log)!!.energyAfter, dao.day(day.toString())!!.predictedEndEnergy, 0.00001)
    }

    @Test fun deletedLogStillPreventsHardDeletionAndArchivedCannotBeLogged() = runBlocking {
        val first = dao.activities().first { it.isPinnedQuick }
        book.saveActivity(first.copy(isPinnedQuick = false))
        val a = custom()
        book.saveActivity(a.copy(isPinnedQuick = true))
        val draft = Draft(a.id, "drain", 2, 40, day.atTime(10, 0))
        book.delete(book.save(draft))
        assertTrue(runCatching { book.removeActivity(a.id, 0, 0) }.isFailure)
        assertFalse(book.removeActivity(a.id, 0, 1))
        assertTrue(dao.activity(a.id)!!.isArchived)
        assertFalse(dao.activity(a.id)!!.isPinnedQuick)
        assertFalse(dao.observeActivities().first().any { it.id == a.id })
        assertTrue(runCatching { book.save(draft) }.isFailure)
        book.restoreActivity(a.id)
        assertTrue(dao.observeActivities().first().any { it.id == a.id && !it.isPinnedQuick })
        assertTrue(dao.logs().single().isDeleted)
    }

    @Test fun referencedOnlyActivityRebindsEveryRuleAndNeverPointsAtItself() = runBlocking {
        val a = custom()
        val one = AppEnergyRule("org.test.one", "阅读", "study", a.id, "drain", 16.0)
        val two = one.copy(packageName = "org.test.two", isIgnored = true, autoImportEnabled = false)
        dao.putRules(listOf(one, two))
        assertFalse(book.removeActivity(a.id, 2, 0))
        assertTrue(dao.activity(a.id)!!.isArchived)
        val game = dao.activities().single { it.code == "game" }
        for (original in listOf(one, two)) {
            val current = dao.rules().single { it.packageName == original.packageName }
            assertEquals(original.copy(mappedActivityId = game.id, updatedAt = current.updatedAt), current)
        }
        book.restoreActivity(a.id)
        assertEquals(0, book.catalog.ruleCount(a.id))
        val references = book.catalog.ruleCount(game.id)
        assertTrue(references >= 3)
        assertFalse(book.removeActivity(game.id))
        val fallback = dao.activities().single { it.code == "other_phone" }
        assertFalse(fallback.isArchived)
        assertEquals(2, dao.models().count { it.activityId == fallback.id })
        assertEquals(0, book.catalog.ruleCount(game.id))
        assertEquals(references, book.catalog.ruleCount(fallback.id))
    }

    @Test fun archiveFailureRollsBackRebindingAndFallbackCreation() = runBlocking {
        val game = dao.activities().single { it.code == "game" }
        val before = Backup.capture(db)
        db.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER deny_archive BEFORE UPDATE ON activities WHEN NEW.is_archived = 1
            BEGIN SELECT RAISE(ABORT, 'test'); END
        """)
        assertTrue(runCatching { book.removeActivity(game.id) }.isFailure)
        assertEquals(before, Backup.capture(db))
    }

    @Test fun sleepAndNapRemainProtectedAfterRenameAndCanHide() = runBlocking {
        val protected = dao.activities().filter { it.protectedSleep }
        assertEquals(2, protected.size)
        protected.forEach { a ->
            book.saveActivity(a.copy(name = a.name + "记录", isPinnedQuick = false))
            val updated = dao.activity(a.id)!!
            assertFalse(updated.isPinnedQuick)
            assertTrue(runCatching { book.removeActivity(a.id) }.isFailure)
            assertTrue(runCatching { book.saveActivity(updated.copy(defaultDurationMin = 42)) }.isFailure)
            assertTrue(runCatching { book.saveActivity(updated.copy(defaultPolarity = "drain")) }.isFailure)
        }
        book.resetNames()
        assertEquals(protected.map { it.name }, dao.activities().filter { it.protectedSleep }.map { it.name })
    }

    @Test fun reorderAndHideBuiltInsWithoutHistory() = runBlocking {
        val first = dao.activities().first()
        book.moveActivity(first.id, 1)
        assertEquals(first.id, dao.activities().filter { it.isPinnedQuick }[1].id)
        assertFalse(book.removeActivity(first.id, book.catalog.ruleCount(first.id), 0))
        assertTrue(dao.activity(first.id)!!.isArchived)
        book.restoreActivity(first.id)
        assertFalse(dao.activity(first.id)!!.isArchived)
    }
}
