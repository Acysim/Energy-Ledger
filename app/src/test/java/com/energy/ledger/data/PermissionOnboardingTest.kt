package com.energy.ledger.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences as Stored
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PermissionOnboardingTest {
    private class Memory : DataStore<Stored> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (Stored) -> Stored): Stored =
            transform(data.value).also { data.value = it }
    }

    @Test fun directExperienceSkipsThePromptOnNextLaunchWithoutEnablingCollection() = runBlocking {
        val store = Memory()
        val first = PermissionOnboarding(store)
        assertTrue(first.shouldPrompt { CoreAccess(false, false) })
        assertEquals(PermissionChoice.SKIP, first.choose(PermissionChoice.SKIP))
        assertEquals(true, store.data.value[booleanPreferencesKey("has_seen_permission_onboarding")])
        assertNull(store.data.value[booleanPreferencesKey("screen")])
        assertNull(store.data.value[booleanPreferencesKey("sleep")])
        assertFalse(PermissionOnboarding(store).shouldPrompt { error("Already seen") })
    }

    @Test fun visitingSettingsOnlyOnceEvenIfTheUserDeclinesTheSystemRequest() = runBlocking {
        val store = Memory()
        val first = PermissionOnboarding(store)
        assertTrue(first.shouldPrompt { CoreAccess(true, false) })
        assertEquals(PermissionChoice.SETTINGS, first.choose(PermissionChoice.SETTINGS))
        assertFalse(PermissionOnboarding(store).shouldPrompt { CoreAccess(true, false) })
    }

    @Test fun noPromptForReadyCoreEvenIfOptionalPermissionsAreMissing() = runBlocking {
        val store = Memory()
        val status = PermissionStatus(CoreAccess(true, true), false, false, 14)
        assertEquals(2, status.missingCount)
        assertFalse(PermissionOnboarding(store).shouldPrompt { status.core })
        assertFalse(PermissionOnboarding(store).shouldPrompt { CoreAccess(false, true) })
        assertEquals(1, status.copy(notifications = true, installs = true, appCount = 1).missingCount)
    }
}
