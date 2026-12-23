package com.energy.ledger.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class LongPersonaTest {
    private val whale = requireNotNull(javaClass.getResourceAsStream("/whale-nine-scenes.txt"))
        .bufferedReader().use { it.readText() }
    private val api = ApiConfig(key = "test-token")

    @Test fun nineScenesAndPrioritiesSurviveAReplyWithArraysObjectsAndMissingMemory() = runBlocking {
        val card = """
            {
              "name":"DeepSeek的暴躁小鲸鱼",
              "persona":["寄生在《精力账本》App中的状态提醒员","蓝白配色"],
              "personality":["永远高高在上","毒舌喷子",null],
              "speaking_style":{"语气":"短促","禁区":["客服腔","小作文"]},
              "user_call_name":"",
              "warm_message_rules":{"精力充沛":"去干活","明显难受":"停止攻击"},
              "custom_fallback_lines":"典\n差不多得了"
            }
        """.trimIndent()
        val result = PersonaParser.parse(whale, CompanionProfile(), api) { _, _, input ->
            assertEquals(whale, input)
            ChatReply(card, "test-model", null)
        }
        assertNull(result.details)
        val p = result.profile
        p.validate()
        assertEquals("DeepSeek的暴躁小鲸鱼", p.name)
        assertEquals("寄生在《精力账本》App中的状态提醒员\n蓝白配色", p.persona)
        assertEquals("永远高高在上\n毒舌喷子", p.personality)
        assertEquals("语气：短促\n禁区：客服腔\n小作文", p.speakingStyle)
        assertEquals("", p.memory)
        assertEquals("", p.userCallName)
        assertEquals(listOf("典", "差不多得了"), p.customFallbackLines)
        assertEquals(whale, p.rawPromptBackup)
        val serialized = Json.encodeToString(p)
        assertTrue("raw_prompt_backup" in serialized)
        assertEquals(p, Json.decodeFromString<CompanionProfile>(serialized))
        val slot = WarmCache(this).slot(WarmKey("2026-12-23", EnergyBand.LOW, p, 1L))
        val message = slot.message(api, emptyList()) { _, system, _ ->
            assertTrue(Json.encodeToString(whale) in system)
            assertTrue("明显难受：停止攻击" in system)
            assertTrue("多场景处理优先级" in system)
            ChatReply("去睡", api.model, null)
        }
        assertEquals(WarmMessage("去睡"), message)
    }

    @Test fun truncatedReplyFallsBackToTheNineLocalScenariosWithoutPollutingMemory() = runBlocking {
        val result = PersonaParser.parse(whale, CompanionProfile(), api) { _, _, _ ->
            ChatReply("""{"name":"小鲸鱼","warm_message_rules":["熬夜",""", api.model, null)
        }
        assertNotNull(result.details)
        val p = result.profile
        p.validate()
        assertEquals("暴躁小鲸鱼", p.name)
        assertEquals("", p.memory)
        assertEquals("", p.userCallName)
        assertTrue("1至25字" in p.speakingStyle)
        for (heading in "一二三四五六七八九") assertTrue("$heading、" in p.warmMessageRules)
        assertTrue("优先停止攻击" in p.warmMessageRules)
        assertEquals(whale, p.rawPromptBackup)
    }

    @Test fun numericHeadingsSplitPlainTextIntoFields() {
        val card = PersonaParser.local("1. 名字：小星\n2. 性格\n沉稳\n3. 熬夜\n轻声提醒\n4. 记忆：备考中", CompanionProfile())
        assertEquals("小星", card.name)
        assertEquals("沉稳", card.personality)
        assertEquals("备考中", card.memory)
        assertTrue("熬夜" in card.warmMessageRules && "轻声提醒" in card.warmMessageRules)
    }

    @Test fun editableFieldsAreBoundedIndividuallyAndLongOriginalIsPreserved() = runBlocking {
        val long = "文".repeat(16000)
        val card = buildJsonObject {
            for (field in listOf("persona", "personality", "speaking_style", "memory", "warm_message_rules"))
                put(field, long)
            putJsonArray("custom_fallback_lines") { repeat(60) { add("提醒 $it") } }
        }
        val result = PersonaParser.parse(long, CompanionProfile(), api) { _, _, _ ->
            ChatReply(card.toString(), api.model, null)
        }
        assertNull(result.details)
        val p = result.profile
        p.validate()
        assertEquals(long, p.rawPromptBackup)
        for (value in listOf(p.persona, p.personality, p.speakingStyle, p.memory))
            assertEquals(1500, value.length)
        assertEquals(4000, p.warmMessageRules.length)
        assertEquals(40, p.customFallbackLines.size)
    }
}
