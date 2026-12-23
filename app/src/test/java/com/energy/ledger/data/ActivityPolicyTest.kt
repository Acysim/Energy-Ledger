package com.energy.ledger.data

import org.junit.Assert.*
import org.junit.Test

class ActivityPolicyTest {
    private val all = Seed.activities(100L)
    private val custom = Activity(name = "练琴", createdAt = 100L)

    @Test fun onlyUnusedCustomActivitiesCanBeHardDeleted() {
        assertEquals(Removal.DELETE, ActivityPolicy.removal(custom, 0, 0))
        assertEquals(Removal.ARCHIVE, ActivityPolicy.removal(custom, 1, 0))
        assertEquals(Removal.ARCHIVE, ActivityPolicy.removal(all.first(), 0, 0))
        for (history in 0..1) {
            assertEquals(Removal.REBIND_AND_ARCHIVE, ActivityPolicy.removal(custom, history, 2))
        }
    }

    @Test fun editingPreservesIdentityCurveAndWeights() {
        val old = all.first()
        val edit = old.copy(name = "  深度学习 ", defaultDurationMin = 40, defaultPolarity = "restore",
            isDualAttribute = true, isPinnedQuick = false, durationCurveType = "linear")
        val row = ActivityPolicy.prepare(edit, all, 123L)
        assertEquals(old.copy(name = "深度学习", defaultDurationMin = 40, defaultPolarity = "restore",
            isDualAttribute = true, isPinnedQuick = false, updatedAt = 123L), row)
        assertThrows(IllegalArgumentException::class.java) {
            ActivityPolicy.prepare(edit.copy(code = "other"), all, 123L)
        }
    }

    @Test fun sleepIdentitySurvivesRenameAndCannotBeReconfigured() {
        for (a in all.filter { it.protectedSleep } + all.first().copy(code = "main_sleep")) {
            val renamed = ActivityPolicy.prepare(a.copy(name = "休整", isPinnedQuick = false), listOf(a), 101L)
            assertFalse(renamed.isPinnedQuick)
            assertEquals(a.code, renamed.code)
            assertThrows(IllegalArgumentException::class.java) { ActivityPolicy.removal(renamed, 0, 0) }
            listOf(renamed.copy(defaultDurationMin = 50), renamed.copy(isDualAttribute = !a.isDualAttribute),
                renamed.copy(defaultPolarity = if (a.defaultPolarity == "drain") "restore" else "drain"),
                renamed.copy(category = "自定义"), renamed.copy(isArchived = true)).forEach { invalid ->
                assertThrows(IllegalArgumentException::class.java) {
                    ActivityPolicy.prepare(invalid, listOf(renamed), 102L)
                }
            }
        }
    }

    @Test fun refusesDuplicatesStaleEditsAndSeventhPin() {
        listOf(custom.copy(isPinnedQuick = true), custom.copy(name = " 学习 "), custom.copy(defaultDurationMin = 1441),
            all.first().copy(updatedAt = 10L)).forEach { row ->
            assertThrows(IllegalArgumentException::class.java) { ActivityPolicy.prepare(row, all, 200L) }
        }
        val added = ActivityPolicy.prepare(custom, all, 201L)
        assertEquals(all.size, added.sortOrder)
        assertEquals(listOf("drain"), Seed.models(added).map { it.polarity })
    }

    @Test fun fallbackExcludesSelfArchivedAndSingleTrackActivities() {
        val game = all.first { it.code == "game" }
        assertEquals(game, ActivityPolicy.fallback(all, custom.id))
        val new = ActivityPolicy.fallback(all, game.id)
        assertTrue(new.isDualAttribute && !new.isArchived)
        assertEquals("其他手机使用", new.name)
        assertEquals(new, ActivityPolicy.fallback(listOf(game.copy(isArchived = true), new), custom.id))
        val next = ActivityPolicy.fallback(listOf(game.copy(isDualAttribute = false), new), new.id)
        assertNotEquals(new.id, next.id)
        assertNotEquals(new.name, next.name)
        assertNotEquals(new.code, next.code)
    }
}
