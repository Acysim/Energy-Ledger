package com.energy.ledger.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal class HealthStore(context: Context) {
    private val data = context.applicationContext.collectionStore
    private val options = stringPreferencesKey("health_choices")
    private val viewed = longPreferencesKey("health_last_view")
    private fun decode(raw: String?) = raw?.let { safelyRead { Json.decodeFromString<HealthPrefs>(it) } } ?: HealthPrefs()
    val prefs = data.data.map { decode(it[options]) }.distinctUntilChanged()
    val lastViewed = data.data.map { it[viewed] ?: 0L }.distinctUntilChanged()

    suspend fun update(change: (HealthPrefs) -> HealthPrefs) {
        data.edit { it[options] = Json.encodeToString(change(decode(it[options]))) }
    }
    suspend fun viewed(at: Long = System.currentTimeMillis()) {
        data.edit { it[viewed] = at }
    }
}

internal data class HealthPass(
    val access: HealthAccess, val result: HealthResult, val nextToken: String?, val key: String,
    val read: Set<Metric>, val counter: Boolean,
)

/** Permission decisions are shared between the worker, UI and offline integration tests. */
internal suspend fun Ledger.syncHealth(
    source: HealthDataSource, prefs: HealthPrefs, window: HealthWindow, background: Boolean,
    cursor: (String) -> String? = { null }, stillAllowed: suspend () -> Boolean = { true },
): HealthPass {
    val access = safelyRead { source.access() } ?: HealthAccess()
    val granted = access.readable(prefs, background)
    val key = listOf(window.today, window.days, window.cutoff, window.zone, prefs.exercise, prefs.watchFirst,
        granted.sortedBy { it.ordinal }).joinToString("/")
    val batch = if (granted.isEmpty()) HealthBatch() else
        safelyRead { source.read(window.copy(watchFirst = prefs.watchFirst), granted, cursor(key)) } ?: HealthBatch(failed = true)
    val read = granted intersect batch.complete
    // A successful empty day may use the optional counter. A failed read must not replace a watch total.
    val emptySteps = prefs.counter && Metric.STEPS in granted && !batch.failed && when {
        Metric.STEPS in read -> batch.measures[window.today]?.steps == null
        batch.nextToken != null -> {
            val date = window.today.toString()
            db.health().range(date, date).singleOrNull()?.stepSource != HEALTH_CONNECT
        }
        else -> false
    }
    val sample = if (access.useCounter(prefs, emptySteps)) safelyRead { source.counter() } else null
    // A permission sheet may close or disable access while paginated reads are in flight.
    val rechecked = if (read.isNotEmpty() || sample != null) safelyRead { source.access() } ?: HealthAccess()
        else access
    val accept = rechecked.readable(prefs, background).containsAll(granted) &&
        (sample == null || rechecked.useCounter(prefs, emptySteps)) && stillAllowed()
    val result = if (accept && (read.isNotEmpty() || sample != null))
        applyHealth(window, prefs, batch.copy(complete = read), sample)
    else HealthResult(partial = batch.failed || !accept)
    return HealthPass(rechecked, result, batch.nextToken.takeIf { accept && !batch.failed }, key,
        if (accept) granted else emptySet(), accept && sample != null)
}

internal object HealthRuntime {
    private val gate = Mutex()
    private val _syncing = MutableStateFlow(false)
    val syncing = _syncing.asStateFlow()
    private val _status = MutableStateFlow<String?>(null)
    val status = _status.asStateFlow()

    fun opened(app: Context) {
        app.deliveryState().edit().putLong("body_open", System.currentTimeMillis()).apply()
    }

    suspend fun sync(app: Context, ledger: Ledger, background: Boolean, force: Boolean = false,
                     source: HealthDataSource? = null) =
        withContext(Dispatchers.IO) {
            val store = HealthStore(app)
            if (!store.prefs.first().active) {
                _status.value = null
                return@withContext
            }
            gate.withLock {
                val p = store.prefs.first()
                if (!p.active) return@withLock
                val state = app.deliveryState()
                val now = System.currentTimeMillis()
                val profile = ledger.dao.profile() ?: return@withLock
                val window = HealthWindow(now, profile.dayCutoffMinutes, p.days, watchFirst = p.watchFirst)
                if (background && now - state.getLong("body_sync", 0) in 0..60_000L &&
                    state.getString("body_day", null) == window.today.toString()) return@withLock
                _syncing.value = true
                try {
                    val pass = withTimeoutOrNull(30_000L) {
                        safelyRead {
                            ledger.syncHealth(source ?: SystemHealth(app), p, window, background, cursor = { key ->
                                if (!force && state.getString("body_key", null) == key)
                                    state.getString("body_cursor", null) else null
                            }, stillAllowed = { store.prefs.first() == p && ledger.dao.profile()?.id == profile.id })
                        }
                    }
                    if (pass == null) {
                        if (!background) _status.value = "系统暂时未响应，已保留上次记录"
                        return@withLock
                    }
                    if (pass.read.isEmpty() && !pass.counter) {
                        if (!background) _status.value = when {
                            pass.access.useCounter(p) -> "等待手机计步器返回读数，稍后再试"
                            p.connect && pass.access.service == HealthService.AVAILABLE -> "未获得所选读取权限，可继续手动记账"
                            else -> "当前没有可读取的数据源，可继续手动记账"
                        }
                        return@withLock
                    }
                    val edit = state.edit().putLong("body_sync", now).putString("body_day", window.today.toString())
                    if (pass.read.isNotEmpty()) edit.putString("body_key", pass.key).putString("body_cursor", pass.nextToken)
                    edit.apply()
                    _status.value = when {
                        pass.result.partial -> "部分指标暂不可读，已保留其他结果"
                        pass.result.updated > 0 -> "更新 ${pass.result.updated} 天 · 入账 ${pass.result.posted} 笔"
                        else -> "已同步，暂无新记录"
                    }
                    if (pass.read.isNotEmpty() && !pass.result.partial && app.noticePermission()) {
                        deliverHealthNotice(app, ledger, window, p, pass.read)
                    }
                } finally { _syncing.value = false }
            }
        }
}

private suspend fun deliverHealthNotice(
    app: Context, ledger: Ledger, window: HealthWindow, p: HealthPrefs, granted: Set<Metric>
) {
    val prefs = ReminderStore(app).values.first()
    if (Scene.HEALTH !in prefs.enabled) return
    val state = app.deliveryState()
    val day = window.today.toString()
    val health = ledger.db.health()
    val data = health.range(window.today.minusDays(7).toString(), day).filter { it.source != DEMO_HEALTH }
    val suggestion = if (p.exercise == ExerciseMode.ASK && Metric.EXERCISE in granted) {
        val activities = ledger.dao.activities().filterNot { it.isArchived }.associateBy { it.code }
        health.during(window.today.minusDays(1).toString(), day).firstOrNull {
            val activity = activities[if (it.type == "步行") "walk" else "exercise"]
            it.state == "suggested" && !it.recordId.startsWith("demo:") &&
                it.exercise().minutes >= 20 && window.now - it.end in 0..7200000L &&
                activity != null && !health.occupied(it.start, it.end, activity.id)
        }
    } else null
    val event = bodyNotice(bodyWeek(data, window.today, p.sleepGoal), granted, suggestion, day,
        window.now, state.getLong("body_open", 0)) ?: return
    if (state.getString("body_${event.kind}", null) == event.event) return
    val person = ledger.dao.companionProfile() ?: CompanionProfile()
    val today = ledger.dao.day(day) ?: DailyState(day)
    if (NoticeCenter(app).send(Scene.HEALTH, event.event, day, prefs, person, today, event.facts,
            workoutToken = event.token)) {
        state.edit().putString("body_${event.kind}", event.event).apply()
    }
}
