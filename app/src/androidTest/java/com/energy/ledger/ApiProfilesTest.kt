package com.energy.ledger

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences as StoredValues
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.platform.app.InstrumentationRegistry
import com.energy.ledger.data.ApiConfig
import com.energy.ledger.data.ApiProvider
import com.energy.ledger.data.Preferences
import com.energy.ledger.data.Vault
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Exercise real Android Keystore encryption, but never open the app's preferences file. */
@org.junit.runner.RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
class ApiProfilesTest {
    private lateinit var file: File
    private lateinit var scope: CoroutineScope
    private lateinit var store: DataStore<StoredValues>
    private lateinit var prefs: Preferences
    // Robolectric has no AndroidKeyStore service. Exercise the same persistence and migration
    // contract with an isolated test key source. Instrumented Android still uses the device.
    private val hostKeys = if (!java.lang.Boolean.getBoolean("ledger.hostAndroid")) null else
        object : com.energy.ledger.data.KeySource {
            val keys = mutableMapOf<String, javax.crypto.SecretKey>()
            override fun load(alias: String) = keys.getOrPut(alias) {
                javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            }
            override fun reset(alias: String) { keys.remove(alias) }
        }

    @Before fun start() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        file = File(cache, "api-test-${UUID.randomUUID()}.preferences_pb")
        open()
    }

    private fun open() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        store = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        prefs = if (hostKeys == null) Preferences(store)
            else Preferences(store, vault = com.energy.ledger.data.CredentialVault(hostKeys))
    }

    private suspend fun reopen() {
        scope.coroutineContext.job.cancelAndJoin()
        open()
    }

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        file.delete()
    }

    private fun assertEncrypted(token: String) {
        assertTrue(file.length() > 0)
        assertFalse(token in file.readBytes().decodeToString())
    }

    @Test fun allProvidersPersistIndependentlyAndBlankKeyKeepsSavedCredential() = runBlocking {
        val profiles = ApiProvider.entries.associateWith { provider ->
            val url = if (provider == ApiProvider.CUSTOM) "https://relay.example.com/custom/v3" else provider.baseUrl
            val model = if (provider == ApiProvider.CUSTOM) "relay-model" else provider.models.last()
            ApiConfig(url, "synthetic-test-${provider.name}", model)
        }
        for ((provider, api) in profiles) {
            prefs.save(provider, api)
            assertEquals(provider, prefs.values.first().provider)
            assertEquals(api.key, prefs.config().key)
        }
        reopen()
        val state = prefs.values.first()
        assertTrue(state.hasKey)
        assertEquals(profiles.keys.last(), state.provider)
        for ((provider, api) in profiles) {
            val saved = state.profiles.getValue(provider)
            assertEquals(api.baseUrl, saved.baseUrl)
            assertEquals(api.model, saved.model)
            assertTrue(saved.hasKey)
            assertFalse(api.key in state.toString())
            assertEncrypted(api.key)
            val edited = ApiConfig(saved.baseUrl, "", "edited-${provider.name}")
            assertEquals(api.key, prefs.preview(provider, edited).key)
            prefs.save(provider, edited)
            assertEquals(api.key, prefs.config().key)
            assertEquals(edited.model, prefs.config().model)
        }
    }

    @Test fun changedEndpointRequiresANewKeyAndFailedSavePreservesOriginal() = runBlocking {
        val provider = ApiProvider.CUSTOM
        val original = ApiConfig("https://relay.example.com/v1", "synthetic-original-token", "original")
        prefs.save(provider, original)
        val same = ApiConfig("https://relay.example.com/v1/chat/completions/", "", "new-model")
        assertEquals(original.key, prefs.preview(provider, same).key)
        for (url in listOf("https://another.example.com/v1", "https://relay.example.com/v2")) {
            val changed = ApiConfig(url, "", "new-model")
            assertTrue(prefs.preview(provider, changed).key.isEmpty())
            assertTrue(runCatching { prefs.save(provider, changed) }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(original.key, prefs.config().key)
            assertEquals(original.baseUrl, prefs.config().baseUrl)
        }
        prefs.save(provider, same)
        reopen()
        assertEquals(original.key, prefs.config().key)
        assertEquals(same.baseUrl, prefs.config().baseUrl)
        val replacement = ApiConfig("https://another.example.com/v1", "synthetic-other-token", "new-model")
        prefs.save(provider, replacement)
        reopen()
        assertEquals(replacement.baseUrl, prefs.config().baseUrl)
        assertEquals(replacement.key, prefs.config().key)
        assertEncrypted(replacement.key)
    }

    @Test fun providerKeysAreSeparateEvenAtSameEndpointAndRemovalIsScoped() = runBlocking {
        val url = ApiProvider.DEEPSEEK.baseUrl
        val first = ApiConfig(url, "synthetic-direct-token", "direct")
        val second = ApiConfig(url, "synthetic-proxy-token", "proxy")
        prefs.save(ApiProvider.DEEPSEEK, first)
        prefs.save(ApiProvider.CUSTOM, second)
        assertEquals(first.key, prefs.preview(ApiProvider.DEEPSEEK, ApiConfig(url, "", "edited")).key)
        assertEquals(second.key, prefs.config().key)
        prefs.removeKey(ApiProvider.CUSTOM)
        reopen()
        val state = prefs.values.first()
        assertFalse(state.hasKey)
        assertFalse(state.profiles.getValue(ApiProvider.CUSTOM).hasKey)
        assertEquals(second.model, state.profiles.getValue(ApiProvider.CUSTOM).model)
        assertTrue(prefs.config().key.isEmpty())
        prefs.save(ApiProvider.DEEPSEEK, ApiConfig(url, "", "back"))
        assertEquals(first.key, prefs.config().key)
    }

    @Test fun legacyCustomKeyModelAndBubbleSurviveUpgradeAndSwitching() = runBlocking {
        val old = ApiConfig("https://legacy.example.com/router/v2/", "synthetic-legacy-token", "legacy-model")
        store.edit {
            it[stringPreferencesKey("base")] = old.baseUrl
            it[stringPreferencesKey("model")] = old.model
            it[stringPreferencesKey("encrypted")] = Vault.encrypt(old.key, old.baseUrl, hostKeys)
            it[booleanPreferencesKey("bubble")] = false
        }
        reopen()
        val upgraded = prefs.values.first()
        assertEquals(ApiProvider.CUSTOM, upgraded.provider)
        assertTrue(upgraded.hasKey)
        assertFalse(upgraded.bubble)
        assertEquals(old.model, upgraded.profiles.getValue(ApiProvider.CUSTOM).model)
        assertEquals(old.key, prefs.config().key)
        assertEquals(old.endpoint(), prefs.config().endpoint())
        val next = ApiProvider.KIMI
        prefs.save(next, ApiConfig(next.baseUrl, "synthetic-kimi-token", next.models.first()))
        reopen()
        assertEquals(next, prefs.values.first().provider)
        prefs.save(ApiProvider.CUSTOM, ApiConfig(old.baseUrl, "", old.model))
        assertEquals(old.key, prefs.config().key)
        assertFalse(prefs.values.first().bubble)
        assertEncrypted(old.key)
        prefs.removeKey(ApiProvider.CUSTOM)
        reopen()
        assertTrue(prefs.config().key.isEmpty())
        assertFalse(prefs.values.first().hasKey)
    }
}
