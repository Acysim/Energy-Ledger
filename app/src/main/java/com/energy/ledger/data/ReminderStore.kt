package com.energy.ledger.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal class ReminderStore(context: Context) {
    private val store = context.applicationContext.collectionStore
    private val key = stringPreferencesKey("journal_reminder_prefs")
    private fun decode(raw: String?) = raw?.let {
        runCatching { Json.decodeFromString<ReminderPrefs>(it).also(ReminderPrefs::validate) }.getOrNull()
    } ?: ReminderPrefs()
    val values = store.data.map { decode(it[key]) }.distinctUntilChanged()

    suspend fun update(change: (ReminderPrefs) -> ReminderPrefs) {
        store.edit { data ->
            val p = change(decode(data[key]))
            p.validate()
            data[key] = Json.encodeToString(p)
        }
    }
}
