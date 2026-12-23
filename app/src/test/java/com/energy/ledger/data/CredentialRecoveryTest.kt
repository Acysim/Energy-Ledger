package com.energy.ledger.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences as Stored
import androidx.datastore.preferences.core.emptyPreferences
import java.io.IOException
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CredentialRecoveryTest {
    @get:Rule val folder = TemporaryFolder()

    private class Memory : DataStore<Stored> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (Stored) -> Stored): Stored =
            transform(data.value).also { data.value = it }
    }

    private class Device : KeySource {
        val keys = mutableMapOf<String, SecretKey>()
        var failures = 0
        var resets = 0
        override fun load(alias: String): SecretKey {
            if (failures > 0) {
                failures--
                throw GeneralSecurityException("hardware key unavailable")
            }
            return keys.getOrPut(alias) { KeyGenerator.getInstance("AES").generateKey() }
        }
        override fun reset(alias: String) {
            resets++
            keys.remove(alias)
        }
    }

    private val storage = Memory()
    private val hardware = Device()
    private fun settings() = AiConfigRepository(storage, vault = CredentialVault(hardware, PrivateKeys(folder.root)))
    private val provider = ApiProvider.SILICONFLOW
    private val api = ApiConfig(provider.baseUrl, "synthetic-secret-for-test", provider.models.first())

    @Test fun failingHardwareRepairsOnceThenPersistsPrivateCiphertextAcrossRestart() = runBlocking {
        hardware.failures = 20
        val saved = settings().save(provider, api)
        assertEquals(1, hardware.resets)
        assertEquals(api.key, saved.key)
        val reloaded = settings().config()
        assertEquals(api.key, reloaded.key)
        assertEquals(api.baseUrl, reloaded.baseUrl)
        assertEquals(api.model, reloaded.model)
        assertFalse(api.key in storage.data.value.toString())
        assertFalse(folder.root.listFiles().orEmpty().any { api.key in it.readBytes().decodeToString() })
        assertEquals("", settings().preview(provider, ApiConfig("https://other.example")).key)
    }

    @Test fun transientReadFailureRetriesWithoutDiscardingExistingKey() = runBlocking {
        val repo = settings()
        repo.save(provider, api)
        hardware.failures = 1
        assertEquals(api.key, repo.config().key)
        assertEquals(0, hardware.resets)
    }

    @Test fun unrecoverableReadIsIsolatedAndReplacementSurvivesUnavailableHardware() = runBlocking {
        val repo = settings()
        val other = ApiProvider.KIMI
        repo.save(other, ApiConfig(other.baseUrl, "unaffected"))
        repo.save(provider, api)
        hardware.failures = 20
        assertTrue(repo.config().key.isEmpty())
        assertFalse(repo.values.first().hasKey)
        assertEquals(1, hardware.resets)
        assertTrue("GeneralSecurityException" in requireNotNull(repo.storageProblem.value))
        assertEquals(api.key, repo.save(provider, api).key)
        hardware.failures = 0
        assertEquals(api.key, settings().config().key)
        assertEquals("unaffected", repo.preview(other, ApiConfig(other.baseUrl)).key)
    }

    @Test fun wrongKeyTriggersTagFailureAndASecondSaveWorks() = runBlocking {
        val repo = settings()
        repo.save(provider, api)
        hardware.keys.clear()
        assertTrue(repo.config().key.isBlank())
        assertTrue("AEADBadTagException" in requireNotNull(repo.storageProblem.value))
        assertEquals(api.key, repo.save(provider, api).key)
        assertNull(repo.storageProblem.value)
    }

    @Test fun ioDiagnosticsShowClassAndCauseWithoutExposingCredential() {
        val detail = IOException("disk full " + api.key).storageDetails("配置", api.key)
        assertTrue("IOException" in detail && "disk full" in detail)
        assertFalse(api.key in detail)
    }
}
