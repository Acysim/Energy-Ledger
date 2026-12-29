package com.energy.ledger.data

import android.app.usage.UsageStatsManager
import com.energy.ledger.domain.PresenceKeys
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class AppFilter(val title: String) {
    ALL("全部"), WEB("网页站点"), MEDIA("听歌媒体"), GAME("游戏"), PHONE("手机应用"), PC("电脑应用"),
    INSTALLED("全部已安装"), RECENT("近期使用"), CONFIGURED("已配置规则"), IGNORED("已忽略")
}

internal data class CatalogApp(
    val pkg: String,
    val info: AppInfo?,
    val lastUsed: Long?,
    val rule: AppEnergyRule?
) {
    val label = info?.label?.takeUnless { it.isBlank() || it == pkg } ?: rule?.appLabel ?: PresenceKeys.preset(pkg)?.title ?: pkg

    fun matches(filter: AppFilter, query: String): Boolean {
        val included = when (filter) {
            AppFilter.ALL -> true
            AppFilter.WEB -> pkg.startsWith("web:")
            AppFilter.MEDIA -> pkg.startsWith("media:")
            AppFilter.GAME -> pkg.startsWith("game:") || rule?.categoryTag == "game" ||
                info?.category == "game" || pkg in PresenceKeys.games
            AppFilter.PHONE -> ':' !in pkg
            AppFilter.PC -> pkg.startsWith("win:") || pkg.startsWith("media:win:")
            AppFilter.INSTALLED -> info != null
            AppFilter.RECENT -> lastUsed != null
            AppFilter.CONFIGURED -> rule != null
            AppFilter.IGNORED -> rule != null && (rule.isIgnored || !rule.autoImportEnabled)
        }
        return included && (label.contains(query, true) || pkg.contains(query, true))
    }

    fun editable(defaults: AppRuleDefaults) = rule?.copy(appLabel = label) ?: defaults.suggest(pkg, info)
}

internal data class AppScan(
    val installed: Map<String, AppInfo>,
    val recent: Map<String, Long>?,
    val partial: Boolean = false
) {
    /** Keep stale rules editable even if the package was removed or cannot be resolved. */
    fun merge(self: String, rules: List<AppEnergyRule>): List<CatalogApp> {
        val byPackage = rules.associateBy { it.packageName }
        val names = installed.keys + recent.orEmpty().keys + byPackage.keys
        return names.asSequence().filter { it.isNotBlank() && it != self }
            .map { CatalogApp(it, installed[it], recent?.get(it), byPackage[it]) }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { app: CatalogApp -> app.label }
                .thenBy { it.pkg }).toList()
    }
}

internal fun ApplicationInfo.appInfo(pm: PackageManager): AppInfo {
    val name = runCatching { loadLabel(pm).toString().trim() }.getOrNull()
    val tag = if (packageName in PresenceKeys.games) "game" else when (category) {
        ApplicationInfo.CATEGORY_GAME -> "game"
        ApplicationInfo.CATEGORY_AUDIO -> "audio"
        ApplicationInfo.CATEGORY_VIDEO -> "video"
        ApplicationInfo.CATEGORY_SOCIAL -> "social"
        ApplicationInfo.CATEGORY_PRODUCTIVITY -> "work"
        else -> "other"
    }
    return AppInfo(name?.takeIf { it.isNotEmpty() } ?: packageName, tag)
}

internal class AppCatalog(context: Context) {
    private val app = context.applicationContext
    private val pm = app.packageManager
    private companion object {
        val icons = LruCache<String, Bitmap>(96)
        val names = LruCache<String, AppInfo>(512)
        val iconIo = Dispatchers.IO.limitedParallelism(4)
    }

    @Suppress("DEPRECATION")
    fun describe(pkg: String): AppInfo = PresenceKeys.preset(pkg)?.let { AppInfo(it.title, it.tag) }
        ?: names.get(pkg) ?: runCatching {
        pm.getApplicationInfo(pkg, 0).appInfo(pm).also { names.put(pkg, it) }
    }.getOrElse { AppInfo(pkg, "other") }

    @Suppress("DEPRECATION")
    suspend fun scan(granted: Boolean, configured: Set<String>): AppScan = withContext(Dispatchers.IO) {
        val recent = if (!granted) null else runCatching {
            val now = System.currentTimeMillis()
            val start = now - TimeUnit.DAYS.toMillis(7)
            app.getSystemService(UsageStatsManager::class.java)?.queryAndAggregateUsageStats(start, now)
                ?.filterValues { it.lastTimeUsed in start..now }?.mapValues { it.value.lastTimeUsed }
        }.getOrNull()
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val packages = mutableMapOf<String, ApplicationInfo>()
        val launchers = runCatching { pm.queryIntentActivities(launcher, 0) }.getOrNull()
        for (result in launchers.orEmpty()) {
            val info = result.activityInfo?.applicationInfo ?: continue
            packages[info.packageName] = info
        }
        // Include third-party apps with no visible launcher activity on this ROM.
        val installed = runCatching { pm.getInstalledApplications(0) }.getOrNull()
        val known = recent.orEmpty().keys + configured.filterNot { it.contains(':') }
        for (info in installed.orEmpty()) {
            if ((info.flags and ApplicationInfo.FLAG_SYSTEM) == 0 || info.packageName in known) {
                packages[info.packageName] = info
            }
        }
        for (pkg in known - packages.keys) {
            ensureActive()
            runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()?.let { packages[pkg] = it }
        }
        packages.remove(app.packageName)
        val apps = packages.mapValues {
            ensureActive()
            names.get(it.key) ?: it.value.appInfo(pm).also { info -> names.put(it.key, info) }
        }
        AppScan(apps, recent, partial = launchers == null || installed == null)
    }

    suspend fun icon(pkg: String): Bitmap? = icons.get(pkg) ?: withContext(iconIo) {
        ensureActive()
        icons.get(pkg) ?: runCatching { pm.getApplicationIcon(pkg).toBitmap(96, 96) }.getOrNull()?.also { icons.put(pkg, it) }
    }
}
