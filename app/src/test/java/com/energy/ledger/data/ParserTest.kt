package com.energy.ledger.data

import java.io.IOException
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ParserTest {
    @Test fun renamedSleepAndArchivedActivitiesUseTheActiveCatalog() {
        val rows = catalog.map { when(it.code) {
            "sleep" -> it.copy(code = "main_sleep", name = "夜间休整")
            "work" -> it.copy(isArchived = true, isPinnedQuick = false)
            else -> it
        } }
        val result = Parser.local("昨晚睡了七小时，工作两小时", rows, now, 240)
        assertEquals("main_sleep", result.first().code)
        assertEquals("", result.last().code)
    }
    private val catalog = Seed.activities()
    private val now = LocalDateTime.of(2026, 12, 22, 21, 0)
    private val sample = "上午学了两小时数学很累，午睡半小时回血一般，晚上跑步 40 分钟很爽"

    @Test fun specificationExampleStaysOfflineAndReturnsThreeDrafts() = runBlocking {
        val result = Parser.parse(sample, catalog, 240, ApiConfig(), now) { _, _, _ ->
            throw AssertionError("没有密钥时不应联网")
        }
        val rows = result.items
        assertEquals(listOf("math", "nap", "exercise"), rows.map { it.code })
        assertEquals(listOf(120, 30, 40), rows.map { it.minutes })
        assertEquals(listOf(3, 2, 3), rows.map { it.tier })
        assertEquals(listOf("drain", "restore", "restore"), rows.map { it.polarity })
        assertEquals("2026-12-22T09:00", rows.first().start)
        assertEquals("nl_parse_v2.0", result.batch.promptVersion)
        assertEquals("local_rule", result.batch.modelName)
        assertEquals("pending", result.batch.status)
        assertEquals(rows, Parser.decode(result.batch.parsedItemsJson, catalog, 240))
    }

    @Test fun localParsesNightSleepCompoundDurationsAndCustomActivity() {
        val text = "昨晚23:30睡了七个半小时满血，下午两点半工作1小时20分钟，练琴三十五分钟"
        val rows = Parser.local(text, catalog + Activity(name = "练琴", code = "piano"), now, 240)
        assertEquals(listOf("sleep", "work", "piano"), rows.map { it.code })
        assertEquals(listOf(450, 80, 35), rows.map { it.minutes })
        assertEquals("2026-12-21T23:30", rows[0].start)
        assertTrue(rows[0].crosses)
        assertEquals("2026-12-22T14:30", rows[1].start)
        assertFalse(rows[1].crosses)
    }

    @Test fun unknownPhrasesMustBeManuallyMatched() {
        val row = Parser.local("陶艺四十分钟", catalog, now, 240).single()
        assertEquals("", row.code)
        assertEquals(40, row.minutes)
        assertTrue(runCatching { row.toDraft(catalog.first()) }.isFailure)
    }

    @Test fun invalidResponseOrNetworkErrorFallsBackWithoutEnergyFields() = runBlocking {
        val row = Parser.local("学习一小时", catalog, now, 240).single()
        val json = Json.encodeToString(listOf(row))
        for (invalid in listOf("[]", "invalid", json.replace("study", "made_up"),
                json.replace("drain", "restore"), json.replace("\"duration_min\":60", "\"duration_min\":0"),
                json.replace("\"feedback_tier\":2", "\"feedback_tier\":7"),
                json.replace("{", "{\"delta_energy\":999,"))) {
            val result = Parser.parse("学习一小时", catalog, 240, ApiConfig(key = "test"), now) { _, _, _ ->
                ChatReply(invalid, "mock", null)
            }
            assertEquals("local_rule", result.batch.modelName)
            assertEquals(row, result.items.single())
        }
        val offline = Parser.parse("学习一小时", catalog, 240, ApiConfig(key = "test"), now) { _, _, _ ->
            throw IOException("offline")
        }
        assertEquals("local_rule", offline.batch.modelName)
    }

    @Test fun remoteMetadataIsRetainedAndCutoffIsRecalculatedLocally() = runBlocking {
        val row = Parser.local("昨晚23:00睡了七小时", catalog, now, 240).single().copy(crosses = false)
        val result = Parser.parse("昨晚睡觉", catalog, 240, ApiConfig(key = "test"), now) { _, system, raw ->
            assertTrue(system.contains("nl_parse_v2.0"))
            assertEquals("昨晚睡觉", raw)
            ChatReply(Json.encodeToString(listOf(row)), "mock", """{"total_tokens":30}""")
        }
        assertEquals("mock", result.batch.modelName)
        assertNotNull(result.batch.tokenUsageJson)
        assertTrue(result.items.single().crosses)
        assertEquals("nl_batch", result.items.single().toDraft(catalog.single { it.code == "sleep" }).source)
    }
}
