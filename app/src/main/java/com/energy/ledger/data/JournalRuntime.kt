package com.energy.ledger.data

import android.app.Application
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.room.InvalidationTracker
import com.energy.ledger.domain.EnergyEngine
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class LedgerApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        JournalRuntime.start(this)
    }
}

internal object JournalRuntime {
    private val changed = Channel<Unit>(Channel.CONFLATED)
    private val refreshLock = Mutex()
    private val badgesDirty = java.util.concurrent.atomic.AtomicBoolean(true)
    private var lastBadgeDate: LocalDate? = null

    fun start(app: Application) {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching { ContextCompat.registerReceiver(app, UnlockReceiver(), filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
        collectionScope.launch {
            val ledger = Ledger(LedgerDatabase.open(app))
            NoticeCenter(app).channels()
            JournalSchedule.periodic(app)
            ledger.initialize()
            ledger.db.invalidationTracker.addObserver(object : InvalidationTracker.Observer(
                "daily_states", "energy_logs", "companion_profile", "daily_archives", "rest_session"
            ) {
                override fun onInvalidated(tables: Set<String>) {
                    if (tables.any { it == "daily_states" || it == "energy_logs" || it == "daily_archives" })
                        badgesDirty.set(true)
                    if ("daily_states" in tables || "companion_profile" in tables) runCatching { WidgetRenderer.broadcast(app) }
                    changed.trySend(Unit)
                }
            })
            launch {
                for (signal in changed) {
                    delay(180)
                    try { refresh(app, ledger, ReminderStore(app).values.first(), scanUsage = false) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { CollectionDiagnostics.record(e, "刷新精力卡片") }
                }
            }
            launch {
                ledger.db.journal().watchRest().distinctUntilChangedBy { it?.token }.collect { session ->
                    JournalSchedule.timer(app, session, restore = true)
                    if (session == null) app.stopService(Intent(app, RestAudioService::class.java))
                }
            }
            combine(ReminderStore(app).values, ledger.dao.observeProfile()
                .map { it?.dayCutoffMinutes ?: 240 }.distinctUntilChanged()) { prefs, cutoff -> prefs to cutoff }
                .collect { (prefs, cutoff) ->
                    NoticeCenter(app).stopDisabled(prefs)
                    if (Scene.SCREEN !in prefs.enabled) JournalSchedule.screen(app, null)
                    JournalSchedule.schedule(app, cutoff, prefs)
                    changed.trySend(Unit)
                }
        }
    }

    fun changed() { changed.trySend(Unit) }

    fun dataReplaced(app: Context) {
        PresenceJournal.clear(app)
        // Prompt dates, one-tap actions and temporary echo state belong to the old ledger.
        app.deliveryState().edit().clear().apply()
        val center = NoticeCenter(app)
        Scene.entries.forEach(center::cancel)
        JournalSchedule.screen(app, null)
        JournalSchedule.check(app)
        badgesDirty.set(true)
        changed()
    }

    suspend fun refresh(app: Context, ledger: Ledger, p: ReminderPrefs, scanUsage: Boolean,
                        unlocked: AwaySpan? = null) = refreshLock.withLock {
        val now = System.currentTimeMillis()
        val local = now.localTime()
        val day = ledger.todayState(local)
        val date = day.logicalDate
        val today = LocalDate.parse(date)
        val ratio = day.predictedEndEnergy / day.maxEnergy
        val person = ledger.dao.companionProfile() ?: CompanionProfile()
        val center = NoticeCenter(app)
        center.channels()
        center.capsule(p, day, person,ledger.db.journal().rest())
        val logs = ledger.dao.logsForDay(date)
        WidgetRenderer.update(app, ledger, day, p)
        if (badgesDirty.getAndSet(false) || lastBadgeDate != today) {
            ledger.checkBadges(today, now)
            lastBadgeDate = today
        }
        if (!app.noticePermission()) {
            if (scanUsage) JournalSchedule.screen(app, null)
            return@withLock
        }
        val cutoff = ledger.dao.profile()?.dayCutoffMinutes ?: 240
        val minute = local.minuteOfDay()
        val dayStart = today.atMinute(cutoff).epoch()
        val daytime = minute in 360..1319
        val active = app.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true
        val balance = "精力 ${day.predictedEndEnergy.roundToInt()}/${day.maxEnergy.roundToInt()}"
        val state = app.deliveryState()
        val collector = UsageCollector(app)
        val scan = scanUsage && active && collector.granted()
        val events = if (scan && (Scene.SCREEN in p.enabled || Scene.RETURN in p.enabled ||
                Scene.MORNING in p.enabled && p.onUnlock))
            runCatching { collector.readEvents(maxOf(dayStart, now - 8 * 3_600_000L), now) }.getOrDefault(emptyList())
            else emptyList()
        val span = unlocked ?: recentUnlock(events, now)
        // After process death an unlocked, interactive device is a fallback for a missed USER_PRESENT.
        if (active && (span != null && span.end >= dayStart || scanUsage) && state.getString("unlocked",null) != date)
            state.edit().putString("unlocked", date).apply()

        suspend fun send(scene: Scene, event: String, facts: String, away: AwaySpan? = null) =
            center.send(scene, event, date, p, person, day, facts, away)

        val morningTime = onLogicalDay(today, p.morning, cutoff)
        val ready = if (p.onUnlock) active && state.getString("unlocked", null) == date &&
            local < today.atTime(14, 0)
        else local >= morningTime && local < morningTime.plusHours(3)
        if (ready && Scene.MORNING in p.enabled && state.getString("event_${Scene.MORNING}", null) != date) {
            val sleep = day.sleepDurationMin?.let { "昨晚睡眠 ${it / 60}时${it % 60}分" } ?: "昨晚睡眠待补"
            val hasReport = ledger.db.journal().archive(today.minusDays(1).toString()) != null
            val facts = "$sleep，今日上限 ${day.maxEnergy.roundToInt()}。" + if (hasReport) "点开看昨晚复盘。" else ""
            center.send(Scene.MORNING, date, date, p, person, day, facts, morningReport = hasReport)
        }
        if (Scene.DAILY in p.enabled) {
            val current = ledger.db.journal().archive(date)
            if (current != null && current.origin !in setOf("demo", "legacy") && current.createdAt >= dayStart) {
                send(Scene.DAILY, date, "${current.snapshot().count} 笔活动 · 点此查看当日复盘。")
            } else if (local < today.atTime(14,0) && Scene.MORNING !in p.enabled) {
                // A report completed in quiet hours remains reachable even with morning broadcasts off.
                val yesterday = today.minusDays(1).toString()
                val closed = ledger.db.journal().archive(yesterday)
                if (closed?.origin in listOf("close", "bedtime"))
                    center.send(Scene.DAILY,yesterday,yesterday,p,person,day,"昨晚复盘已入档，点此查看。", logicalToday = date)
            }
        }
        if (local.dayOfWeek == DayOfWeek.SUNDAY && minute >= 21 * 60 && Scene.WEEKLY in p.enabled &&
            state.getString("event_${Scene.WEEKLY}", null) != date) {
            val start = today.minusDays(6).toString()
            val days = ledger.dao.daysBetween(start, date)
            val message = if (days.isEmpty()) "本周没有记录。点此回顾本周。"
                else "本周累计消耗 ${compact(days.sumOf { it.totalDrain })}，恢复 ${compact(days.sumOf { it.totalRestore })}。"
            send(Scene.WEEKLY, date, message)
        }

        val severity = lowScene(ratio)
        if (severity != null) {
            center.cancel(if (severity == Scene.CRITICAL) Scene.LOW else Scene.CRITICAL)
            val threshold = if (severity == Scene.CRITICAL) .15 else .30
            val crossing = logs.lastOrNull { it.energyBefore / day.maxEnergy >= threshold &&
                it.energyAfter / day.maxEnergy < threshold }
            // A recovery from critical to low is not a new downward crossing.
            if (crossing != null && (severity != Scene.LOW ||
                    logs.none { it.startedAt >= crossing.startedAt && it.energyAfter < day.maxEnergy * .15 })) {
                send(severity, "$date/${crossing.id}", "$balance，点此开始回血。")
            }
        } else {
            center.cancel(Scene.LOW)
            center.cancel(Scene.CRITICAL)
        }

        if (active && bedtimeActive(local, p)) {
            val night = if (local.hour < 6 && p.bedtime >= 18 * 60) local.toLocalDate().minusDays(1)
                else local.toLocalDate()
            send(Scene.NIGHT, night.toString(), "点「马上去睡」后，今晚不再打扰。")
        }
        if (active && daytime && span != null && span.minutes in p.awayMinutes..720 &&
            span.start >= dayStart && span.start.localTime().hour >= 6 &&
            logs.none { it.startedAt < span.end && it.endedAt > span.start }) {
            if (send(Scene.RETURN, span.end.toString(), "离屏 ${span.minutes} 分钟。点选入账，划走忽略。", span))
                return@withLock
        }
        if (active && daytime && now - state.getLong("last_${Scene.RETURN}",0) >= p.cooldown * 60_000L) {
            val end = maxOf(dayStart, logs.maxOfOrNull { it.endedAt } ?: dayStart)
            if (now - end >= p.gapHours * 3_600_000L)
                send(Scene.GAP, "$date/$end", "已有 ${(now - end) / 3_600_000} 小时没有记活动了。")
        }
        if (scanUsage && Scene.SCREEN in p.enabled) {
            val currentApp = activeScreenSession(events, now)
            val target = currentApp?.takeIf { it.pkg.isNotEmpty() && it.pkg != app.packageName }?.let { session ->
                val rule = ledger.dao.rule(session.pkg) ?: AppRuleDefaults(ledger.dao.activities())
                    .suggest(session.pkg,AppCatalog(app).describe(session.pkg))
                screenDeadline(session.at,rule,p)
            }
            JournalSchedule.screen(app,target?.takeIf { it > now })
            if (currentApp != null && target != null && now >= target) {
                send(Scene.SCREEN, currentApp.at.toString(),
                    "已连续使用 ${(now - currentApp.at) / 60_000} 分钟，注意刷机消耗。")
            }
        }
    }
}

private class UnlockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val state = app.deliveryState()
        val now = System.currentTimeMillis()
        if (intent.action == Intent.ACTION_SCREEN_OFF) {
            if (!state.contains("off")) state.edit().putLong("off", now).apply()
            JournalSchedule.screen(app,null)
            return
        }
        if (intent.action != Intent.ACTION_USER_PRESENT) return
        val off = state.getLong("off", now)
        state.edit().remove("off").apply()
        val result = goAsync()
        collectionScope.launch {
            try {
                val ledger = Ledger(LedgerDatabase.open(app))
                val p = ReminderStore(app).values.first()
                if (p.onUnlock && state.getString("event_${Scene.MORNING}", null) != ledger.todayState().logicalDate)
                    withTimeoutOrNull(3200) { safelyRead { HealthRuntime.sync(app, ledger, background = true) } }
                if (p.onUnlock && state.getString("event_${Scene.MORNING}", null) != ledger.todayState().logicalDate)
                    withTimeoutOrNull(4000) {
                        try { UsageCollector(app).syncReport() } catch (_: OperationFailure) { }
                    }
                JournalRuntime.refresh(app, ledger, p, scanUsage = false, unlocked = AwaySpan(off, now))
            } finally { result.finish() }
        }
    }
}
