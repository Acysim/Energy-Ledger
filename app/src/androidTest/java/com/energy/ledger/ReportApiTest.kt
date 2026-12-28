package com.energy.ledger

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.energy.ledger.data.*
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
class ReportApiTest {
    @Test fun fallbackReasonSurvivesCacheAndOnlyManualRetryCallsTheModel() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        try {
            val ledger = Ledger(db)
            ledger.initialize()
            val today = LocalDate.now()
            val a = ledger.dao.activities().first { it.code == "work" }
            ledger.save(Draft(a.id, "drain", 2, 60, today.atTime(9, 0)))
            val m = metrics("daily", today, ledger.dao.profile()!!, ledger.dao.days(), ledger.dao.logs())
            MockWebServer().use { server ->
                val api = ApiConfig(server.url("/api/paas/v4").toString(), "mock-test-key", "glm-5")
                server.enqueue(MockResponse().setResponseCode(429)
                    .setBody("""{"error":{"message":"private quota message"}}"""))
                val first = ledger.generateReport(m, api)
                assertEquals("fallback_rule", first.generationStatus)
                assertTrue(first.fallbackReason.orEmpty().contains("429"))
                assertFalse(first.confidenceNote.contains("private"))
                assertEquals(first, ledger.generateReport(m, api))
                assertEquals(1, server.requestCount)
                val narrative = localNarrative(m).copy(headline = "今日节奏平稳", suggestions = listOf("适当休息"))
                val content = "<think>忽略 {}</think>\n```json\n" + Json.encodeToString(narrative) + "\n```"
                val response = buildJsonObject {
                    putJsonArray("choices") { addJsonObject { putJsonObject("message") { put("content", content) } } }
                }
                server.enqueue(MockResponse().setBody(response.toString()))
                val next = ledger.generateReport(m, api, retryLocal = true)
                assertEquals("ok", next.generationStatus)
                assertNull(next.fallbackReason)
                assertTrue(next.reportJson.contains("今日节奏平稳"))
                assertEquals(next.id, ledger.generateReport(m, api).id)
                assertEquals(2, server.requestCount)
                assertEquals("/api/paas/v4/chat/completions", server.takeRequest().path)
                assertTrue(server.takeRequest().body.readUtf8().contains("response_format"))
            }
        } finally { db.close() }
    }
}
