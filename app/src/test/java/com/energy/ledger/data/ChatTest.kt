package com.energy.ledger.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class ChatTest {
    @Test fun pingIsMinimalAndIgnoresReasoningBlocks() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"reasoning_content":"hidden","content":[
                {"type":"reasoning","text":"hidden"},{"type":"text","text":"O"},{"type":"output_text","text":"K"}
            ]}}]}"""))
            val api = ApiConfig(server.url("/api/paas/v4/chat/completions/").toString(), "test-token", " glm-5 ")
            val reply = Chat.complete(api, "", "Ping")
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/paas/v4/chat/completions", request.path)
            val body = Json.parseToJsonElement(request.body.readUtf8())
            assertEquals(Json.parseToJsonElement("""{"model":"glm-5","enable_thinking":false,"messages":[{"role":"user","content":"Ping"}]}"""), body)
            assertEquals("OK", reply.content)
            assertEquals("glm-5", reply.model)
        }
    }

    @Test fun personaRetriesUnsupportedOptionsIndependentlyAndKeepsTokenBudget() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(400)
                .setBody("""{"error":{"message":"Unknown parameter: enable_thinking"}}"""))
            server.enqueue(MockResponse().setResponseCode(422)
                .setBody("""{"error":{"message":"response_format not supported"}}"""))
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"{\"name\":\"鲸鱼\"}"}}]}"""))
            val api = ApiConfig(server.url("/").toString(), "test-token")
            val result = PersonaParser.parse("你叫鲸鱼", CompanionProfile(), api)
            assertNull(result.details)
            assertEquals("鲸鱼", result.profile.name)
            assertEquals(3, server.requestCount)
            val attempts = List(3) { Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject }
            val initial = attempts[0]
            assertEquals(JsonPrimitive(false), initial["enable_thinking"])
            assertEquals(JsonPrimitive(3072), initial["max_tokens"])
            assertEquals(initial - "enable_thinking", attempts[1])
            assertEquals(attempts[1] - "response_format", attempts[2])
        }
    }

    @Test fun rejectedThinkingPreferenceIsRemovedAtMostOnceAndOptOutSendsNothing() = runBlocking {
        MockWebServer().use { server ->
            repeat(3) { server.enqueue(MockResponse().setResponseCode(400)
                .setBody("""{"message":"不识别参数 enable_thinking"}""")) }
            server.enqueue(MockResponse().setResponseCode(500))
            for (enabled in listOf(true, false)) {
                val api = ApiConfig(server.url("/").toString(), "test-token", preferNoThinking = enabled)
                assertTrue(runCatching { Chat.complete(api, "", "ping") }.exceptionOrNull() is ApiException)
            }
            assertEquals(3, server.requestCount)
            assertEquals(listOf(true, false, false),
                List(3) { "enable_thinking" in Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject })
        }
    }

    @Test fun fetchModelsUsesSiblingEndpointWithoutRequiringModel() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"data":[{"id":"A/B"},{"id":" A/B "},{"id":""},
                {},null,{"id":123},{"id":"C"}]}"""))
            val api = ApiConfig(server.url("/compatible-mode/v1/chat/completions").toString(), " test-token ", "")
            assertEquals(listOf("A/B", "C"), Chat.models(api))
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/compatible-mode/v1/models", request.path)
            assertEquals("Bearer test-token", request.getHeader("Authorization"))
            assertEquals(0L, request.bodySize)
            server.enqueue(MockResponse().setBody("""{"models":["model-a",{"name":"model-b"}]}"""))
            assertEquals(listOf("model-a", "model-b"), Chat.models(api))
        }
    }

    @Test fun unsupportedJsonFormatRetriesOnceWithoutChangingModelOrMessages() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(400)
                .setBody("""{"error":{"param":"response_format","message":"This option is not supported"}}"""))
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"{}"}}]}"""))
            val api = ApiConfig(server.url("/v1").toString(), "test-token", "Qwen/Qwen3-32B")
            assertEquals("{}", Chat.completeJson(api, "return JSON", "example").content)
            assertEquals(2, server.requestCount)
            val a = server.takeRequest()
            val b = server.takeRequest()
            assertEquals(a.path, b.path)
            assertEquals(a.getHeader("Authorization"), b.getHeader("Authorization"))
            val first = Json.parseToJsonElement(a.body.readUtf8()).jsonObject
            val second = Json.parseToJsonElement(b.body.readUtf8()).jsonObject
            assertEquals("""{"type":"json_object"}""", first["response_format"].toString())
            assertEquals(first - "response_format", second)
        }
    }

    @Test fun retryStopsAfterSecondErrorAndKeepsTheFinalStatus() = runBlocking {
        MockWebServer().use { server ->
            repeat(2) {
                server.enqueue(MockResponse().setResponseCode(400).setBody("""{"detail":"该模型不支持 JSON 模式 $it"}"""))
            }
            server.enqueue(MockResponse().setResponseCode(500))
            val api = ApiConfig(server.url("/").toString(), "test-token", "model")
            val error = runCatching { Chat.completeJson(api, "JSON", "user") }.exceptionOrNull() as ApiException
            assertEquals(2, server.requestCount)
            assertTrue(error.displayMessage.contains("不支持 JSON 模式 1"))
        }
    }

    @Test fun neverRetriesOtherErrorsOrPlainConnectionTests() = runBlocking {
        MockWebServer().use { server ->
            val api = ApiConfig(server.url("/v1").toString(), "test-token")
            val unsupported = """{"error":{"message":"Unsupported parameter response_format"}}"""
            val unrelated = """{"error":{"message":"Unknown model"},"request":{"response_format":{"type":"json_object"}}}"""
            val cases = listOf(400 to unrelated, 401 to unsupported, 403 to unsupported, 404 to unsupported,
                429 to unsupported, 500 to unsupported, 503 to unsupported, 400 to unsupported)
            cases.forEach { (code, body) ->
                server.enqueue(MockResponse().setResponseCode(code).setHeader("Retry-After", "0").setBody(body))
            }
            server.enqueue(MockResponse().setResponseCode(500))
            cases.forEachIndexed { index, (code, _) ->
                val error = runCatching {
                    if (index == cases.lastIndex) Chat.complete(api, "", "Ping")
                    else Chat.completeJson(api, "JSON", "test")
                }.exceptionOrNull() as ApiException
                assertTrue(error.displayMessage.contains("HTTP $code"))
                assertTrue(error.displayMessage.contains(api.endpoint()))
                assertEquals(index + 1, server.requestCount)
            }
        }
    }

    @Test fun noSilentSuccessOnEmptyModelsOrReasoningOnlyMessages() = runBlocking {
        MockWebServer().use { server ->
            val api = ApiConfig(server.url("/v2").toString(), "test-token")
            server.enqueue(MockResponse().setBody("""{"data":[]}"""))
            val models = runCatching { Chat.models(api) }.exceptionOrNull() as ApiException
            assertTrue(models.displayMessage.contains("手动填写"))
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"reasoning_content":"hidden"}}]}"""))
            val reply = runCatching { Chat.complete(api, "", "Ping") }.exceptionOrNull() as ApiException
            assertTrue(reply.displayMessage.contains("HTTP 200"))
            assertFalse(reply.displayMessage.contains("hidden"))
        }
    }

    @Test fun errorsIncludeOnlyBoundedRedactedSummaryAndFinalEndpoint() = runBlocking {
        MockWebServer().use { server ->
            val api = ApiConfig(server.url("/v4").toString(), "top.secret-token")
            val message = "Invalid top.secret-token, Bearer other-token, sk-another-token, api_key=extra-token\n" +
                "x".repeat(250) + "invisible"
            val payload = buildJsonObject { putJsonObject("error") { put("message", message) } }
            server.enqueue(MockResponse().setResponseCode(401).setBody(payload.toString()))
            val error = runCatching { Chat.complete(api, "", "Ping") }.exceptionOrNull() as ApiException
            assertTrue(error.displayMessage.contains("HTTP 401"))
            assertTrue(error.displayMessage.contains("认证失败"))
            assertTrue(error.displayMessage.contains(api.endpoint()))
            assertTrue(error.displayMessage.contains("Invalid"))
            assertFalse(error.displayMessage.contains("token"))
            assertFalse(error.displayMessage.contains("invisible"))
            assertTrue(error.displayMessage.lines().last().length <= 160)
            assertNull(error.cause)
        }
    }

    @Test fun redirectsAndHtmlNeverExposeCredentialsOrTriggerFollowUp() = runBlocking {
        MockWebServer().use { server ->
            val api = ApiConfig(server.url("/").toString(), "test-token", "")
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/other"))
                .setBody("<html>confidential</html>"))
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"missing route"}"""))
            val error = runCatching { Chat.models(api) }.exceptionOrNull() as ApiException
            assertEquals(1, server.requestCount)
            assertTrue(error.displayMessage.contains("HTTP 302"))
            assertFalse(error.displayMessage.contains("confidential"))
            val missing = runCatching { Chat.models(api) }.exceptionOrNull() as ApiException
            assertTrue(missing.displayMessage.contains("HTTP 404"))
            assertTrue(missing.displayMessage.contains(server.url("/v1/models").toString()))
            assertTrue(missing.displayMessage.contains("missing route"))
            assertTrue(missing.displayMessage.contains("手动填写"))
        }
    }

    @Test fun invalidCredentialsAndBlankModelAreRejectedBeforeNetwork() = runBlocking {
        MockWebServer().use { server ->
            val url = server.url("/").toString()
            for (key in listOf("", "   ", "a\nb", "a b")) {
                val failure = runCatching { Chat.models(ApiConfig(url, key)) }.exceptionOrNull()
                assertTrue(failure is IllegalArgumentException)
            }
            assertTrue(runCatching { Chat.complete(ApiConfig(url, "token", ""), "", "Ping") }.isFailure)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun validatesAndSendsChatEnvelope() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"OK"}}],"model":"unit","usage":{"total_tokens":3}}"""))
            val config = ApiConfig(server.url("/").toString(), "test-token", "unit")
            val reply = Chat.complete(config, "system text", "user text")
            val request = server.takeRequest()
            assertEquals("/v1/chat/completions", request.path)
            assertEquals("Bearer test-token", request.getHeader("Authorization"))
            val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals("unit", body.getValue("model").jsonPrimitive.content)
            assertEquals(2, body.getValue("messages").jsonArray.size)
            assertEquals("OK", reply.content)
            assertEquals("""{"total_tokens":3}""", reply.usage)
        }
    }

    @Test fun errorResponseFallsBackToLocalWithoutRetry() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(401))
            val config = ApiConfig(server.url("/v1").toString(), "invalid", "unit")
            val parsed = Parser.parse("阅读一小时", Seed.activities(), 240, config)
            assertEquals(1, server.requestCount)
            assertEquals("local_rule", parsed.batch.modelName)
            assertEquals(60, parsed.items.single().minutes)
        }
    }

    @Test fun remoteEndpointRequiresTls() {
        assertTrue(runCatching { ApiConfig("http://example.com/v1").endpoint() }.isFailure)
        assertEquals("https://example.com/v1/chat/completions", ApiConfig("https://example.com/v1/").endpoint())
    }
}
