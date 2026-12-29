package com.energy.ledger.data

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences as Stored
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal data class CoreAccess(val usage: Boolean, val background: Boolean) {
    val readyCount get() = listOf(usage, background).count { it }
}

internal data class PermissionStatus(
    val core: CoreAccess, val notifications: Boolean, val installs: Boolean, val appCount: Int?
) {
    // Some ROMs return only bundled apps and a few allowlisted launchers.
    // A low count is a hint to check Settings, not proof of denial.
    val appsVisible get() = (appCount ?: 0) >= 3
    val missingCount get() = 5 - core.readyCount - listOf(notifications, installs, appsVisible).count { it }
}

internal enum class PermissionChoice { SETTINGS, SKIP }

internal class PermissionOnboarding(private val store: DataStore<Stored>) {
    private val seen = booleanPreferencesKey("has_seen_permission_onboarding")

    suspend fun alreadySeen() = store.data.first()[seen] == true

    suspend fun shouldPrompt(readAccess: suspend () -> CoreAccess): Boolean {
        if (alreadySeen()) return false
        if (readAccess().readyCount < 2) return true
        // A later revocation must not cause the first-launch prompt to appear.
        markSeen()
        return false
    }

    private suspend fun markSeen() { store.edit { it[seen] = true } }

    suspend fun choose(choice: PermissionChoice): PermissionChoice {
        markSeen()
        return choice
    }
}

internal class PermissionAccess(context: Context, private val collector: UsageCollector) {
    private val app = context.applicationContext
    val onboarding = PermissionOnboarding(app.collectionStore)

    suspend fun core(): CoreAccess = withContext(Dispatchers.IO) {
        val background = runCatching {
            app.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(app.packageName) == true
        }.getOrDefault(false)
        CoreAccess(collector.granted(), background)
    }

    @Suppress("DEPRECATION")
    suspend fun status(): PermissionStatus = withContext(Dispatchers.IO) {
        val access = core()
        val notifications = runCatching {
            (Build.VERSION.SDK_INT < 33 ||
                app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
                app.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
        }.getOrDefault(false)
        val installs = runCatching { app.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
        val appCount = runCatching {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            app.packageManager.queryIntentActivities(launcher, 0).asSequence()
                .mapNotNull { it.activityInfo?.applicationInfo }
                .filter { it.packageName != app.packageName && it.flags and ApplicationInfo.FLAG_SYSTEM == 0 }
                .map { it.packageName }.distinct().count()
        }.getOrNull()
        PermissionStatus(access, notifications, installs, appCount)
    }
}
