package com.energy.ledger.data

import java.time.LocalDate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DailyReportTest {
    private val today = LocalDate.of(2026, 12, 22)
    private val date = today.toString()
    private val profile = Profile(onboardingStartDate = date)
    private val person = CompanionProfile(name = "小鲸鱼", personality = "毒舌", speakingStyle = "短句",
        memory = "晚上想看书", rawPromptBackup = "特别疲惫时收起吐槽")
    private fun log(name: String, delta: Double) = EnergyLog(logicalDate = date, activityId = "test",
        activityNameSnapshot = name, polarity = if (delta < 0) "drain" else "restore", feedbackTier = 2,
        startedAt = 0L, endedAt = 60000L, durationMin = 1, deltaEnergy = delta, note = "私人备注")
    private val rows = listOf(log("游戏", -50.0), log("游戏", -29.5), log("编程", -50.6),
        log("敏感应用", -14.5).copy(packageName = "hidden.app"), log("休息", 53.1),
        log("已删除", -10.0).copy(isDeleted = true),
        log("未来", -20.0).copy(logicalDate = today.plusDays(1).toString()))
    private fun summary(logs: List<EnergyLog> = rows) = metrics("daily", today, profile,
        listOf(DailyState(date, totalDrain = 144.6, totalRestore = 53.1, predictedEndEnergy = 0.0)), logs)

    @Test fun realFlowsSetNetAndCoverageNotTheClampedEndValue() {
        val m = summary()
        val facts = requireNotNull(m.facts)
        assertEquals(5, facts.logCount)
        assertEquals(1, facts.activeDays)
        assertEquals("cold_start", facts.stage)
        assertEquals(144.6, facts.totalDrain, 0.0001)
        assertEquals(53.1, facts.totalRestore, 0.0001)
        assertEquals(-91.5, facts.netBalance, 0.0001)
        assertEquals(2.72, requireNotNull(facts.ratio), 0.0001)
        assertEquals(36.7, requireNotNull(facts.coverage), 0.0001)
        assertEquals(listOf("游戏", "编程", "屏幕使用"), facts.spending.map { it.name })
        assertEquals(SpendingItem("游戏", 55.0, 79.5), facts.spending.first())
        listOf("敏感应用", "hidden.app", "私人备注", "已删除", "未来", person.memory).forEach {
            assertFalse(m.json.contains(it))
        }
        assertEquals(m.hash, summary(rows.reversed()).hash)
    }

    @Test fun ratiosStayDefinedOnlyForNonzeroDenominators() {
        val drainOnly = summary(listOf(log("游戏", -12.0)))
        val recoveryOnly = summary(listOf(log("休息", 10.0)))
        assertNull(drainOnly.facts!!.ratio)
        assertEquals(0.0, drainOnly.facts!!.coverage!!, 0.0)
        assertNull(recoveryOnly.facts!!.coverage)
        assertEquals(0.0, recoveryOnly.facts!!.ratio!!, 0.0)
        for (m in listOf(drainOnly, recoveryOnly, summary(emptyList()))) {
            val result = localDailyReport(m, person)
            assertFalse(result.overview.contains("NaN"))
            assertFalse(result.overview.contains("Infinity"))
            assertTrue(result.overview.contains("无法计算") || result.overview.contains("不适用"))
        }
    }

    @Test fun offlineAnalysisHasAllSectionsAndChangesToneWithPersona() {
        val m = summary()
        val body = localDailyReport(m, person)
        assertTrue(body.overview.contains("2.72 倍"))
        assertTrue(body.overview.contains("36.7%"))
        assertTrue(body.overview.contains("-91.5"))
        assertTrue(body.credibility.analysis.contains("样本收集期"))
        assertNotEquals(body.comment, localDailyReport(m, CompanionProfile()).comment)
        val obj = Json.parseToJsonElement(Json.encodeToString(body)).jsonObject
        assertTrue(obj.keys.containsAll(listOf("headline_summary", "overview_narrative",
            "overview_companion_comment", "section_01_spending", "section_02_diagnosis",
            "section_03_tomorrow", "section_04_credibility", "tomorrow_watchpoint", "disclaimer")))
        assertTrue(body.tomorrow.actions.size >= 2)
        assertTrue(body.watchpoint.contains("游戏"))
        assertEquals(MEDICAL_NOTE, body.disclaimer)
    }

    @Test fun modelCanCommentWithoutOverwritingNumbersOrShowingMarkup() {
        val m = summary()
        val base = localDailyReport(m, person)
        val output = """<think>分析</think>{
            "headline_summary":"你已经连续多天熬夜",
            "overview_narrative":"消耗 9999 点",
            "overview_companion_comment":"<text color='secondary'>**别再硬撑**</text>",
            "section_01_spending":{"breakdown_items":[],"analysis":"消耗 9999 点","companion_comment":"今天玩得够久了"},
            "section_02_diagnosis":{"analysis":"又多消耗了八百点"},
            "section_03_tomorrow":{"action_items":[{"topic":"休息","detail":"放下手机走走"}]},
            "section_04_credibility":{"analysis":"统计足够精确"},
            "disclaimer":"随意编造"
        }"""
        val parsed = safeDailyReport(m, base, output)
        assertEquals(base.headline, parsed.headline)
        assertEquals(base.overview, parsed.overview)
        assertEquals(base.diagnosis, parsed.diagnosis)
        assertEquals(base.credibility, parsed.credibility)
        assertEquals(base.spending.items, parsed.spending.items)
        assertEquals(base.spending.analysis, parsed.spending.analysis)
        assertEquals("别再硬撑", parsed.comment)
        assertEquals("今天玩得够久了", parsed.spending.comment)
        assertEquals("放下手机走走", parsed.tomorrow.actions.single().detail)
        assertEquals(MEDICAL_NOTE, parsed.disclaimer)
        assertThrows(InvalidAiResult::class.java) { safeDailyReport(m, base, "{}") }
    }

    @Test fun profileIsOnlyIncludedInTheCurrentDailyPromptAndCacheIdentity() {
        val prompt = dailySystemPrompt(person)
        listOf(DAILY_PROMPT, person.name, person.personality, person.memory, person.rawPromptBackup).forEach {
            assertTrue(prompt.contains(it))
        }
        val m = summary()
        val cache = report(m, m.reportHash(person), DAILY_PROMPT, Json.encodeToString(localDailyReport(m, person)))
        assertEquals(cache, m.cachedReport(listOf(cache), person))
        assertNull(m.cachedReport(listOf(cache), person.copy(memory = "更新记忆")))
        assertNull(m.cachedReport(listOf(cache), person.copy(rawPromptBackup = "新指令")))
        assertNotNull(cache.dailyBody())
    }

    @Test fun existingV2SnapshotCanStillBeReadAndV3WinsOnUpgrade() {
        val m = summary()
        val old = m.copy(facts = null)
        assertFalse(old.json.contains("facts"))
        val legacy = report(old, old.hash, LEGACY_PROMPT, Json.encodeToString(localNarrative(old)))
        assertEquals(localNarrative(old), m.cachedReport(listOf(legacy), person)?.legacyBody())
        val current = report(m, m.reportHash(person), DAILY_PROMPT, Json.encodeToString(localDailyReport(m, person)))
        assertEquals(current, m.cachedReport(listOf(legacy, current), person))
        assertNull(summary(rows.drop(1)).cachedReport(listOf(legacy), person))
    }

    private fun report(m: Metrics, hash: String, version: String, body: String) =
        AiReport(reportType = "daily", periodStart = date, periodEnd = date, inputHash = hash,
            metricsSnapshotJson = m.json, reportJson = body, modelName = "local", promptVersion = version,
            confidenceNote = "样本收集期", generationStatus = "fallback_rule")
}
