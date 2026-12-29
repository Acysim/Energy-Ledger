package com.energy.ledger.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HealthManagementTest {
    @Test fun sdkIsFirstAndVendorSettingsCanFallBack() {
        val actions = mutableListOf<String>()
        assertTrue(launchHealthManagement("sdk", 34) {
            actions += it
            if (it == "sdk") throw SecurityException()
        })
        assertEquals(listOf("sdk", "android.health.connect.action.HEALTH_HOME_SETTINGS"), actions)
        actions.clear()
        assertFalse(launchHealthManagement("androidx.health.ACTION_HEALTH_CONNECT_SETTINGS", 33) {
            actions += it
            throw IllegalStateException()
        })
        assertEquals(listOf("androidx.health.ACTION_HEALTH_CONNECT_SETTINGS"), actions)
        assertTrue(HEALTH_SETTINGS_HELP.contains("应用权限"))
    }

    @Test fun returningRechecksBeforeEnablingAndSyncsOnce() = runBlocking {
        val grants = HealthAccess(HealthService.AVAILABLE, setOf(Metric.STEPS))
        val calls = mutableListOf<String>()
        suspend fun resume(prefs: HealthPrefs, returning: Boolean) {
            calls.clear()
            resumeHealth(prefs, returning, { calls += "check"; grants }, { calls += "enable" },
                { a, hint -> assertEquals(grants, a); calls += if (hint == null) "display" else "guide" },
                { calls += "sync" })
        }
        resume(HealthPrefs(), true)
        assertEquals(listOf("check", "enable", "display", "sync"), calls)
        resume(HealthPrefs(), false)
        assertEquals(listOf("check", "display"), calls)
        resume(HealthPrefs(connect = true), true)
        assertEquals(listOf("check", "display", "sync"), calls)
        resume(HealthPrefs(connect = true, metrics = setOf(Metric.SLEEP)), true)
        assertEquals(listOf("check", "guide"), calls)
    }
}
