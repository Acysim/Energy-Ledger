package com.energy.ledger.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal val Context.guideStore by preferencesDataStore("tutorial")
private val seen = booleanPreferencesKey("has_seen_first_guide")

internal fun needsFirstGuide(seen: Boolean, hasLogs: Boolean, hasArchives: Boolean, permissionSeen: Boolean,
                             firstInstallTime: Long, lastUpdateTime: Long): Boolean =
    !seen && !hasLogs && !hasArchives && !permissionSeen && firstInstallTime > 0 &&
        firstInstallTime == lastUpdateTime

internal enum class GuideLaunch { FIRST, SILENT, ANOTHER_WINDOW }

internal class TutorialStore(context: Context) {
    private val app = context.applicationContext
    private val token = Any()

    // One owner across simultaneous activities. Never keep a Context or a durable "started" flag here.
    private companion object { val owner = AtomicReference<Any?>(null) }

    suspend fun completed(): Boolean = app.guideStore.data.first()[seen] == true

    @Suppress("DEPRECATION")
    suspend fun claim(ledger: Ledger): GuideLaunch = withContext(Dispatchers.IO) {
        if (!owner.compareAndSet(null, token)) return@withContext GuideLaunch.ANOTHER_WINDOW
        var active = false
        try {
            if (completed()) return@withContext GuideLaunch.SILENT
            val pkg = runCatching { app.packageManager.getPackageInfo(app.packageName, 0) }.getOrNull()
            active = needsFirstGuide(false, ledger.dao.hasLedgerEntries(), ledger.db.journal().hasArchives(),
                PermissionOnboarding(app.collectionStore).alreadySeen(), pkg?.firstInstallTime ?: 0L,
                pkg?.lastUpdateTime ?: 0L)
            if (active) GuideLaunch.FIRST else {
                // Keep upgrades and restored books silent even if their history is cleared later.
                markSeen()
                GuideLaunch.SILENT
            }
        } finally {
            if (!active) release()
        }
    }

    suspend fun finish() {
        try { markSeen() } finally { release() }
    }

    private suspend fun markSeen() { app.guideStore.edit { it[seen] = true } }
    fun release() { owner.compareAndSet(token, null) }
}
