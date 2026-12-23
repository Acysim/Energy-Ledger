package com.energy.ledger.data

import java.util.UUID
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeedTest {
    private val rows = Seed.activities(now = 1234L)

    @Test fun defaultMappingsUseRealIdsAndExcludeArchivedActivities() {
        val rules = Seed.rules(rows)
        assertEquals(rules.size, rules.distinctBy { it.packageName }.size)
        assertTrue(rules.all { rule -> rows.any { it.id == rule.mappedActivityId } })
        val bili = rules.single { it.packageName == "tv.danmaku.bili" }
        assertEquals("restore", bili.defaultPolarity)
        assertEquals(12.0, bili.defaultRatePerHour, 0.0)
        assertTrue(Seed.rules(rows.map { it.copy(isArchived = true) }).isEmpty())
    }

    @Test fun builtInsHaveStableKeysAndNormalizedChannels() {
        assertEquals(12, rows.size)
        assertEquals(12, rows.map { UUID.fromString(it.id) }.distinct().size)
        assertEquals(12, rows.map { it.code }.distinct().size)
        assertEquals(6, rows.count { it.isPinnedQuick })
        assertEquals(rows.map { it.id }, Seed.activities(now = 5678L).map { it.id })
        rows.forEach {
            assertTrue(it.isBuiltin && !it.isArchived)
            assertEquals(1.0, it.mentalWeight + it.physicalWeight + it.emotionalWeight, 1e-8)
        }
        val byCode = rows.associateBy { it.code }
        assertEquals("sleep_cap", byCode.getValue("sleep").durationCurveType)
        assertEquals(420, byCode.getValue("sleep").defaultDurationMin)
        assertEquals("inverted_u_recovery", byCode.getValue("nap").durationCurveType)
        assertEquals("restore", byCode.getValue("walk").defaultPolarity)
    }

    @Test fun eachPermittedPolarityHasItsOwnBoundedModel() {
        val models = rows.flatMap { Seed.models(it) }
        assertEquals(16, models.size)
        assertEquals(16, models.map { it.activityId to it.polarity }.distinct().size)
        rows.forEach { row ->
            val tracks = models.filter { it.activityId == row.id }.map { it.polarity }.toSet()
            val expected = when (row.code) {
                "game", "walk", "exercise", "social" -> setOf("drain", "restore")
                "nap", "meal", "sleep" -> setOf("restore")
                else -> setOf("drain")
            }
            assertEquals(expected, tracks)
        }
        models.forEach {
            assertEquals(if (it.polarity == "drain") 18.0 else 17.0, it.priorRatePerHour, 0.0)
            assertEquals(it.priorRatePerHour, it.learnedRatePerHour, 0.0)
            assertTrue(it.learnedRatePerHour in it.rateMin..it.rateMax)
            assertEquals("low", it.confidenceLevel)
            assertEquals(0, it.sampleCount)
        }
    }

    @Test fun serialNamesMatchStorageColumnNames() {
        val json = Json { encodeDefaults = true }
        val serialized = json.encodeToString(rows)
        assertTrue(serialized.contains("\"is_pinned_quick\""))
        assertEquals(rows, json.decodeFromString<List<Activity>>(serialized))
        val profile = Profile(onboardingStartDate = "2026-12-22")
        assertEquals(240, profile.dayCutoffMinutes)
        assertEquals(5, profile.schemaVersion)
        assertEquals(profile, json.decodeFromString<Profile>(json.encodeToString(profile)))
    }
}
