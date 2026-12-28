package com.energy.ledger

import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.energy.ledger.data.*
import com.energy.ledger.domain.EnergyEngine
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JournalIntegrationTest {
    /** Only a deliberately disposable verification installation may receive the actual broadcast. */
    @Test fun remoteReplySurvivesAndroidDeliveryAndIsIdempotent() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val delivery = context.packageName == "com.energy.ledger.verification" &&
            InstrumentationRegistry.getArguments().getString("ledgerDisposable") == "true"
        val db = if (delivery) LedgerDatabase.open(context.applicationContext)
            else Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        try {
            val ledger = Ledger(db)
            ledger.initialize()
            val now = LocalDateTime.now()
            val date = EnergyEngine.logicalDate(now).toString()
            val token = UUID.randomUUID().toString()
            val action = NoticeCenter(context).build(Scene.GAP, "补录", "核对", date, token = token)
                .actions.single { !it.remoteInputs.isNullOrEmpty() }
            val payload = Intent()
            val phrase = "写代码 1h，散步 20 分钟"
            RemoteInput.addResultsToIntent(action.remoteInputs, payload,
                Bundle().apply { putCharSequence(REPLY_KEY, phrase) })
            assertEquals(phrase, remoteText(payload))
            val before = db.dao().batches().map { it.id }.toSet()
            repeat(2) {
                if (delivery) action.actionIntent.send(context, 0, payload)
                else ledger.reply(token, requireNotNull(remoteText(payload)))
            }
            val result = withTimeout(30_000) {
                while (db.journal().receipt(token) == null) delay(100)
                requireNotNull(db.journal().receipt(token))
            }
            assertTrue(result.contains("当前"))
            if (delivery) delay(500)
            val posted = db.dao().batches().single { it.id !in before }
            assertEquals(phrase, posted.rawInput)
            val logs = db.dao().logs().filter { it.batchId == posted.id }.sortedBy { it.startedAt }
            assertEquals(listOf(60,20),logs.map { it.durationMin })
            assertEquals(logs.first().endedAt, logs.last().startedAt)
        } finally {
            if (!delivery) db.close()
        }
    }
}
