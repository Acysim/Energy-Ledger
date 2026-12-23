package com.energy.ledger.data

import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class CompanionTest {
    private val current = CompanionProfile(name = "小星", memory = "最近在练琴", userCallName = "阿月",
        customFallbackLines = listOf("慢慢来。", "喝口水吧。"))
    private val remote = ApiConfig(key = "fixture-secret", model = "test-model")
    private val key = WarmKey("2026-12-22", EnergyBand.LOW, current, 1L)

    @Test fun oneClickAcceptsFencedThinkingReplyAndReturnsAllEditableFields() = runBlocking {
        val raw = "你叫小雨，其他信息见角色卡"
        val result = PersonaParser.parse(raw, current, remote) { config, system, input ->
            assertSame(remote, config)
            assertEquals(raw, input)
            assertTrue(system.contains("custom_fallback_lines"))
            ChatReply("""
                <think>{"name":"忽略这个"}</think>
                角色卡如下
                ```json
                [{"profile":{"name":" 小雨 ","persona":"搭档","personality":"细心",
                  "speaking_style":"自然","user_call_name":"同学","memory":"喜欢{音乐}",
                  "warm_message_rules":"忙完时提醒放松","custom_fallback_lines":["坐一会儿。"," ","慢慢来。"]}}]
                ```
            """.trimIndent(), config.model, null)
        }
        assertNull(result.details)
        assertEquals(CompanionProfile(name = "小雨", persona = "搭档", personality = "细心",
            speakingStyle = "自然", userCallName = "同学", memory = "喜欢{音乐}",
            warmMessageRules = "忙完时提醒放松", customFallbackLines = listOf("坐一会儿。", "慢慢来。"),
            rawPromptBackup = raw), result.profile)
    }

    @Test fun partialJsonPreservesUnsavedEditsAndSkipsMissingOrEmptyValues() {
        val card = """{"name":" ", "memory":null, "custom_fallback_lines":[], "personality":"开朗", "extra":true}"""
        val expected = current.copy(personality = "开朗")
        assertEquals(expected, PersonaParser.decode(card, current))
        assertEquals(expected, PersonaParser.local(card, current))
    }

    @Test fun offlineDescriptionCombinesNaturalClausesAndLabeledSections() = runBlocking {
        val description = """
            你叫小雨，性格开朗。叫我小明，记得我最近在准备考试。
            核心身份：复习搭档
            不要说教；久坐时提醒我伸展。
        """.trimIndent()
        val result = PersonaParser.parse(description, current, ApiConfig()) { _, _, _ -> throw AssertionError("离线解析不应发起请求") }
        assertNull(result.details)
        assertEquals(current.copy(name = "小雨", personality = "开朗", userCallName = "小明",
            memory = "我最近在准备考试", persona = "复习搭档", speakingStyle = "不要说教",
            warmMessageRules = "久坐时提醒我伸展", rawPromptBackup = description), result.profile)
    }

    @Test fun offlinePersonalityLabelDoesNotMatchShorterPersonaPrefix() {
        assertEquals(current.copy(personality = "冷静"), PersonaParser.local("personality: 冷静", current))
    }

    @Test fun offlineMultilineMessagesKeepPunctuationAndDoNotTurnIntoMemories() {
        val profile = PersonaParser.local("""
            自定义暖心话：
            - 慢慢来，今天已经很努力了。
            - 记得休息。
        """.trimIndent(), current)
        assertEquals(current.copy(customFallbackLines = listOf("慢慢来，今天已经很努力了。", "记得休息。")), profile)
    }

    @Test fun malformedOrInvalidRemoteCardFallsBackWithSafeDiagnostic() = runBlocking {
        for (invalid in listOf("不是 JSON", """{"name":42}""", """{"name":""}""")) {
            val result = PersonaParser.parse("名字：小雨", current, remote) { _, _, _ ->
                ChatReply("<think>私密推理</think>$invalid ${remote.key}", "mock", null)
            }
            assertEquals(current.copy(name = "小雨", rawPromptBackup = "名字：小雨"), result.profile)
            val details = requireNotNull(result.details)
            assertTrue(details.contains("JSON") && details.contains(invalid))
            assertTrue(details.contains(remote.endpoint()))
            assertFalse(details.contains("私密推理") || details.contains(remote.key))
        }
    }

    @Test fun timeoutFallsBackButCancellationDoesNot() = runBlocking {
        val result = PersonaParser.parse("叫我小明", current, remote) { _, _, _ -> throw SocketTimeoutException() }
        assertEquals(current.copy(userCallName = "小明", rawPromptBackup = "叫我小明"), result.profile)
        assertTrue(requireNotNull(result.details).contains("读取超时"))
        val error = runCatching {
            PersonaParser.parse("叫我小明", current, remote) { _, _, _ -> throw CancellationException() }
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
    }

    @Test fun energyBandBoundariesMatchTheHomeCard() {
        assertEquals(EnergyBand.LOW, EnergyBand.fromRatio(.3499))
        assertEquals(EnergyBand.STEADY, EnergyBand.fromRatio(.35))
        assertEquals(EnergyBand.STEADY, EnergyBand.fromRatio(.7999))
        assertEquals(EnergyBand.HIGH, EnergyBand.fromRatio(.8))
    }

    @Test fun offlineUsesPersonalMessagesFirstThenCyclesWithoutNetwork() = runBlocking {
        val slot = WarmCache(this).slot(key)
        val lines = List(3) {
            slot.message(ApiConfig(), emptyList()) { _, _, _ -> throw AssertionError("离线暖心话不应发起请求") }.text
        }
        assertEquals(listOf("慢慢来。", "喝口水吧。", "慢慢来。"), lines)
        val single = WarmCache(this).slot(key.copy(character = current.copy(customFallbackLines = listOf("慢慢来。"))))
        assertEquals("慢慢来。", single.nextLocal())
        assertNotEquals("慢慢来。", single.nextLocal())
        val defaults = current.copy(customFallbackLines = listOf("  "))
        for (band in EnergyBand.entries) {
            val builtin = WarmCache(this).slot(key.copy(band = band, character = defaults))
            val first = builtin.nextLocal()
            val second = builtin.nextLocal()
            assertTrue(first.startsWith("阿月") && second.startsWith("阿月"))
            assertNotEquals(first, second)
            assertEquals(first, builtin.nextLocal())
        }
    }

    @Test fun cachedBandSharesRunningAndCompletedRequestUntilExplicitRefresh() = runBlocking {
        val cache = WarmCache(this)
        val slot = cache.slot(key)
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        suspend fun load(): WarmMessage {
            calls++
            gate.await()
            return WarmMessage("第 $calls 句")
        }
        suspend fun result() = withTimeout(3000) {
            val state = slot.state.first { it is TaskState.Success }
            (state as TaskState.Success).value.text
        }
        assertTrue(slot.generate(false, ::load))
        assertTrue(slot.state.value is TaskState.Running)
        assertFalse(cache.slot(key).generate(false, ::load))
        assertFalse(slot.generate(true, ::load))
        gate.complete(Unit)
        assertEquals("第 1 句", result())
        assertNotSame(slot, cache.slot(key.copy(band = EnergyBand.HIGH)))
        assertSame(slot, cache.slot(key))
        assertFalse(slot.generate(false, ::load))
        assertTrue(slot.generate(true, ::load))
        assertEquals("第 2 句", result())
        assertEquals(2, calls)
        for (changed in listOf(key.copy(day = "2026-12-23"), key.copy(revision = 2L),
            key.copy(character = current.copy(memory = "准备考试")))) {
            assertNotSame(cache.slot(key), cache.slot(changed))
        }
    }

    @Test fun warmRequestUsesAggregatesAndPersonaWithoutPrivateScreenDetails() = runBlocking {
        val base = EnergyLog(logicalDate = key.day, activityId = "work", activityNameSnapshot = "工作",
            polarity = "drain", feedbackTier = 2, startedAt = 1L, endedAt = 1200001L, durationMin = 20,
            note = "私人备注")
        val logs = listOf(base, base.copy(activityNameSnapshot = "应用名", packageName = "example.app"),
            base.copy(activityNameSnapshot = "已删除", isDeleted = true))
        val response = WarmCache(this).slot(key).message(remote, logs) { _, system, prompt ->
            for (field in listOf("精力值偏低", "工作", "屏幕使用")) {
                assertTrue(field, prompt.contains(field))
            }
            for (field in listOf("小星", "阿月", "最近在练琴")) assertTrue(field, field in system)
            for (hidden in listOf("应用名", "example.app", "已删除", "私人备注", remote.key, "电量", "充电", "满电")) {
                assertFalse(hidden, hidden in prompt || hidden in system)
            }
            ChatReply("<think>不显示</think>“电量偏低，先充电。”", "mock", null)
        }
        assertEquals(WarmMessage("精力值偏低，先恢复精力。"), response)
        assertEquals("精力充沛", energyLanguage("满电"))
    }

    @Test fun failedWarmRequestReturnsTheNextLocalMessageAndRealError() = runBlocking {
        val result = WarmCache(this).slot(key).message(remote, emptyList()) { _, _, _ ->
            throw ApiException("HTTP 429 · 限流")
        }
        assertEquals(WarmMessage("慢慢来。", "HTTP 429 · 限流"), result)
    }
}
