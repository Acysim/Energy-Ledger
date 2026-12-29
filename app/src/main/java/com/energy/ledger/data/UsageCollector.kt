package com.energy.ledger.data

import android.app.AppOpsManager
import android.app.usage.UsageEvents.Event
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.Settings as SystemSettings
import android.util.Log
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.work.*
import com.energy.ledger.domain.Signal
import com.energy.ledger.domain.SignalKind
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal val Context.collectionStore by preferencesDataStore("collection",
    corruptionHandler = ReplaceFileCorruptionHandler { failure ->
        CollectionDiagnostics.record(failure, "采集配置损坏，已重建")
        emptyPreferences()
    })
internal val collectScreen = booleanPreferencesKey("screen")
internal val collectSleep = booleanPreferencesKey("sleep")
private val detectNaps = booleanPreferencesKey("naps")
private val customWindow = booleanPreferencesKey("custom")
private val windowStart = intPreferencesKey("start")
private val windowEnd = intPreferencesKey("end")
private val bedtimeBuffer = intPreferencesKey("buffer")
private val bufferConfigured = booleanPreferencesKey("buffer_configured_v25")
private const val WORK_NAME = "ledger-usage-sync"
internal const val HISTORY_MS = 48 * 60 * 60_000L
private val syncLock = Mutex()
internal val collectionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO +
    CoroutineExceptionHandler { _, error ->
        // Background collection must never block manual bookkeeping or log usage data.
        CollectionDiagnostics.record(error)
        Log.w("UsageCollector", "同步暂停 (${error.javaClass.simpleName})")
    })

// v2.4 wrote 10 even when only the screen switch changed. Preserve deliberate custom values.
internal fun storedBuffer(value: Int?, configured: Boolean) =
    value?.takeIf { it in 0..60 && (configured || it != 10) } ?: 0

data class UsageSyncReport(val screenCount: Int = 0, val sleepCount: Int = 0, val written: Int = 0)

private val screenCursor = EventCursor()
private val sleepCursor = EventCursor()

class UsageCollector(context: Context) {
    private var lastResume = -3_000L
    private var pendingResume: Job? = null
    @Volatile private var foreground = false
    private var scheduled: Boolean? = null
    private val catalog by lazy { AppCatalog(app) }
    private suspend fun presence(ledger: Ledger, window: EventWindow?): com.energy.ledger.domain.PresenceHistory {
        if (window == null) return com.energy.ledger.domain.PresenceHistory()
        val settings = PresenceStore(app).options.first()
        if (!settings.screen) return com.energy.ledger.domain.PresenceHistory()
        val rules = ledger.dao.rules()
        return PresenceJournal.history(app, window, settings, rules)
    }
    private val excluded by lazy { excludedPackages() }
    private val app = context.applicationContext
    val prefs: Flow<CollectionPrefs> = app.collectionStore.data
        .catch { e ->
            if (e is CancellationException) throw e
            CollectionDiagnostics.record(e, "读取采集设置")
            emit(emptyPreferences())
        }
        .map { data ->
            CollectionPrefs(data[collectScreen] == true, data[collectSleep] == true,
                data[detectNaps] == true, data[customWindow] == true, data[windowStart] ?: 1200,
                data[windowEnd] ?: 840, storedBuffer(data[bedtimeBuffer], data[bufferConfigured] == true))
        }.distinctUntilChanged()

    suspend fun save(p: CollectionPrefs) = withContext(Dispatchers.IO) {
        require(p.start in 0..1439 && p.end in 0..1439 && p.start != p.end) { "请检查睡眠时间段" }
        require(p.buffer in 0..60) { "入睡缓冲应在 0 至 60 分钟之间" }
        syncLock.withLock {
            atStage("保存采集设置") { app.collectionStore.edit {
                it[collectScreen] = p.screen
                it[collectSleep] = p.sleep
                it[detectNaps] = p.naps
                it[customWindow] = p.custom
                it[windowStart] = p.start
                it[windowEnd] = p.end
                it[bedtimeBuffer] = p.buffer
                it[bufferConfigured] = true
            } }
            if (!p.screen) screenCursor.clear()
            if (!p.sleep) sleepCursor.clear()
            configure(p, schedule = true)
            Unit
        }
    }

    /** AppOps can be unreliable on OEM builds. A successful empty probe alone is inconclusive. */
    @Suppress("DEPRECATION")
    private fun probe(): Boolean = atStage("权限校验") {
        val ops = app.getSystemService(AppOpsManager::class.java)
        val op = AppOpsManager.OPSTR_GET_USAGE_STATS
        val mode = runCatching {
            if (Build.VERSION.SDK_INT >= 29) ops?.unsafeCheckOpNoThrow(op, Process.myUid(), app.packageName)
            else ops?.checkOpNoThrow(op, Process.myUid(), app.packageName)
        }
        val now = System.currentTimeMillis()
        val manager = checkNotNull(app.getSystemService(UsageStatsManager::class.java)) { "系统使用情况服务不可用" }
        val observed = mode.getOrNull() != AppOpsManager.MODE_ALLOWED &&
            manager.queryEvents(now - 60_000L, now)?.hasNextEvent() == true
        if (!observed) mode.exceptionOrNull()?.let { throw it }
        observed || mode.getOrNull() == AppOpsManager.MODE_ALLOWED
    }

    fun granted(): Boolean = try { probe() } catch (e: OperationFailure) {
        CollectionDiagnostics.record(e)
        false
    }

    private suspend fun configure(p: CollectionPrefs, schedule: Boolean): Boolean {
        val enabled = (p.screen || p.sleep) && probe()
        atStage("注册行为信号") { SignalHistory.configure(app, enabled && p.sleep, enabled && p.screen) }
        if (schedule && scheduled != enabled) atStage("后台同步调度") {
            val manager = WorkManager.getInstance(app)
            if (enabled) {
                val work = PeriodicWorkRequestBuilder<UsageSyncWorker>(45, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                    .setInitialDelay(45, TimeUnit.MINUTES)
                    .build()
                manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, work)
            } else {
                manager.cancelUniqueWork(WORK_NAME)
            }
            scheduled = enabled
        }
        return enabled
    }

    fun onForeground() {
        foreground = true
        // A rapid second return still deserves a trailing poll, even during a slow first sync.
        val stamp = SystemClock.elapsedRealtime()
        val wait = (lastResume + 1_000L - stamp).coerceAtLeast(0L)
        if (wait > 0 && pendingResume?.isActive == true) return
        if (wait == 0L) {
            lastResume = stamp
            collectionScope.launch { syncReport(schedule = true) }
        } else {
            pendingResume = collectionScope.launch {
                delay(wait)
                syncReport(schedule = true)
            }
        }
    }

    fun onBackground() {
        foreground = false
        collectionScope.launch { SignalHistory.snapshotAlarm(app) }
    }

    suspend fun sync(): Int = syncReport().written

    suspend fun syncReport(testBoth: Boolean = false, schedule: Boolean = false,
                           manual: Boolean = false): UsageSyncReport = withContext(Dispatchers.IO) {
        syncLock.withLock {
            val stored = prefs.first()
            val p = if (testBoth) stored.copy(screen = true, sleep = true) else stored
            val enabled = if (testBoth) probe() else configure(p, schedule)
            if (!enabled) {
                screenCursor.clear()
                sleepCursor.clear()
                if (testBoth || manual) atStage("权限校验") {
                    error(if (p.screen || p.sleep) "请在「我的 → 权限与后台保活中心」开启使用情况访问权限"
                        else "请先在「我的 → 自动采集与规则」开启屏幕时间或睡眠识别")
                }
                return@withLock UsageSyncReport()
            }
            val ledger = atStage("打开数据库") { Ledger(LedgerDatabase.open(app)) }
            val cutoff = atStage("读取日切设置") { ledger.dao.profile()?.dayCutoffMinutes ?: 240 }
            val now = System.currentTimeMillis()
            val windows = usageWindows(now, cutoff, p)
            if (manual || testBoth) {
                screenCursor.clear()
                sleepCursor.clear()
            }
            val history = atStage("读取补充信号") { SignalHistory.read(app, now) }
            val screen = atStage("屏幕事件读取") {
                val stream = screenCursor.read(windows.screen, ::readEvents)
                val window = windows.screen ?: return@atStage emptyList<Signal>()
                val extra = history.filter { it.at in window.from..window.until && it.kind in
                    setOf(SignalKind.ON, SignalKind.OFF, SignalKind.UNLOCK) }
                // Do not synthesize an end at resume/refresh time for a stale foreground.
                stream + extra
            }
            // onResume can precede delivery of its UsageEvents. Try once more without
            // assigning an unverified end time or holding the write lock while waiting.
            if (schedule && p.screen && foreground && screen.lastOrNull {
                    it.kind == SignalKind.RESUME
                }?.pkg != app.packageName) {
                collectionScope.launch {
                    delay(750)
                    if (foreground) syncReport()
                }
            }
            val sleep = atStage("睡眠事件读取") {
                val stream = sleepCursor.read(windows.sleep, ::readEvents)
                val window = windows.sleep ?: return@atStage emptyList<Signal>()
                stream + history.filter { it.at in window.from..window.until }
            }
            val ignored = if (p.screen) atStage("识别系统应用") { excluded } else emptySet()
            val plan = planUsage(screen, p, now, cutoff, ignored, sleep, presence(ledger, windows.screen))
            val packages = plan.visits.mapTo(mutableSetOf()) { it.packageName }
            val apps = atStage("读取应用名称") { packages.associateWith(catalog::describe) }
            val written = if (plan.spans.isEmpty() && plan.rests.isEmpty()) 0 else
                ledger.postUsage(plan, sleep, p, now, apps, cutoff)
            if (!stored.screen) screenCursor.clear()
            if (!stored.sleep) sleepCursor.clear()
            CollectionDiagnostics.last.value = null
            UsageSyncReport(plan.visits.size, plan.rests.size, written)
        }
    }

    /** Pull closed sessions from the previous window before sealing. Do not bill an open tail. */
    internal suspend fun collectClosingDay(ledger: Ledger, day: java.time.LocalDate, cutoff: Int) {
        val p = prefs.first()
        if ((!p.screen && !p.sleep) || !granted()) return
        syncLock.withLock {
            val end = day.plusDays(1).atMinute(cutoff).epoch() - 1
            val windows = usageWindows(end, cutoff, p)
            val extra = SignalHistory.read(app, System.currentTimeMillis())
            fun read(window: EventWindow?) = window?.let { w ->
                readEvents(w.from, w.until + 1) + extra.filter { it.at in w.from..w.until }
            }.orEmpty()
            val sleep = read(windows.sleep)
            val plan = planUsage(read(windows.screen), p, end, cutoff, excluded, sleep, presence(ledger, windows.screen))
            if (plan.spans.isNotEmpty() || plan.rests.isNotEmpty()) {
                val apps = plan.visits.map { it.packageName }.distinct().associateWith(catalog::describe)
                ledger.postUsage(plan, sleep, p, end, apps, cutoff)
            }
        }
    }

    internal fun readEvents(from: Long, until: Long): List<Signal> {
        val manager = checkNotNull(app.getSystemService(UsageStatsManager::class.java)) { "系统使用情况服务不可用" }
        val stream = manager.queryEvents(from, until)
        val event = Event()
        val result = mutableListOf<Signal>()
        while (stream?.getNextEvent(event) == true) {
            // API 26 MOVE_TO_FOREGROUND/BACKGROUND are the same numeric constants.
            val kind = when (event.eventType) {
                Event.ACTIVITY_RESUMED -> SignalKind.RESUME
                Event.ACTIVITY_PAUSED -> SignalKind.PAUSE
                Event.ACTIVITY_STOPPED -> SignalKind.STOP
                Event.KEYGUARD_SHOWN -> SignalKind.LOCK
                Event.DEVICE_SHUTDOWN -> SignalKind.SHUTDOWN
                Event.USER_INTERACTION -> SignalKind.INTERACTION
                Event.SCREEN_INTERACTIVE -> SignalKind.ON
                Event.SCREEN_NON_INTERACTIVE -> SignalKind.OFF
                Event.KEYGUARD_HIDDEN -> SignalKind.UNLOCK
                else -> continue
            }
            result += Signal(event.timeStamp, kind, event.packageName.orEmpty())
        }
        return result
    }

    @Suppress("DEPRECATION")
    private fun excludedPackages(): Set<String> = buildSet {
        add(app.packageName)
        addAll(listOf("android", "com.android.systemui", "com.android.keyguard",
            "com.android.settings", "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.android.packageinstaller", "com.google.android.packageinstaller"))
        val pm = app.packageManager
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        for (intent in listOf(home, Intent(SystemSettings.ACTION_SETTINGS))) {
            pm.queryIntentActivities(intent, 0).mapTo(this) { it.activityInfo.packageName }
        }
    }

}

class UsageSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        UsageCollector(applicationContext).sync()
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CollectionDiagnostics.record(e)
        // Back off once on a transient provider/DB error, then await the next period.
        if (runAttemptCount < 1) Result.retry() else Result.failure()
    }
}
