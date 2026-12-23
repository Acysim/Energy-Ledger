package com.energy.ledger.data

import android.content.Context
import android.net.ConnectivityManager
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.core.Preferences as Stored
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

// DataStore repairs invalid protobuf bytes atomically. Preserve unrelated ledger tables and files.
private val Context.store by preferencesDataStore("preferences",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

// The custom slot uses v2.1's original paths and associated data. No re-encryption on upgrade.
private class ProfileKeys(private val provider: ApiProvider) {
    private val prefix = if (provider == ApiProvider.CUSTOM) "" else "byok.${provider.id}."
    val base = stringPreferencesKey(prefix + "base")
    val model = stringPreferencesKey(prefix + "model")
    val encrypted = stringPreferencesKey(prefix + "encrypted")
    fun binding(url: String) = prefix + url

    fun profile(data: Stored) = ApiProfile(provider, data[base] ?: provider.baseUrl,
        data[model] ?: provider.models.first(), data[encrypted] != null)
}

typealias Preferences = AiConfigRepository

class AiConfigRepository internal constructor(
    private val store: DataStore<Stored>,
    private val networkUnavailable: () -> Boolean = { false },
    private val vault: CredentialVault = CredentialVault()
) {
    constructor(context: Context) : this(context.applicationContext.store, networkCheck(context.applicationContext),
        CredentialVault(fallback = PrivateKeys(context.applicationContext.noBackupFilesDir)))

    private val slots = ApiProvider.entries.associateWith { ProfileKeys(it) }
    private val active = stringPreferencesKey("byok.active")
    private val bubble = booleanPreferencesKey("bubble")
    private val noThinking = booleanPreferencesKey("byok.preferNoThinking")
    private val revision = longPreferencesKey("byok.revision")
    private val activation = Mutex()

    // Take the lock before dispatching. A generation launched immediately after tapping Test
    // waits for the save, but never for the subsequent network call.
    private suspend fun <T> activeConfig(block: suspend () -> T): T = activation.withLock {
        withContext(Dispatchers.IO) { block() }
    }

    private fun selected(data: Stored): ApiProvider {
        val legacy = slots.getValue(ApiProvider.CUSTOM)
        return ApiProvider.entries.find { it.id == data[active] }
            ?: if (data[legacy.base] != null || data[legacy.model] != null || data[legacy.encrypted] != null)
                ApiProvider.CUSTOM else ApiProvider.DEEPSEEK
    }

    private val problem = MutableStateFlow<String?>(null)
    val storageProblem = problem.asStateFlow()

    val values = store.data.retryWhen { error, _ ->
        if (error !is IOException) return@retryWhen false
        problem.value = error.storageDetails("读取 API 偏好")
        emit(emptyPreferences())
        kotlinx.coroutines.delay(5000)
        true
    }.map { data ->
        Settings(selected(data), slots.mapValues { it.value.profile(data) }, data[bubble] ?: true,
            data[revision] ?: 0L, preferNoThinking = data[noThinking] ?: true)
    }

    private suspend fun token(provider: ApiProvider, data: Stored): String {
        val keys = slots.getValue(provider)
        val stored = data[keys.encrypted] ?: return ""
        return try {
            vault.read(provider, stored, keys.binding(keys.profile(data).baseUrl))
        } catch (failure: UnreadableCredential) {
            // v2 used one alias for every slot. A failed slot must not invalidate any others.
            var removed = false
            val updated = store.edit {
                if (it[keys.encrypted] == stored) {
                    it.remove(keys.encrypted)
                    if (selected(data) == provider) it[revision] = (it[revision] ?: 0L) + 1
                    removed = true
                }
            }
            if (removed) {
                val shared = vault.legacy(stored) && slots.values.any {
                    updated[it.encrypted]?.let(vault::legacy) == true
                }
                vault.reset(provider, stored, shared)
            }
            problem.value = failure.storageDetails("读取 ${provider.label} 密钥")
            throw failure
        }
    }

    suspend fun config(): ApiConfig = activeConfig {
        try {
            config(store.data.first())
        } catch (e: IOException) {
            problem.value = e.storageDetails("读取 API 配置")
            ApiConfig(unavailableReason = "读取 API 配置失败，请到 API 设置查看详情")
        }
    }

    private suspend fun config(data: Stored): ApiConfig {
        val provider = selected(data)
        val profile = slots.getValue(provider).profile(data)
        return try {
            ApiConfig(profile.baseUrl, token(provider, data), profile.model,
                revision = data[revision] ?: 0L, networkUnavailable = networkUnavailable,
                preferNoThinking = data[noThinking] ?: true)
        } catch (_: UnreadableCredential) {
            ApiConfig(profile.baseUrl, "", profile.model, "原密钥无法解密，请重新填写此服务商的 API Key",
                revision = data[revision] ?: 0L, preferNoThinking = data[noThinking] ?: true)
        }
    }

    /** Only model discovery previews a draft. It cannot send a saved key to another endpoint. */
    suspend fun preview(provider: ApiProvider, api: ApiConfig): ApiConfig = activeConfig {
        val base = api.baseUrl.trim()
        resolveChatCompletionsUrl(base)
        val keys = slots.getValue(provider)
        val data = store.data.first()
        val key = api.key.trim().ifEmpty {
            if (keys.profile(data).canReuseKey(base)) token(provider, data) else ""
        }
        ApiConfig(base, key, api.model.trim(), networkUnavailable = networkUnavailable,
            preferNoThinking = data[noThinking] ?: true)
    }

    suspend fun showBubble(show: Boolean) { store.edit { it[bubble] = show } }

    suspend fun setPreferNoThinking(enabled: Boolean) = activeConfig {
        store.edit { data ->
            if ((data[noThinking] ?: true) != enabled) {
                data[noThinking] = enabled
                data[revision] = (data[revision] ?: 0L) + 1
            }
        }
        Unit
    }

    /** Test exactly the committed snapshot, decoded by the same reader as the ledger. */
    suspend fun save(provider: ApiProvider, api: ApiConfig): ApiConfig = activeConfig {
        val keys = slots.getValue(provider)
        val base = api.baseUrl.trim()
        val model = api.model.trim()
        api.endpoint()
        require(api.key.trim().all { it.code in 33..126 }) { "API Key 含空格或无效字符，请重新填写" }
        val initial = store.data.first()
        val profile = keys.profile(initial)
        val supplied = api.key.trim()
        if (supplied.isEmpty() && profile.hasKey) {
            require(profile.canReuseKey(base)) { "接口地址已改变，请为新地址填写密钥或先移除旧密钥" }
        }
        val old = if (supplied.isEmpty() || base == profile.baseUrl) {
            try {
                token(provider, initial)
            } catch (e: UnreadableCredential) {
                if (supplied.isEmpty()) throw e
                ""
            }
        } else ""
        val next = supplied.ifEmpty { old }
        val changed = provider != selected(initial) || base != profile.baseUrl || model != profile.model ||
            (supplied.isNotEmpty() && supplied != old)
        val replacement = if (next.isNotEmpty() && (supplied.isNotEmpty() || base != profile.baseUrl))
            vault.write(provider, next, keys.binding(base)) else null
        val saved = store.edit { data ->
            if (replacement != null) data[keys.encrypted] = replacement
            data[keys.base] = base
            data[keys.model] = model
            data[active] = provider.id
            if (changed) data[revision] = (data[revision] ?: 0L) + 1
        }
        problem.value = null
        config(saved)
    }

    suspend fun removeKey(provider: ApiProvider) = activeConfig {
        store.edit { data ->
            val wasActive = selected(data) == provider
            val key = slots.getValue(provider).encrypted
            val removed = data.contains(key)
            data.remove(key)
            if (removed && wasActive) {
                data[revision] = (data[revision] ?: 0L) + 1
            }
        }
        Unit
    }
}

// Probe only after a transport failure. A private endpoint or loopback can work without internet.
private fun networkCheck(context: Context): () -> Boolean {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    return { connectivity != null && connectivity.activeNetwork == null }
}
