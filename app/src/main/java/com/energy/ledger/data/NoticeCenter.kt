package com.energy.ledger.data

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import com.energy.ledger.MainActivity
import com.energy.ledger.QuickActivity
import com.energy.ledger.R
import java.time.LocalDate
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val REPLY_KEY = "ledger.reply.text"
internal const val OPEN_PAGE = "ledger.open.page"
internal const val OPEN_DAY = "ledger.open.day"
private const val TEST_ID = 290
private val noticeLock = Mutex()

internal fun Context.deliveryState() = getSharedPreferences("journal_delivery", Context.MODE_PRIVATE)
internal fun Context.noticePermission(): Boolean = (Build.VERSION.SDK_INT < 33 ||
    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
    getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true

internal fun Context.mainIntent(page: String = "home", day: String? = null) =
    Intent(this, MainActivity::class.java).putExtra(OPEN_PAGE, page).putExtra(OPEN_DAY, day)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

internal fun Context.quickIntent(page: String, text: String? = null) =
    Intent(this, QuickActivity::class.java).putExtra(OPEN_PAGE, page).putExtra(REPLY_KEY, text)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)

internal class NoticeCenter(private val app: Context) {
    private val state = app.deliveryState()
    private val manager = checkNotNull(app.getSystemService(NotificationManager::class.java))

    fun channels() {
        manager.createNotificationChannels(Scene.entries.map { s ->
            val silent = s == Scene.CAPSULE
            NotificationChannel(s.channel, s.label, if (silent) NotificationManager.IMPORTANCE_LOW
                else NotificationManager.IMPORTANCE_DEFAULT).apply {
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                if (silent) { setSound(null, null); enableVibration(false); setShowBadge(false) }
            }
        } + NotificationChannel("ledger_test", "通知体检", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun open(intent: Intent, code: Int): PendingIntent = PendingIntent.getActivity(app, code, intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun action(s: Scene, type: String, token: String, span: AwaySpan? = null): PendingIntent {
        val uri = Uri.Builder().scheme("ledger").authority("notice").appendPath(s.name).appendPath(type)
            .appendPath(token).appendPath((span?.start ?: 0).toString()).appendPath((span?.end ?: 0).toString()).build()
        val target = Intent(app, NoticeActionReceiver::class.java).setAction("com.energy.ledger.NOTICE").setData(uri)
        val mutable = type == "reply"
        val flags = if (!mutable) PendingIntent.FLAG_IMMUTABLE else if (Build.VERSION.SDK_INT >= 31)
            PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(app, s.id, target, PendingIntent.FLAG_UPDATE_CURRENT or flags)
    }

    private fun button(title: String, pending: PendingIntent, reply: Boolean = false): Notification.Action {
        val builder = Notification.Action.Builder(Icon.createWithResource(app, R.drawable.ic_energy_notice), title, pending)
        if (Build.VERSION.SDK_INT >= 31) builder.setAuthenticationRequired(true)
        if (reply) builder.addRemoteInput(RemoteInput.Builder(REPLY_KEY).setLabel("写代码 1h，散步 20 分钟")
            .setAllowFreeFormInput(true).build()).setAllowGeneratedReplies(false)
        return builder.build()
    }

    private fun base(channel: String, title: String, message: String, intent: PendingIntent) =
        Notification.Builder(app, channel).setSmallIcon(R.drawable.ic_energy_notice).setColor(0xFFFB7299.toInt())
            .setContentTitle(title).setContentText(message).setStyle(Notification.BigTextStyle().bigText(message))
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(intent).setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)

    internal fun build(s: Scene, title: String, message: String, date: String, span: AwaySpan? = null,
                       day: DailyState? = null, token: String = UUID.randomUUID().toString(),
                       retryText: String? = null, rest: RestSession? = null,
                       morningReport: Boolean = true, workoutToken: String? = null): Notification {
        val destination = when (s) {
            Scene.MORNING -> if (morningReport) app.mainIntent("day", LocalDate.parse(date).minusDays(1).toString())
                else app.mainIntent()
            Scene.DAILY -> app.mainIntent("day", date)
            Scene.WEEKLY -> app.mainIntent("week", date)
            Scene.HEALTH -> app.mainIntent("health")
            Scene.RETURN, Scene.GAP -> app.quickIntent("sentence")
            Scene.CAPSULE -> if (rest != null) app.quickIntent("rest") else app.mainIntent()
            Scene.CRITICAL, Scene.LOW -> app.quickIntent("rest")
            else -> app.mainIntent()
        }
        val target = if (retryText != null) app.quickIntent("sentence", retryText) else destination
        val builder = base(s.channel, title, message, open(target, s.id))
        when (s) {
            Scene.RETURN -> {
                builder.addAction(button("学习", action(s, "study", token, span)))
                    .addAction(button("休息", action(s, "nap", token, span)))
                    .setDeleteIntent(action(s, "ignore", token)).setTimeoutAfter(90 * 60_000L)
            }
            Scene.GAP -> builder.addAction(button("忽略", action(s, "ignore", token))).setTimeoutAfter(2 * 3_600_000L)
            Scene.NIGHT -> builder.addAction(button("马上去睡", action(s, "sleep", token))).setTimeoutAfter(3_600_000L)
            Scene.HEALTH -> if (workoutToken != null) {
                builder.addAction(button("确认入账", action(s, "book", workoutToken)))
                    .addAction(button("忽略", action(s, "skip", workoutToken))).setTimeoutAfter(2 * 3_600_000L)
            }
            Scene.CAPSULE -> {
                val value = requireNotNull(day)
                builder.setOngoing(true).setAutoCancel(false).setOnlyAlertOnce(true).setShowWhen(false)
                    .setProgress(100, (value.predictedEndEnergy * 100 / value.maxEnergy).roundToInt(), false)
                    .addAction(button("记一笔", open(app.quickIntent("quick"), 320)))
                if (rest != null) builder.setWhen(rest.endsAt).setShowWhen(true)
                    .setUsesChronometer(true).setChronometerCountDown(true)
            }
            Scene.MORNING -> if (morningReport) builder.addAction(button("昨晚复盘", open(destination, s.id)))
            Scene.LOW, Scene.CRITICAL -> builder.addAction(button("开始回血", open(destination, s.id)))
            else -> Unit
        }
        if (s == Scene.RETURN || s == Scene.GAP || s == Scene.CAPSULE)
            builder.addAction(button("一句话补录", action(s, "reply", token), reply = true))
        return builder.build()
    }

    @SuppressLint("MissingPermission")
    private fun post(id: Int, notification: Notification): Boolean {
        if (!app.noticePermission() ||
            manager.getNotificationChannel(notification.channelId)?.importance == NotificationManager.IMPORTANCE_NONE)
            return false
        return runCatching { manager.notify(id, notification) }.isSuccess
    }

    suspend fun send(s: Scene, event: String, date: String, prefs: ReminderPrefs, person: CompanionProfile,
                     day: DailyState, facts: String, span: AwaySpan? = null,
                     logicalToday: String = date, morningReport: Boolean = true,
                     workoutToken: String? = null): Boolean = noticeLock.withLock {
        if (s !in prefs.enabled || !app.noticePermission()) return@withLock false
        val now = System.currentTimeMillis()
        val sameDay = state.getString("date", null) == logicalToday
        val count = if (sameDay) state.getInt("count", 0) else 0
        val h = NoticeHistory(state.getLong("last_$s", 0), state.getString("event_$s", null), count,
            state.getLong("mute", 0))
        if (!canNotify(s, prefs, h, event, now)) return@withLock false
        val line = person.voice(prefs, day.predictedEndEnergy / day.maxEnergy, s)
        val title = person.name.take(18) + " · " + s.label
        val message = if (prefs.noRoast) facts else "$line $facts"
        if (!post(s.id, build(s, title, message, date, span, day, morningReport = morningReport,
                workoutToken = workoutToken))) return@withLock false
        state.edit().putString("date", logicalToday).putInt("count", count + 1)
            .putLong("last_$s", now).putString("event_$s", event).apply()
        true
    }

    fun capsule(p: ReminderPrefs, day: DailyState, person: CompanionProfile, timer: RestSession?) {
        val s = Scene.CAPSULE
        if (s !in p.enabled || !app.noticePermission()) {
            manager.cancel(s.id)
            return
        }
        if (state.getLong("echo_until", 0) > System.currentTimeMillis()) return
        val label = "精力 ${day.predictedEndEnergy.roundToInt()}/${day.maxEnergy.roundToInt()}"
        val comment = person.voice(p, day.predictedEndEnergy / day.maxEnergy, s)
        val rest = timer?.takeIf { it.endsAt > System.currentTimeMillis() }
        val title = if (rest != null) "$label  ·  正在回血" else "$label  ·  ${person.name.take(16)}"
        post(s.id, build(s, title, if (rest != null) "轻触查看计时  ·  $comment" else comment,
            day.logicalDate, day = day, rest = rest))
    }

    fun stopDisabled(prefs: ReminderPrefs) {
        Scene.entries.filterNot { it in prefs.enabled }.forEach { manager.cancel(it.id) }
    }

    fun test(): Boolean {
        channels()
        return post(TEST_ID, base("ledger_test", "精力账本 · 通知体检", "通知已送达。点这里试试快捷记一笔。",
            open(app.quickIntent("quick"), TEST_ID)).build())
    }

    fun cancel(scene: Scene) = manager.cancel(scene.id)

    fun result(s: Scene, message: String, retry: String?, day: DailyState) {
        val notification = if (s == Scene.HEALTH) {
            base(s.channel, "运动记录", message, open(app.mainIntent("health"), s.id + 600))
                .setOnlyAlertOnce(true).setTimeoutAfter(60_000L).build()
        } else if (s == Scene.CAPSULE) {
            val timeout = if (retry == null) 15_000L else 90_000L
            state.edit().putLong("echo_until", System.currentTimeMillis() + timeout).apply()
            collectionScope.launch {
                delay(timeout + 100)
                JournalRuntime.changed()
            }
            build(s, if (retry == null) "已入账" else "未入账 · 点此修改", message, day.logicalDate,
                day = day, retryText = retry)
        } else {
            val destination = if (retry == null) app.mainIntent() else app.quickIntent("sentence", retry)
            base(s.channel, if (retry == null) "补录成功" else "未入账 · 点此修改", message,
                open(destination, s.id + 600)).setOnlyAlertOnce(true).setTimeoutAfter(90_000L).build()
        }
        post(s.id, notification)
    }
}

internal fun remoteText(intent: Intent): String? =
    RemoteInput.getResultsFromIntent(intent)?.getCharSequence(REPLY_KEY)?.take(501)?.toString()

class NoticeActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        collectionScope.launch(Dispatchers.IO) {
            try {
                handleNoticeAction(app, intent, Ledger(LedgerDatabase.open(app)), ReminderStore(app).values.first())
            } finally { pending.finish() }
        }
    }
}

internal suspend fun handleNoticeAction(app: Context, intent: Intent, ledger: Ledger,
                                        preferences: ReminderPrefs, now: Long = System.currentTimeMillis()) {
    val uri = intent.data ?: return
    val parts = uri.pathSegments
    if (uri.scheme != "ledger" || uri.authority != "notice" || parts.size != 5 ||
        intent.action != "com.energy.ledger.NOTICE") return
    val scene = Scene.entries.find { it.name == parts[0] } ?: return
    val type = parts[1]
    val token = parts[2]
    if (scene == Scene.HEALTH) {
        if (type !in setOf("book", "skip") || !token.matches(Regex("[a-f0-9]{64}"))) return
        val prefs = HealthStore(app).prefs.first()
        val center = NoticeCenter(app)
        if (scene !in preferences.enabled || !prefs.connect || Metric.EXERCISE !in prefs.metrics ||
            prefs.exercise != ExerciseMode.ASK) {
            center.cancel(scene)
            return
        }
        val message = safelyRead { ledger.resolveWorkout(token, type == "book", now, prefs.days) }
            ?: "暂时无法保存，点此核对"
        val day = ledger.todayState(now.localTime())
        if (type == "skip") center.cancel(scene) else center.result(scene, message, null, day)
        WidgetRenderer.update(app, ledger, day, preferences)
        return
    }
    if (runCatching { UUID.fromString(token).toString() }.getOrNull() != token) return
    val center = NoticeCenter(app)
    val input = if (type == "reply") remoteText(intent).orEmpty() else ""
    if (type == "ignore" || scene !in preferences.enabled ||
        scene != Scene.CAPSULE && input.trim() == "忽略") {
        center.cancel(scene)
        return
    }
    if (type == "sleep" && scene == Scene.NIGHT) {
        app.deliveryState().edit().putLong("mute", nextMorning(now.localTime(), preferences).epoch()).apply()
        center.cancel(scene)
        return
    }
    var error = false
    val receipt = try {
        when {
            type == "reply" && scene in listOf(Scene.RETURN, Scene.GAP, Scene.CAPSULE) ->
                ledger.reply(token, input, now)
            scene == Scene.RETURN && type in listOf("study", "nap") -> {
                val span = AwaySpan(parts[3].toLong(), parts[4].toLong())
                require(now - span.end in 0..(2 * 3_600_000L)) { "这条离屏提示已过期" }
                ledger.fastPost(token, now) { catalog, _ ->
                    require(!ledger.db.journal().occupied(span.start, span.end)) { "这段时间已有记录，点此核对或补充。" }
                    quickAway(type, catalog, span)
                }
            }
            else -> return
        }
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) {
        error = true
        if (e is IllegalArgumentException) e.message?.take(90) ?: "请检查活动和时长"
        else "保存失败，点此重试"
    }
    val today = ledger.todayState(now.localTime())
    center.result(scene, receipt, if (error) input.take(500) else null, today)
    if (!error) WidgetRenderer.update(app, ledger, today, preferences)
}
