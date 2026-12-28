package com.energy.ledger.data

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.*
import com.energy.ledger.domain.EnergyEngine
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun Context.exactAccess() = Build.VERSION.SDK_INT < 31 ||
    runCatching { getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true }.getOrDefault(false)

/** Recompute from local wall time after each alarm, DST change, reboot or settings edit. */
internal fun nextPulse(now: LocalDateTime, cutoff: Int, p: ReminderPrefs): LocalDateTime {
    val choices = mutableListOf(nextClock(now, cutoff))
    if (p.autoSummary) choices += nextClock(now, p.summaryAt)
    if (Scene.MORNING in p.enabled) {
        if (!p.onUnlock) choices += nextClock(now, p.morning)
        else if (p.quiet) choices += nextClock(now, p.quietEnd)
    }
    if (Scene.NIGHT in p.enabled) choices += nextClock(now, p.bedtime)
    if (Scene.WEEKLY in p.enabled) {
        var sunday = nextClock(now, 21 * 60)
        while (sunday.dayOfWeek != DayOfWeek.SUNDAY) sunday = sunday.plusDays(1)
        choices += sunday
    }
    return choices.min()
}

internal object JournalSchedule {
    private const val PERIODIC = "ledger.journal.periodic"
    private const val IMMEDIATE = "ledger.journal.check"
    private const val TIMER = "ledger.journal.timer"
    private const val PULSE_ID = 430
    private const val TIMER_ID = 431
    private const val SCREEN_ID = 432

    fun periodic(app: Context) {
        val work = PeriodicWorkRequestBuilder<JournalWorker>(15, TimeUnit.MINUTES)
            .setInitialDelay(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(app).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, work)
    }

    fun check(app: Context, urgent: Boolean = false) {
        val builder = OneTimeWorkRequestBuilder<JournalWorker>()
        if (urgent) builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        WorkManager.getInstance(app).enqueueUniqueWork(IMMEDIATE, ExistingWorkPolicy.KEEP, builder.build())
    }

    fun schedule(app: Context, cutoff: Int, prefs: ReminderPrefs) {
        alarm(app, PULSE_ID, nextPulse(LocalDateTime.now(), cutoff, prefs).epoch())
    }

    // A session discovered between periodic checks gets one targeted recheck, never a polling service.
    fun screen(app: Context, at: Long?) = alarm(app, SCREEN_ID, at)

    fun timer(app: Context, session: RestSession?, restore: Boolean = false) {
        alarm(app, TIMER_ID, session?.endsAt)
        val work = WorkManager.getInstance(app)
        if (session == null) {
            work.cancelUniqueWork(TIMER)
            return
        }
        val policy = if (restore) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE
        work.enqueueUniqueWork(TIMER, policy, OneTimeWorkRequestBuilder<RestWorker>()
            .setInitialDelay((session.endsAt - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .build())
    }

    @SuppressLint("ScheduleExactAlarm")
    private fun alarm(app: Context, code: Int, at: Long?) {
        val manager = app.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(app, JournalAlarmReceiver::class.java).setAction(if (code == TIMER_ID) TIMER else IMMEDIATE)
        val pending = PendingIntent.getBroadcast(app, code, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (at == null) {
            manager.cancel(pending)
            return
        }
        // Revocation can race the access check. Both paths retain the WorkManager safety net.
        if (app.exactAccess() && runCatching {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            }.isSuccess) return
        runCatching { manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending) }
    }

    fun dispatch(app: Context, action: String?) {
        if (action == TIMER) {
            WorkManager.getInstance(app).enqueue(OneTimeWorkRequestBuilder<RestWorker>().build())
        } else {
            periodic(app)
            check(app, urgent = Build.VERSION.SDK_INT >= 31)
        }
    }
}

class JournalAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) =
        JournalSchedule.dispatch(context.applicationContext, intent.action)
}

private val closeLock = Mutex()

class JournalWorker(app: Context, params: WorkerParameters) : CoroutineWorker(app, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        return try {
            val ledger = Ledger(LedgerDatabase.open(app))
            ledger.initialize()
            val prefs = ReminderStore(app).values.first()
            val profile = requireNotNull(ledger.dao.profile())
            val cutoff = profile.dayCutoffMinutes
            JournalSchedule.schedule(app, cutoff, prefs)
            ledger.finishRestIfDue(app)
            safelyRead { HealthRuntime.sync(app, ledger, background = true) }
            val collector = UsageCollector(app)
            try { collector.syncReport() } catch (e: CancellationException) { throw e }
            catch (e: Exception) { CollectionDiagnostics.record(e) }
            val more = closeLock.withLock {
                runSummaries(app, ledger, profile, prefs, collector, LocalDateTime.now())
            }
            JournalRuntime.refresh(app, ledger, prefs, scanUsage = true)
            if (more) Result.retry() else Result.success()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (runAttemptCount < 3) Result.retry() else Result.failure() }
    }
}

internal suspend fun runSummaries(app: Context, ledger: Ledger, profile: Profile, p: ReminderPrefs,
                                  collector: UsageCollector, now: LocalDateTime,
                                  load: suspend () -> ApiConfig = { AiConfigRepository(app).config() }): Boolean {
    val state = app.deliveryState()
    val cutoff = profile.dayCutoffMinutes
    val today = EnergyEngine.logicalDate(now, cutoff)
    val yesterday = today.minusDays(1)
    if (!p.autoSummary) {
        state.edit().putString("last_closed", yesterday.toString()).remove("bedtime_done").apply()
        return false
    }
    val last = state.getString("last_closed", null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        ?.takeIf { it < today }
    val pending = pendingDays(last, today, LocalDate.parse(profile.onboardingStartDate))
    for (day in pending) {
        if (day == yesterday) {
            try { collector.collectClosingDay(ledger, day, cutoff) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { CollectionDiagnostics.record(e) }
        }
        // A long shutdown must not cause an unbounded burst of paid requests on the next launch.
        ledger.autoSummary(day, true) { if (day == yesterday) load() else ApiConfig() }
        state.edit().putString("last_closed", day.toString()).apply()
    }
    if (last == null && pending.isEmpty()) state.edit().putString("last_closed", yesterday.toString()).apply()
    if (summaryDue(now, cutoff, p.summaryAt) && state.getString("bedtime_done", null) != today.toString()) {
        ledger.autoSummary(today, false, load)
        state.edit().putString("bedtime_done", today.toString()).apply()
    }
    return pending.lastOrNull()?.let { it < yesterday } ?: false
}

internal suspend fun Ledger.todayState(now: LocalDateTime = LocalDateTime.now()): DailyState {
    val date = EnergyEngine.logicalDate(now, dao.profile()?.dayCutoffMinutes ?: 240).toString()
    return dao.day(date) ?: DailyState(date)
}
