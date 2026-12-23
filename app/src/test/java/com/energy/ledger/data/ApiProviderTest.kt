package com.energy.ledger.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class ApiProviderTest {
    @Test fun presetsMatchBothRoutesAndRecommendedModels() {
        val catalog = mapOf(
            ApiProvider.DEEPSEEK to ("https://api.deepseek.com/v1" to listOf("deepseek-flash", "deepseek-v4-pro")),
            ApiProvider.SILICONFLOW to ("https://api.siliconflow.cn/v1" to
                listOf("deepseek-ai/DeepSeek-V3", "Pro/deepseek-ai/DeepSeek-V3", "Qwen/Qwen3-32B", "deepseek-ai/DeepSeek-R1")),
            ApiProvider.QWEN to ("https://dashscope.aliyuncs.com/compatible-mode/v1" to listOf("qwen3.7-plus")),
            ApiProvider.ZHIPU to ("https://open.bigmodel.cn/api/paas/v4" to listOf("glm-5")),
            ApiProvider.KIMI to ("https://api.moonshot.cn/v1" to listOf("kimi-k3.1-pro")),
            ApiProvider.CUSTOM to ("https://api.openai.com/v1" to listOf("gpt-4o-mini"))
        )
        assertEquals(catalog.size, ApiProvider.entries.distinctBy { it.id }.size)
        for ((provider, spec) in catalog) {
            val (root, models) = spec
            val profile = Settings().profiles.getValue(provider)
            assertEquals("$root/chat/completions", resolveChatCompletionsUrl(profile.baseUrl))
            assertEquals("$root/models", resolveModelsUrl(profile.baseUrl))
            assertEquals(models, provider.models)
            assertEquals(models.first(), profile.model)
            assertFalse(profile.hasKey)
        }
    }

    @Test fun reusableKeysRequireTheSameNormalizedEndpoint() {
        val saved = ApiProfile(ApiProvider.DEEPSEEK, hasKey = true)
        assertTrue(saved.canReuseKey("  https://api.deepseek.com/v1/chat/completions/ "))
        assertFalse(saved.canReuseKey("https://api.deepseek.com.proxy.example"))
        assertFalse(saved.canReuseKey("https://api.deepseek.com:444/"))
        assertFalse(saved.canReuseKey("https://api.deepseek.com/v2/"))
        assertFalse(saved.canReuseKey(""))
    }

    @Test fun relayCanRejectJsonModeThenReturnFencedItems() = runBlocking {
        MockWebServer().use { server ->
            val config = ApiConfig(server.url("/compatible-mode/v1").toString(), "sample-key", "qwen3.7-plus")
            val now = LocalDateTime.of(2026, 12, 23, 12, 0)
            val catalog = Seed.activities()
            val rows = Json.encodeToString(Parser.local("阅读四十分钟", catalog, now, 240))
            val content = "<think>ignore []</think>\n```json\n{\"items\":$rows}\n```"
            val reply = buildJsonObject {
                putJsonArray("choices") { addJsonObject { putJsonObject("message") { put("content", content) } } }
            }
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"response_format unsupported"}}"""))
            server.enqueue(MockResponse().setBody(reply.toString()))
            val result = Parser.parse("看书", catalog, 240, config, now)
            assertNull(result.fallbackReason)
            assertEquals("qwen3.7-plus", result.batch.modelName)
            assertEquals(40, result.items.single().minutes)
            assertEquals(2, server.requestCount)
            val initial = server.takeRequest()
            assertEquals("/compatible-mode/v1/chat/completions", initial.path)
            assertTrue(initial.body.readUtf8().contains("response_format"))
            assertFalse(server.takeRequest().body.readUtf8().contains("response_format"))
        }
    }

    @Test fun invalidContentAndHttpErrorsHaveSafeDistinctReasons() = runBlocking {
        val cfg = ApiConfig(key = "sample-key")
        val result = Parser.parse("学习", Seed.activities(), 240, cfg) { _, _, _ ->
            ChatReply("<think>private content</think>非 JSON", "mock", null)
        }
        assertEquals("local_rule", result.batch.modelName)
        assertTrue(result.fallbackReason!!.contains("JSON"))
        assertFalse(result.fallbackReason.contains("private"))
        val bad = Parser.parse("学习", Seed.activities(), 240, cfg) { _, _, _ ->
            throw ApiException("HTTP 401 · 认证失败\nhttps://relay.example.com\nprivate")
        }
        assertEquals("HTTP 401 · 认证失败", bad.fallbackReason)
    }
}
