package com.energy.ledger.data

import org.junit.Assert.*
import org.junit.Test

class AppCatalogTest {
    private val self = "com.ledger.test"
    private val activities = Seed.activities(0)
    private val stored: AppEnergyRule = Seed.rules(activities).first().copy(
        appLabel = "旧名称", defaultRatePerHour = 29.0, isIgnored = true
    )
    private val installed = mapOf(
        self to AppInfo("账本", "work"),
        stored.packageName to AppInfo("新名称", "other"),
        "org.audio" to AppInfo("Music Box", "audio")
    )
    private val rules: List<AppEnergyRule> = listOf(stored, stored.copy(packageName = self),
        stored.copy(packageName = "removed", isIgnored = false),
        stored.copy(packageName = "disabled", isIgnored = false, autoImportEnabled = false))

    @Test fun mergesAllSourcesByPackageWithoutChangingRulesOrIncludingLedger() {
        val recent = mapOf(self to 5L, "usage.only" to 10L, stored.packageName to 20L)
        val rows = AppScan(installed, recent).merge(self, rules)
        assertEquals(5, rows.size)
        assertFalse(rows.any { it.pkg == self })
        fun matching(filter: AppFilter) = rows.filter { it.matches(filter, "") }.map { it.pkg }.toSet()
        assertEquals(setOf(stored.packageName, "org.audio"), matching(AppFilter.INSTALLED))
        assertEquals(setOf(stored.packageName, "usage.only"), matching(AppFilter.RECENT))
        assertEquals(setOf(stored.packageName, "removed", "disabled"), matching(AppFilter.CONFIGURED))
        assertEquals(setOf(stored.packageName, "disabled"), matching(AppFilter.IGNORED))
        val saved = rows.single { it.pkg == stored.packageName }
        assertEquals(stored.copy(appLabel = "新名称"), saved.editable(AppRuleDefaults(activities)))
        assertEquals("usage.only", rows.single { it.pkg == "usage.only" }.label)
    }

    @Test fun launcherAndSavedRulesStaySearchableWithoutUsageAccess() {
        val rows = AppScan(installed, recent = null).merge(self, rules)
        assertTrue(rows.none { it.matches(AppFilter.RECENT, "") })
        assertEquals("org.audio", rows.single { it.matches(AppFilter.INSTALLED, "SIC bO") }.pkg)
        assertEquals("org.audio", rows.single { it.matches(AppFilter.INSTALLED, "G.AUD") }.pkg)
        assertEquals(stored.packageName, rows.single { it.matches(AppFilter.CONFIGURED, "新名") }.pkg)
        assertEquals("removed", rows.single { it.matches(AppFilter.CONFIGURED, "MOV") }.pkg)
    }

    @Test fun browsingDoesNotTurnSuggestionsIntoConfiguredRules() {
        val defaults = AppRuleDefaults(activities)
        val audio = AppScan(installed, null).merge(self, rules).single { it.pkg == "org.audio" }
        val draft = audio.editable(defaults)
        assertEquals("restore", draft.defaultPolarity)
        assertEquals(activities.single { it.code == "game" }.id, draft.mappedActivityId)
        assertFalse(audio.matches(AppFilter.CONFIGURED, ""))
        assertNull(audio.rule)
    }

    @Test fun missingOrArchivedMappingUsesOneReusableNonSleepFallback() {
        val defaults = AppRuleDefaults(activities.map { it.copy(isArchived = it.code == "game") })
        val game = defaults.suggest("game.a", AppInfo("A", "game"))
        val unknown = defaults.suggest("other.b", null)
        assertEquals(defaults.other.id, game.mappedActivityId)
        assertEquals(defaults.other.id, unknown.mappedActivityId)
        assertFalse(defaults.other.protectedSleep || defaults.other.isArchived)
        assertTrue(defaults.other.isDualAttribute)
        assertEquals(defaults.other.id, AppRuleDefaults(activities + defaults.other).other.id)
    }
}
