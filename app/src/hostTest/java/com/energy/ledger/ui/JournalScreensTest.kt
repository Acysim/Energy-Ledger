package com.energy.ledger.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.energy.ledger.data.*
import com.energy.ledger.domain.EnergyEngine
import java.io.File
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** Render real composables with a seeded Room DB and native Android graphics, without a personal device. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=[34], qualifiers="zh-rCN-w390dp-h844dp-xhdpi", application=Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class JournalScreensTest {
    @get:Rule val screen = createEmptyComposeRule()
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java)
    @After fun close() { activity.pause().stop().destroy() }
    @Test fun renderNewScreensAndVerifyNavigation() {
        activity.setup()
        val host = activity.get()
        val vm = ViewModelProvider(host)[LedgerViewModel::class.java]
        val today = EnergyEngine.logicalDate(LocalDateTime.now())
        val dao = vm.dao
        val profile = runBlocking {
            vm.ledger.initialize()
            // Isolate the Robolectric sandbox from prior UI scenarios reusing this test process.
            vm.ledger.clear()
            vm.healthStore.update { HealthPrefs(connect = true) }
            vm.healthStore.viewed(0)
            vm.ledger.demo(today)
            vm.ledger.checkBadges(today,System.currentTimeMillis())
            requireNotNull(dao.profile())
        }
        val catalog = runBlocking { dao.activities() }
        val ledgerLogs = runBlocking { dao.logs() }
        val page = mutableIntStateOf(0)
        val pages = listOf("home","archive","insights","daily-view","notice-settings","personas","trial","rest","week",
            "medals","settings","timer-active","app-home","app-review","compact-home",
            "health-trend","health-settings","compact-resting","cell-empty","cell-low","cell-steady","cell-full",
            "cell-precise","cell-body","health-connected","log-search","channels","reset")
        val simulated = Seed.healthSource()
        host.setContent {
            LedgerTheme {
                key(page.intValue) {
                    if (page.intValue in 12..15 || page.intValue == 17) LedgerApp(vm)
                    else Column(Modifier.fillMaxSize().ambientCanvas().verticalScroll(rememberScrollState()).padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        when (page.intValue) {
                            0 -> Home(vm,catalog,240,true,{},{},{},{})
                            4 -> ReminderPanel(vm) {}
                            5 -> CompanionPanel(vm) {}
                            6 -> EnergyTrial(vm,DailyState(today.toString(),predictedEndEnergy=45.0),catalog,{}) {}
                            7,11 -> RestControls(vm.ledger)
                            9 -> BadgeWall(vm)
                            10 -> Mine(vm,profile,Settings(bubble=true),catalog,{},{},{})
                            16 -> HealthPanel(vm) {}
                            24 -> HealthPanel(vm, simulated) {}
                            25 -> LogSearch(vm, today, ledgerLogs) {}
                            26 -> ChannelCard(energyBreakdown(ledgerLogs, today, 7), "近 7 天")
                            27 -> ResetLedgerPanel(vm)
                            in 18..23 -> {
                                val energy = listOf(0.0, 15.0, 50.0, 100.0, 48.7, 48.7)[page.intValue-18]
                                Balance(DailyState(today.toString(),predictedEndEnergy=energy,totalDrain=100-energy),1,
                                    if (page.intValue < 22) null else HealthSnapshot(today.toString(), DEMO_HEALTH, 0,
                                        sleepMin=456, steps=6218))
                            }
                            else -> Review(vm,profile,true)
                        }
                    }
                }
            }
        }
        val root = host.findViewById<View>(android.R.id.content)
        val out = File("build/outputs/journal-checks").apply { mkdirs() }
        val looper = shadowOf(Looper.getMainLooper())
        val sampledFrames = mutableSetOf<Int>()
        screen.mainClock.autoAdvance = false
        for ((index,name) in pages.withIndex()) {
            vm.reviewSection.value = when (index) { 1 -> 3; 2 -> 4; 8 -> 1; 15 -> 6; else -> 0 }
            vm.reviewDate.value = if (index == 3) today.minusDays(1) else null
            if (index == 11 || index == 17) runBlocking {
                vm.ledger.db.journal().start(RestSession(token="screen-check",startedAt=System.currentTimeMillis()-453_000,
                    minutes=20,sound="off"))
            }
            if (index >= 12) {
                // Skip system permission and automatic network update prompts in the offline render harness.
                vm.recovery.ready.value = false
                if (index == 12) runBlocking { vm.ledger.db.journal().stop("screen-check") }
                if (index == 13) vm.reviewDate.value = today.minusDays(1)
                vm.destination.value = if (index in listOf(13, 15)) 2 else 0
            }
            if (index == 16) runBlocking { vm.healthStore.update { HealthPrefs() } }
            if (index == 24) runBlocking {
                vm.healthStore.update { it.copy(connect = true, background = true, days = 14) }
            }
            screen.runOnUiThread { page.intValue = index }
            repeat(20) {
                androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                screen.mainClock.advanceTimeBy(50)
                looper.idleFor(50,TimeUnit.MILLISECONDS)
                Thread.sleep(12)
            }
            screen.waitForIdle()
            if (index in 22..23) repeat(index - 21) {
                screen.onNode(androidx.compose.ui.test.hasContentDescription("精力能量舱")).performClick()
                screen.mainClock.advanceTimeBy(400)
                screen.waitForIdle()
            }
            val width = if (index == 14 || index == 17 || index in 22..23) 640 else 780
            val height = when (index) {
                14,17 -> 1280
                15 -> 2460
                16 -> 2340
                24 -> 2700
                6 -> 1960
                26 -> 960
                27 -> 670
                in 18..23 -> 484
                else -> 1688
            }
            root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY))
            root.layout(0,0,width,height)
            val bitmap = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            // The gradient alone has thousands of colors. Require ink below the header, and
            // a distinct rendered frame for every route even when a previous test set a clock.
            val pixels = (10 until width step 5).flatMap { x ->
                (height / 12 until height step 5).map { y -> bitmap.getPixel(x,y) }
            }
            assertTrue("$name is missing its content", pixels.count { color ->
                android.graphics.Color.red(color) < 165 && android.graphics.Color.green(color) < 165
            } > 60)
            assertTrue("$name repeated an earlier screen", sampledFrames.add(pixels.hashCode()))
            if (index == 24) {
                screen.onNode(androidx.compose.ui.test.hasText("已允许 6 / 6 项 · 只读")).assertExists()
                screen.onNode(androidx.compose.ui.test.hasText("允许后台同步")).assertExists()
            }
            if (index in 18..23) {
                val expected = listOf("告急", "偏低", "稳态", "满血", "48.7%，30%线 +18.7", "7.6h，6218 步")[index - 18]
                val orb = screen.onNode(androidx.compose.ui.test.hasContentDescription("精力能量舱")).fetchSemanticsNode()
                assertTrue(orb.config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription].startsWith(expected))
                assertTrue("$name missing ring", (width * 62 / 100 until width - 20 step 2).sumOf { x ->
                    (30 until 285 step 2).count { y ->
                        val c = bitmap.getPixel(x,y)
                        android.graphics.Color.green(c) - android.graphics.Color.red(c) > 34 ||
                            android.graphics.Color.red(c) - android.graphics.Color.green(c) > 42
                    }
                } > if (index == 18) 10 else 100)
            }
            File(out,"$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
            bitmap.recycle()
        }
        runBlocking { vm.healthStore.update { HealthPrefs(connect = true) } }
    }
}
