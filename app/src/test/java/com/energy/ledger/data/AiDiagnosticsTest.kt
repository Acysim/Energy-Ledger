package com.energy.ledger.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences as Stored
import androidx.datastore.preferences.core.emptyPreferences
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class AiDiagnosticsTest {
    private class MemorySettings(private val beforeCommit: suspend () -> Unit = {}) : DataStore<Stored> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (t: Stored) -> Stored): Stored {
            beforeCommit()
            return transform(data.value).also { data.value = it }
        }
    }

    @Test fun connectionTestSnapshotMatchesBusinessConfigAndOnlyChangesInvalidateCache() = runBlocking {
        val repository = AiConfigRepository(MemorySettings())
        val draft = ApiConfig(" https://relay.example.com/compatible-mode/v1/ ", model = " custom-model ")
        repository.preview(ApiProvider.CUSTOM, draft)
        assertEquals(ApiProvider.DEEPSEEK, repository.values.first().provider)
        val tested = repository.save(ApiProvider.CUSTOM, draft)
        val active = repository.config()
        assertEquals("https://relay.example.com/compatible-mode/v1/chat/completions", tested.endpoint())
        assertEquals(tested.endpoint(), active.endpoint())
        assertEquals("custom-model", active.model)
        assertEquals(tested.model, active.model)
        assertEquals(tested.revision, active.revision)
        assertEquals(ApiProvider.CUSTOM, repository.values.first().provider)
        assertEquals(tested.revision, repository.save(ApiProvider.CUSTOM, draft).revision)
        val changed = repository.save(ApiProvider.CUSTOM, ApiConfig(draft.baseUrl, model = "new-model"))
        assertTrue(changed.revision > tested.revision)
        assertEquals(changed.revision, repository.values.first().revision)
    }

    @Test fun thinkingPreferenceSurvivesActivationAndRecreationAndInvalidatesWarmCache() = runBlocking {
        val storage = MemorySettings()
        val settings = AiConfigRepository(storage)
        val initial = settings.config()
        assertTrue(initial.preferNoThinking)
        settings.setPreferNoThinking(false)
        val changed = settings.config()
        assertTrue(changed.revision > initial.revision)
        settings.setPreferNoThinking(false)
        assertEquals(changed.revision, settings.config().revision)
        val tested = settings.save(ApiProvider.SILICONFLOW, ApiConfig(ApiProvider.SILICONFLOW.baseUrl))
        assertFalse(tested.preferNoThinking)
        val reloaded = AiConfigRepository(storage)
        assertFalse(reloaded.values.first().preferNoThinking)
        assertFalse(reloaded.config().preferNoThinking)
    }

    @Test fun immediatelyStartingAnotherTaskWaitsForActivation() = runBlocking {
        val allowCommit = CompletableDeferred<Unit>()
        val repository = AiConfigRepository(MemorySettings { allowCommit.await() })
        val tested = async(start = CoroutineStart.UNDISPATCHED) {
            repository.save(ApiProvider.KIMI, ApiConfig(ApiProvider.KIMI.baseUrl, model = "fresh"))
        }
        val task = async(start = CoroutineStart.UNDISPATCHED) { repository.config() }
        assertFalse(task.isCompleted)
        allowCommit.complete(Unit)
        assertEquals(tested.await().endpoint(), task.await().endpoint())
        assertEquals("fresh", task.await().model)
    }

    @Test fun dnsOfflineConnectReadAndWriteTimeoutStayDistinct() {
        val dns = UnknownHostException("private host")
        val timeout = SocketTimeoutException("timeout")
        assertTrue("无网络" in dns.networkReason(offline = true))
        assertTrue("DNS" in dns.networkReason())
        assertTrue("连接超时" in timeout.networkReason(RequestPhase.CONNECT))
        assertTrue("写入超时" in timeout.networkReason(RequestPhase.WRITE))
        val reason = timeout.networkReason(RequestPhase.READ, offline = true)
        assertTrue("读取超时" in reason && "模型" in reason)
        assertFalse("无网络" in reason)
        val config = ApiConfig()
        val details = timeout.aiDetails(config)
        assertTrue("超时" in details && config.endpoint() in details)
        assertFalse("private host" in dns.aiDetails(config))
    }

    @Test fun malformedJsonShowsRedactedExcerptOnlyInMemory() {
        val config = ApiConfig(key = "secret-credential")
        val raw = "<think>private <THINK>other</THINK></think>缺少大括号 secret-credential " +
            "Bearer other-secret " + "x".repeat(200) + "<think>unfinished"
        val error = assertThrows(InvalidAiResult::class.java) {
            decodeAiContent(raw, "格式错误") { it }
        }
        val details = error.aiDetails(config, raw)
        assertTrue("JSON" in details && "缺少大括号" in details)
        assertTrue(config.endpoint() in details)
        assertTrue(details.endsWith("…"))
        assertFalse("无网络" in details)
        assertFalse(listOf("private", "other", "unfinished", "secret").any { it in details })
        assertFalse("缺少大括号" in error.fallbackReason())
        assertEquals("正文", stripThinking("正文<think>unfinished private"))
        assertEquals("正文", stripThinking("private</think>正文"))
    }

    @Test fun batchKeepsAccurateDiagnosticAlongsideEditableLocalFallback() = runBlocking {
        val config = ApiConfig(key = "sample-token")
        val catalog = Seed.activities()
        val timeout = Parser.parse("阅读一小时", catalog, 240, config) { _, _, _ ->
            throw SocketTimeoutException("Read timed out")
        }
        assertTrue("读取超时" in timeout.details.orEmpty())
        assertTrue(config.endpoint() in timeout.details.orEmpty())
        val malformed = Parser.parse("阅读一小时", catalog, 240, config) { _, _, _ ->
            ChatReply("<think>private</think>无法提供结构化数据", "sample-model", null)
        }
        assertTrue("JSON" in malformed.details.orEmpty())
        assertTrue("无法提供结构化数据" in malformed.details.orEmpty())
        assertFalse("private" in malformed.details.orEmpty())
        for (result in listOf(timeout, malformed)) {
            assertEquals(60, result.items.single().minutes)
            assertEquals("local_rule", result.batch.modelName)
            assertFalse("无网络" in result.fallbackReason.orEmpty())
            assertFalse("无法提供结构化数据" in result.batch.toString())
        }
    }

    @Test fun actual400IncludesRequestedUrlAndRedactedServerSummaryWithoutRetry() = runBlocking {
        MockWebServer().use { server ->
            val config = ApiConfig(server.url("/api/paas/v4").toString(), "private-key", "unknown-model")
            server.enqueue(MockResponse().setResponseCode(400)
                .setBody("""{"error":{"message":"unknown model: private-key"}}"""))
            server.enqueue(MockResponse().setResponseCode(500))
            val error = runCatching { OpenAiCompatibleClient.completeJson(config, "JSON", "hello") }
                .exceptionOrNull() as ApiException
            val details = error.aiDetails(config)
            assertTrue("HTTP 400" in details && config.endpoint() in details && "unknown model" in details)
            assertFalse("private-key" in details || "无网络" in details)
            assertFalse("unknown model" in error.fallbackReason())
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun unrecognizedFormatIn422RetriesExactlyOnceWithoutChangingAuthMessagesOrModel() = runBlocking {
        MockWebServer().use { server ->
            val invalid = """{"detail":[{"loc":["body","response_format"],"type":"extra_forbidden","msg":"Extra inputs are not permitted"}]}"""
            repeat(2) { server.enqueue(MockResponse().setResponseCode(422).setBody(invalid)) }
            server.enqueue(MockResponse().setResponseCode(500))
            val config = ApiConfig(server.url("/").toString(), "synthetic-token", "slow-model")
            val error = runCatching { OpenAiCompatibleClient.completeJson(config, "JSON", "hello") }
                .exceptionOrNull() as ApiException
            assertTrue("HTTP 422" in error.displayMessage && "Extra inputs" in error.displayMessage)
            assertEquals(2, server.requestCount)
            val first = server.takeRequest()
            val retry = server.takeRequest()
            assertEquals(first.path, retry.path)
            assertEquals(first.getHeader("Authorization"), retry.getHeader("Authorization"))
            val body = Json.parseToJsonElement(first.body.readUtf8()).jsonObject
            assertTrue("response_format" in body)
            assertEquals(body - "response_format", Json.parseToJsonElement(retry.body.readUtf8()).jsonObject)
        }
    }

    @Test fun unrelated422WithEchoedPayloadDoesNotRetry() = runBlocking {
        MockWebServer().use { server ->
            val invalid = """{"detail":[{"loc":["body","model"],"type":"invalid_value","msg":"unknown model","input":{"response_format":{"type":"json_object"}}}]}"""
            server.enqueue(MockResponse().setResponseCode(422).setBody(invalid))
            server.enqueue(MockResponse().setResponseCode(500))
            val config = ApiConfig(server.url("/").toString(), "sample-token")
            val error = runCatching { OpenAiCompatibleClient.completeJson(config, "JSON", "hello") }
                .exceptionOrNull() as ApiException
            assertTrue("HTTP 422" in error.displayMessage && "unknown model" in error.displayMessage)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun successfulProbeThenBackgroundBatchRetriesRejectedFormatOnTheSameEndpoint() = runBlocking {
        MockWebServer().use { server ->
            val config = ApiConfig(server.url("/compatible-mode/v1").toString(), "mock-token", "mock-model")
            fun chat(text: String) = MockResponse().setBody(
                """{"choices":[{"message":{"content":${Json.encodeToString(text)}}}]}"""
            )
            val catalog = Seed.activities()
            val expected = Parser.local("午休20分钟", catalog, java.time.LocalDateTime.of(2026, 12, 22, 18, 0), 240)
            server.enqueue(chat("OK"))
            server.enqueue(MockResponse().setResponseCode(422)
                .setBody("""{"error":{"message":"response_format is not supported"}}"""))
            server.enqueue(chat("<think>ignored</think>\n```json\n${Json.encodeToString(expected)}\n```"))
            assertEquals("OK", OpenAiCompatibleClient.complete(config, "", "Reply OK").content)

            val app = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val job = ProcessTask<ParsedBatch>(app)
                val page = launch(start = CoroutineStart.UNDISPATCHED) { job.state.collect {} }
                val proceed = CompletableDeferred<Unit>()
                job.start("解析中") {
                    proceed.await()
                    Parser.parse("午休20分钟", catalog, 240, config)
                }
                page.cancelAndJoin()
                proceed.complete(Unit)
                val state = withTimeout(5000) { job.state.first { it !is TaskState.Running } }
                val batch = (state as TaskState.Success).value
                assertNull(batch.details)
                assertEquals(config.model, batch.batch.modelName)
                assertEquals(expected, batch.items)
                assertEquals(3, server.requestCount)
                val payloads = List(3) {
                    val request = server.takeRequest()
                    assertEquals("/compatible-mode/v1/chat/completions", request.path)
                    assertEquals("Bearer mock-token", request.getHeader("Authorization"))
                    Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                }
                assertEquals(listOf(false, true, false), payloads.map { "response_format" in it })
                assertEquals(payloads[1] - "response_format", payloads[2])
                assertTrue(payloads.all { it["model"].toString() == Json.encodeToString(config.model) })
            } finally { app.cancel() }
        }
    }

    @Test fun malformedSuccessEnvelopeReportsInvalidJsonInsteadOfNetworkFailure() = runBlocking {
        MockWebServer().use { server ->
            val config = ApiConfig(server.url("/").toString(), "sample-token")
            server.enqueue(MockResponse().setBody("<think>private</think>invalid response from relay"))
            val error = runCatching { OpenAiCompatibleClient.complete(config, "", "hello") }
                .exceptionOrNull() as ApiException
            assertTrue("HTTP 200" in error.displayMessage && "JSON 解析失败" in error.displayMessage)
            assertTrue("invalid response" in error.displayMessage)
            assertFalse("private" in error.displayMessage)
        }
    }
}
