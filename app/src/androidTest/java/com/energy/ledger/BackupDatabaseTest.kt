package com.energy.ledger

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.energy.ledger.data.CompanionProfile
import com.energy.ledger.data.Backup
import com.energy.ledger.data.capture
import com.energy.ledger.data.restore
import com.energy.ledger.data.restoreAndReplay
import com.energy.ledger.data.AutoSleepSession
import com.energy.ledger.data.Ledger
import com.energy.ledger.data.LedgerDatabase
import com.energy.ledger.data.clear
import com.energy.ledger.data.demo
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
class BackupDatabaseTest {
    @Test fun restoreReplacesAllTablesAndRollsBackAfterInsertFailure() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        try {
            val ledger = Ledger(db)
            ledger.initialize()
            ledger.demo(LocalDate.of(2026, 12, 22))
            ledger.delete(db.dao().logs().last().id)
            val nap = db.dao().activities().single { it.code == "nap" }
            val row = db.dao().logs().first { it.activityId == nap.id }
            db.dao().putSessions(listOf(AutoSleepSession(logicalDate = row.logicalDate, sleepType = "nap",
                inferredBedtime = row.logicalDate + "T13:05", inferredWaketime = row.logicalDate + "T13:30",
                rawSpanMin = 25, effectiveSleepMin = 25, signalsJson = "[]", confidenceScore = 0.9,
                linkedLogId = row.id)))
            db.dao().putCompanion(CompanionProfile(memory = "常散步", customFallbackLines = listOf("走走", "歇会")))
            val snapshot = Backup.capture(db)
            assertTrue(snapshot.rules.isNotEmpty())
            assertEquals(row.id, snapshot.sessions.single().linkedLogId)
            val output = ByteArrayOutputStream()
            snapshot.write(output)
            val saved = Backup.read(output.toByteArray().inputStream())
            ledger.clear()
            val reset = Backup.capture(db)
            assertTrue(reset.logs.isEmpty())
            // Simulate a database write failure after the old data has already been cleared.
            val sql = db.openHelper.writableDatabase
            sql.execSQL("CREATE TRIGGER deny_log BEFORE INSERT ON energy_logs BEGIN SELECT RAISE(ABORT, 'full'); END")
            assertTrue(runCatching { saved.restore(db) }.isFailure)
            assertEquals(reset, Backup.capture(db))
            sql.execSQL("DROP TRIGGER deny_log")
            saved.restore(db)
            assertEquals(snapshot, Backup.capture(db))
            sql.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
        } finally {
            db.close()
        }
    }
}
