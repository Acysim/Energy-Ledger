package com.energy.ledger.data

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.view.View
import android.view.View.MeasureSpec
import org.robolectric.Shadows.shadowOf
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.util.concurrent.TimeUnit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.graphics.Bitmap
import android.widget.FrameLayout
import androidx.room.Room
import com.energy.ledger.domain.EnergyEngine
import java.io.File
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class JournalHostTest {
    private lateinit var context: Context
    private lateinit var ledger: Ledger
    private val date = EnergyEngine.logicalDate(LocalDateTime.now())
    private val now = date.atTime(15,30).epoch()

    @Before fun before() {
        context = RuntimeEnvironment.getApplication()
        ledger = Ledger(Room.inMemoryDatabaseBuilder(context,LedgerDatabase::class.java).allowMainThreadQueries().build())
        runBlocking { ledger.initialize() }
    }

    @After fun after() { ledger.db.close() }

    @Test fun remoteInputFromAllThreeChannelsCommitsOnceAndReportsActualBalance() = runBlocking {
        val center = NoticeCenter(context)
        center.channels()
        val today = DailyState(date.toString())
        for (scene in listOf(Scene.RETURN,Scene.GAP,Scene.CAPSULE)) {
            val notice = center.build(scene,"场景","文字",date.toString(),AwaySpan(now-3_600_000,now),today)
            val action = notice.actions.single { it.remoteInputs?.size == 1 }
            val input = action.remoteInputs.single()
            assertEquals(REPLY_KEY,input.resultKey)
            assertFalse(action.actionIntent.isImmutable)
            val intent = Intent()
            RemoteInput.addResultsToIntent(arrayOf(input),intent,Bundle().apply { putCharSequence(REPLY_KEY,"写代码 1h") })
            assertEquals("写代码 1h",remoteText(intent))
            val token = UUID.randomUUID().toString()
            val first = ledger.reply(token,requireNotNull(remoteText(intent)),now)
            assertTrue(first.contains("当前"))
            assertEquals(first,ledger.reply(token,"学习 90 分钟",now))
        }
        assertEquals(3,ledger.dao.logs().size)
        assertEquals(3,ledger.dao.batches().size)
        assertTrue(ledger.dao.logs().all { it.durationMin == 60 && it.logicalDate == date.toString() })
        assertTrue(runCatching { ledger.reply("unknown","写代码 1h，？？？",now) }.isFailure)
        assertEquals(3,ledger.dao.logs().size)
    }

    @Test @Config(sdk = [26, 34])
    fun deliveredRepliesUseOriginalPendingIntentAndEchoOnSameChannel() = runBlocking {
        if (Build.VERSION.SDK_INT >= 33)
            shadowOf(context as Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val center = NoticeCenter(context)
        center.channels()
        val manager = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val prefs = ReminderPrefs(enabled = Scene.entries.toSet())
        val day = DailyState(date.toString())
        for (scene in listOf(Scene.RETURN, Scene.GAP, Scene.CAPSULE)) {
            assertNotNull(manager.getNotificationChannel(scene.channel))
            val notice = center.build(scene,"补录","离屏",day.logicalDate,AwaySpan(now-3_600_000,now),day)
            val action = notice.actions.single { !it.remoteInputs.isNullOrEmpty() }
            val intent = Intent(shadowOf(action.actionIntent).savedIntent)
            assertEquals(NoticeActionReceiver::class.java.name, intent.component?.className)
            fun reply(text: String) = RemoteInput.addResultsToIntent(action.remoteInputs, intent,
                Bundle().apply { putCharSequence(REPLY_KEY, text) })
            reply("？？？")
            handleNoticeAction(context, intent, ledger, prefs, now)
            fun posted() = manager.activeNotifications.single { it.id == scene.id }.notification
            assertTrue(posted().extras.getString(Notification.EXTRA_TITLE).orEmpty().contains("未入账"))
            reply("写代码 1h")
            repeat(2) { handleNoticeAction(context,intent,ledger,prefs,now) }
            val echo = posted()
            assertEquals(scene.channel,echo.channelId)
            assertTrue(echo.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("当前"))
            if (scene == Scene.CAPSULE) {
                assertEquals(100,echo.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
                assertEquals(2,echo.actions.size)
            }
        }
        assertEquals(3,ledger.dao.logs().size)
        val sleep = center.build(Scene.NIGHT,"催睡","文字",day.logicalDate).actions.single()
        handleNoticeAction(context,shadowOf(sleep.actionIntent).savedIntent,ledger,prefs,now)
        assertTrue(context.deliveryState().getLong("mute",0) > now)
    }

    @Test @Config(sdk = [26, 34])
    fun workoutActionsConfirmOrDismissTheExactSlotAndNeverDoublePost() = runBlocking {
        if (Build.VERSION.SDK_INT >= 33)
            shadowOf(context as Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val prefs = ReminderPrefs()
        val store = HealthStore(context)
        val p = HealthPrefs(connect = true)
        store.update { p }
        val center = NoticeCenter(context)
        center.channels()
        val moves = listOf(Workout("one",now-6_000_000,now-4_000_000,"步行"),
            Workout("two",now-1_900_000,now-30_000,"骑行"))
        try {
            ledger.applyHealth(HealthWindow(now,240,7), p, HealthBatch(setOf(Metric.EXERCISE), exercises=moves))
            for ((index, row) in ledger.db.health().receipts().withIndex()) {
                val notice = center.build(Scene.HEALTH, "运动", "确认", date.toString(), workoutToken=row.token())
                assertEquals("health", shadowOf(notice.contentIntent).savedIntent.getStringExtra(OPEN_PAGE))
                assertEquals(listOf("确认入账","忽略"), notice.actions.map { it.title.toString() })
                val intent = shadowOf(notice.actions[index].actionIntent).savedIntent
                assertEquals(NoticeActionReceiver::class.java.name, intent.component?.className)
                repeat(2) { handleNoticeAction(context, intent, ledger, prefs, now) }
            }
            assertEquals(listOf("booked","ignored"),ledger.db.health().receipts().map { it.state })
            assertEquals(HEALTH_EXERCISE,ledger.dao.logs().single().source)
            assertEquals(33,ledger.dao.logs().single().durationMin)
            assertEquals("restore", ledger.dao.logs().single().polarity)
        } finally { store.update { HealthPrefs() } }
    }

    @Test fun closingWorkflowSealsWithoutRebillingAndCapturesLateVisits() = runBlocking {
        val p = ReminderPrefs()
        val profile = requireNotNull(ledger.dao.profile()).copy(onboardingStartDate = date.toString())
        val collector = UsageCollector(context)
        val state = context.deliveryState()
        state.edit().clear().commit()
        var loads = 0
        suspend fun pulse(t: LocalDateTime) {
            assertFalse(runSummaries(context, ledger, profile, p, collector, t) {
                loads++
                ApiConfig()
            })
        }
        ledger.reply("day", "写代码 1h", now)
        pulse(date.atTime(22, 59))
        val journal = ledger.db.journal()
        assertTrue(journal.archives().isEmpty())
        pulse(date.atTime(23, 0))
        val draft = journal.archives().single()
        assertEquals("bedtime", draft.origin)
        assertNull(draft.sealedAt)
        assertEquals(1, loads)
        ledger.dao.replaceVisits(date.toString(), listOf(ScreenVisit(date.toString(),
            "short", now + 60000, now + 240000, "short")))
        pulse(date.plusDays(1).atTime(3, 59))
        repeat(2) { pulse(date.plusDays(1).atTime(4, 0)) }
        val sealed = journal.archives().single()
        assertEquals(draft.reportId, sealed.reportId)
        assertEquals(draft.createdAt, sealed.createdAt)
        assertEquals(draft.bodyJson, sealed.bodyJson)
        assertNotNull(sealed.sealedAt)
        assertEquals(3, sealed.snapshot().screenMinutes)
        assertEquals(date.toString(), state.getString("last_closed", null))
        assertEquals(1, loads)
    }

    @Test fun aLateEntryReplacesTheBedtimeEditionEvenWhenCredentialsAreUnavailable() = runBlocking {
        val profile = requireNotNull(ledger.dao.profile()).copy(onboardingStartDate = date.toString())
        context.deliveryState().edit().clear().commit()
        suspend fun pulse(t: LocalDateTime) {
            runSummaries(context,ledger,profile,ReminderPrefs(),UsageCollector(context),t) {
                throw java.io.IOException("No credentials")
            }
        }
        ledger.reply("first", "学习 40 分钟", now)
        pulse(date.atTime(23, 0))
        val first = ledger.db.journal().archives().single()
        ledger.reply("last", "走路 10 分钟", date.plusDays(1).atTime(1, 0).epoch())
        pulse(date.plusDays(1).atTime(4, 0))
        val closed = ledger.db.journal().archives().single()
        assertNotEquals(first.reportId, closed.reportId)
        assertEquals(2, closed.snapshot().count)
        assertEquals("close", closed.origin)
        assertEquals("offline", closed.method)
        assertNotNull(closed.sealedAt)
        assertNotNull(closed.body())
    }

    @Test fun morningDestinationAndAwayActionReflectTheLedgerAtDelivery() = runBlocking {
        val center = NoticeCenter(context)
        center.channels()
        val p = ReminderPrefs()
        val morning = center.build(Scene.MORNING,"早安","今日上限",date.toString(), morningReport = false)
        assertTrue(morning.actions.isNullOrEmpty())
        assertEquals("home",shadowOf(morning.contentIntent).savedIntent.getStringExtra(OPEN_PAGE))
        val withReview = center.build(Scene.MORNING,"早安","昨日复盘",date.toString())
        assertEquals(date.minusDays(1).toString(),
            shadowOf(withReview.actions.single().actionIntent).savedIntent.getStringExtra(OPEN_DAY))
        fun away() = center.build(Scene.RETURN,"回归","离屏",date.toString(),AwaySpan(now-3_600_000,now))
        val current = away()
        val raced = away()
        val study = shadowOf(current.actions[0].actionIntent).savedIntent
        repeat(2) { handleNoticeAction(context, study, ledger, p, now) }
        val other = shadowOf(raced.actions[1].actionIntent).savedIntent
        handleNoticeAction(context, other, ledger, p, now)
        val result = ledger.dao.logs().single()
        assertEquals("学习",result.activityNameSnapshot)
        assertEquals(60,result.durationMin)
    }

    @Test fun competingBedtimeCloseAndManualProduceOnlyOneRequest() = runBlocking {
        ledger.reply("first","学习 40 分钟",now)
        val m = ledger.dayMetrics(date)
        MockWebServer().use { server ->
            val api = ApiConfig(server.url("/").toString(), "fixture", "test", callLimitSeconds = 3)
            server.enqueue(MockResponse().setBody("""{"model":"local-fixture","choices":[{"message":{"content":"{\"overview_companion_comment\":\"辛苦啦，歇一会儿。\"}"}}]}"""))
            val jobs = listOf(
                async(Dispatchers.IO) { ledger.generateReport(m,api).id },
                async(Dispatchers.IO) { ledger.autoSummary(date,false) { api }.reportId },
                async(Dispatchers.IO) { ledger.autoSummary(date,true) { api }.reportId })
            val ids = jobs.awaitAll()
            assertEquals(1,ids.distinct().size)
            val current = ledger.db.journal().archives().single()
            assertNotNull(current.sealedAt)
            assertEquals("ai",current.method)
            assertEquals("local-fixture",current.model)
            assertEquals("辛苦啦，歇一会儿。",current.body()?.comment)
            assertEquals(1,server.requestCount)
        }
    }

    @Test fun serverTimeoutFallsBackAndFailedPolishKeepsOriginal() = runBlocking {
        ledger.reply("first","学习 40 分钟",now)
        MockWebServer().use { server ->
            val api = ApiConfig(server.url("/").toString(), "fixture", "test", callLimitSeconds = 1)
            server.enqueue(MockResponse().setBody("{}").setBodyDelay(2,TimeUnit.SECONDS))
            val existing = ledger.autoSummary(date,false) { api }
            assertEquals("offline",existing.method)
            assertNotNull(existing.body())
            assertEquals(1,server.requestCount)
            ledger.switchPersona(officialPresets[2].person)
            server.enqueue(MockResponse().setResponseCode(503))
            val after = ledger.generateReport(ledger.dayMetrics(date),api,retryLocal = true)
            assertEquals(2,server.requestCount)
            assertEquals(existing.reportId,after.id)
            assertEquals(existing,ledger.db.journal().archives().single())
        }
    }

    @Test fun noteOnlyEditCreatesNewEditionButEmptyDayNeverLoadsCredentials() = runBlocking {
        var calls = 0
        val empty = ledger.autoSummary(date.minusDays(1),true) { calls++; ApiConfig() }
        assertEquals(0,calls)
        assertNotNull(empty.body())
        ledger.reply("first","学习 40 分钟",now)
        val before = ledger.dayMetrics(date)
        val original = ledger.autoSummary(date,false) { ApiConfig() }
        ledger.dao.putLogs(listOf(ledger.dao.logs().single().copy(note = "改过的私人备注")))
        assertEquals(before,ledger.dayMetrics(date))
        val after = ledger.autoSummary(date,true) { ApiConfig() }
        assertNotEquals(original.reportId,after.reportId)
        assertNotEquals(original.dataHash,after.dataHash)
        assertFalse(ledger.dao.reports().any { "改过的私人备注" in it.metricsSnapshotJson })
    }

    @Test fun existingLegacyDailyRetainsTextAndDoesNotInheritCurrentPersona() = runBlocking {
        ledger.reply("first","学习 40 分钟",now)
        val m = ledger.dayMetrics(date).copy(facts = null)
        val old = AiReport(reportType = "daily", periodStart = m.start, periodEnd = m.end,
            inputHash = m.hash, metricsSnapshotJson = m.json, reportJson = Json.encodeToString(localNarrative(m)),
            modelName = "old-model", promptVersion = LEGACY_PROMPT, confidenceNote = "旧版", generationStatus = "ok")
        ledger.dao.putReports(listOf(old))
        repeat(2) { ledger.initialize() }
        val archive = ledger.db.journal().archives().single()
        assertEquals(old.reportJson,archive.bodyJson)
        assertNull(archive.character())
        assertEquals("legacy",archive.origin)
        assertEquals(1,archive.snapshot().count)
        assertEquals("old-model",archive.model)
    }

    @Test fun fiveDayDemoAndBackupAreRealRecords() = runBlocking {
        assertEquals(6,ledger.demo(date))
        val report = ledger.db.journal().archives()
        assertEquals(5,report.size)
        assertTrue(report.all { it.body() != null && it.snapshot().screenMinutes > 0 && it.snapshot().sleep != null })
        ledger.switchPersona(officialPresets[2].person)
        ledger.checkBadges(date,now)
        val initial = Backup.capture(ledger.db)
        assertTrue(initial.cards.isNotEmpty())
        assertTrue(initial.badges.isNotEmpty())
        val bytes = java.io.ByteArrayOutputStream()
        initial.write(bytes)
        ledger.clear()
        assertTrue(ledger.db.journal().archives().isEmpty())
        Backup.read(bytes.toByteArray().inputStream()).restoreAndReplay(ledger,false)
        val after = Backup.capture(ledger.db)
        assertEquals(initial.archives,after.archives)
        assertEquals(initial.cards,after.cards)
        assertEquals(initial.badges,after.badges)
        assertEquals(initial.logs.map { it.id }, after.logs.map { it.id })
    }

    @Test fun manualAndAutomaticWorkSerializeEvenIfCharacterChanges() = runBlocking {
        ledger.reply("first","学习 40 分钟",now)
        val m = ledger.dayMetrics(date)
        val manual = ledger.generateReport(m,ApiConfig())
        val original = ledger.dao.companionProfile()
        ledger.switchPersona(officialPresets.first().person)
        var calls = 0
        val closed = ledger.autoSummary(date,true) { calls++; ApiConfig() }
        assertEquals(0,calls)
        assertEquals(manual.id,closed.reportId)
        assertEquals(original,closed.character())
        assertNotNull(closed.sealedAt)
        ledger.reply("second","散步 20 分钟",now+60_000)
        val changed = ledger.autoSummary(date,true) { calls++; throw java.net.SocketTimeoutException() }
        assertEquals(1,calls)
        assertEquals("offline",changed.method)
        assertNotEquals(closed.dataHash,changed.dataHash)
        assertEquals(2,changed.snapshot().count)
        assertEquals(1,ledger.db.journal().archives().size)
        assertEquals(2,ledger.dao.reports().size)
    }

    @Test @Config(sdk = [26, 34])
    fun systemCountdownIsVisibleOnlyDuringRestAndOpensRestInsteadOfHome() {
        val session = RestSession(token = "t",startedAt=System.currentTimeMillis(),minutes=10,sound="off")
        val day = DailyState(date.toString())
        val center = NoticeCenter(context)
        val capsule = center.build(Scene.CAPSULE,"记录","计时",day.logicalDate,day=day,rest=session)
        assertTrue(capsule.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER))
        assertTrue(capsule.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN))
        assertEquals(session.endsAt,capsule.`when`)
        assertEquals("rest",shadowOf(capsule.contentIntent).savedIntent.getStringExtra(OPEN_PAGE))
        val snapshot = captureEnergy(day,emptyList(),240)
        val avatar = Bitmap.createBitmap(80,80,Bitmap.Config.ARGB_8888)
        fun controls(rest: RestSession?) = WidgetRenderer.views(context,true,snapshot,CompanionProfile(),avatar,
            ReminderPrefs(),rest)
        val view = controls(session).apply(context,FrameLayout(context))
        val clock = view.findViewById<android.widget.Chronometer>(com.energy.ledger.R.id.widget_countdown)
        val button = view.findViewById<View>(com.energy.ledger.R.id.widget_rest)
        assertTrue(clock.isCountDown)
        assertEquals(View.VISIBLE,clock.visibility)
        assertTrue(clock.hasOnClickListeners())
        assertEquals(View.GONE,button.visibility)
        controls(null).reapply(context,view)
        assertEquals(View.GONE,clock.visibility)
        assertEquals(View.VISIBLE,button.visibility)
    }

    @Test fun twoTimerCallbacksCannotPostTwice() = runBlocking {
        val timer = RestSession(token = "session",startedAt = now,minutes = 20,sound = "white")
        ledger.db.journal().start(timer)
        assertEquals(0,ledger.db.journal().mute("stale"))
        assertEquals(1,ledger.db.journal().mute(timer.token))
        assertEquals("off",ledger.db.journal().rest()?.sound)
        assertFalse(ledger.consumeRest(timer.endsAt - 1))
        val attempts = List(3) { async(Dispatchers.IO) { ledger.consumeRest(timer.endsAt) } }.awaitAll()
        assertEquals(1,attempts.count { it })
        assertEquals(REST_NOTE,ledger.dao.logs().single().note)
        assertNull(ledger.db.journal().rest())
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "xhdpi")
    fun highResolutionPosterAndBothRemoteViewsRender() = runBlocking {
        ledger.demo(date)
        val archive = ledger.db.journal().archives().first()
        val out = File("build/outputs/journal-checks").apply { mkdirs() }
        val card = dailyCard(archive)
        val bitmap = CardRenderer.render(context,card,false)
        assertEquals(1440,bitmap.width)
        assertEquals(2160,bitmap.height)
        assertNotEquals(bitmap.getPixel(2,5),bitmap.getPixel(300,460))
        File(out,"daily.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
        bitmap.recycle()
        val days = ledger.dao.days()
        val logs = ledger.dao.logs()
        val weekly = metrics("weekly", date, requireNotNull(ledger.dao.profile()), days, logs, allowEarlyWeek = true)
        val visits = days.flatMap { ledger.dao.visibleVisits(it.logicalDate) }
        val person = officialPresets.first().person.copy(memory = "仅自己可见")
        val recipe = recipeCard(person, false)
        val week = weeklyCard(weekly, days, logs, visits, person, ReminderPrefs(), null)
        for (extra in listOf(week, recipe, badgeCard(3, date))) {
            val image = CardRenderer.render(context, extra, false)
            File(out, "${extra.type}-card.png").outputStream().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            image.recycle()
        }
        val shared = requireNotNull(writePoster(context, recipe, false, false))
        val code = requireNotNull(shared.getStringExtra(Intent.EXTRA_TEXT))
        val decodedPerson = requireNotNull(PersonaRecipe.decode(code))
        assertEquals(person.name, decodedPerson.name)
        assertEquals("", decodedPerson.memory)
        val avatar = requireNotNull(context.getDrawable(com.energy.ledger.R.drawable.mascot_gemini_fallback))
        val picture = Bitmap.createBitmap(160,160,Bitmap.Config.ARGB_8888)
        avatar.setBounds(0,0,160,160)
        avatar.draw(android.graphics.Canvas(picture))
        for (wide in listOf(false,true)) {
            val views = WidgetRenderer.views(context,wide,archive.snapshot(),CompanionProfile(),picture,ReminderPrefs())
            val view = views.apply(context,FrameLayout(context))
            assertNotNull(view)
            val width = if (wide) 720 else 360
            view.measure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(360,MeasureSpec.EXACTLY))
            view.layout(0,0,width,360)
            val image = Bitmap.createBitmap(width,360,Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(image))
            if (wide) {
                for (id in listOf(com.energy.ledger.R.id.widget_quick, com.energy.ledger.R.id.widget_sentence,
                        com.energy.ledger.R.id.widget_rest)) {
                    val button = requireNotNull(view.findViewById<View>(id))
                    assertTrue(button.height > 0 && button.hasOnClickListeners())
                }
            }
            File(out,if (wide) "console.png" else "mood.png").outputStream().use {
                image.compress(Bitmap.CompressFormat.PNG,100,it)
            }
        }
        val share = requireNotNull(writePoster(context,card,true,false))
        assertEquals("image/png",share.type)
        val uri = requireNotNull(share.clipData?.getItemAt(0)?.uri)
        assertEquals("content",uri.scheme)
        val content = requireNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
        File(out,"daily-masked.png").writeBytes(content)
        val decoded = android.graphics.BitmapFactory.decodeByteArray(content,0,content.size)
        assertEquals(1440,decoded.width)
        assertEquals(2160,decoded.height)
        assertTrue(runCatching { context.contentResolver.openFileDescriptor(uri,"w") }.isFailure)
        assertTrue(runCatching { context.contentResolver.openInputStream(uri.buildUpon().appendPath("other").build()) }.isFailure)
    }
}
