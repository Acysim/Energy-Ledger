package com.energy.ledger.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import com.energy.ledger.domain.EnergyEngine
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** Exercise the displayed controls, their process-scoped tasks and subsequent Room emissions together. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], qualifiers="zh-rCN-w360dp-h780dp-xhdpi", application=Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class JournalInteractionTest {
    @get:Rule val screen = createEmptyComposeRule()
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java)
    private val host get() = activity.get()
    private lateinit var vm: LedgerViewModel

    @Before fun seed() {
        activity.setup()
        vm = ViewModelProvider(host)[LedgerViewModel::class.java]
        runBlocking(Dispatchers.IO) {
            vm.ledger.initialize()
            vm.ledger.clear()
        }
    }

    @After fun close() { activity.pause().stop().destroy() }

    private fun until(label: String, visible: Boolean = true) {
        repeat(140) {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            screen.mainClock.advanceTimeBy(100)
            shadowOf(android.os.Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            screen.waitForIdle()
            if (screen.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() == visible) return
            Thread.sleep(20)
        }
        fail("Expected visibility of ${label} to be ${visible}\n" + screen.onRoot().printToString())
    }

    @Test fun glassCellCyclesThroughAccessibleReadingsAndBackWithAnimationDisabled() {
        android.provider.Settings.Global.putFloat(host.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        try {
            val snapshot = HealthSnapshot("2026-11-28",HEALTH_CONNECT,5,sleepMin=456,steps=5432,stepSource=HEALTH_CONNECT)
            host.setContent { LedgerTheme {
                Balance(DailyState("2026-11-28",maxEnergy=90.0,predictedEndEnergy=45.0),5,snapshot)
            } }
            until("剩余精力")
            fun state(): String = screen.onNodeWithContentDescription("精力能量舱")
                .assertHasClickAction().fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription]
            assertEquals("稳态，睡 7.6h", state())
            for (expected in listOf("50%，30%线 +18", "7.6h，5432 步", "稳态，睡 7.6h")) {
                screen.onNodeWithContentDescription("精力能量舱").performClick()
                screen.mainClock.advanceTimeBy(400)
                screen.waitForIdle()
                assertEquals(expected,state())
            }
            assertTrue(runBlocking { vm.dao.logs().isEmpty() })
        } finally {
            android.provider.Settings.Global.putFloat(host.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }
    }

    @Test fun healthRecapReachesTheInteractionChartAndChangingMetricDoesNotWriteAnActivity() {
        val today = EnergyEngine.logicalDate(LocalDateTime.now())
        val days = runBlocking(Dispatchers.IO) {
            vm.ledger.demo(today)
            vm.healthStore.update { HealthPrefs(connect = true) }
            vm.healthStore.viewed(0)
            vm.dao.days()
        }
        host.setContent { LedgerTheme {
            val page by vm.reviewSection.collectAsStateWithLifecycle()
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (page == 6) BodyHistory(vm,today,days)
                else BodyRecap(vm, rememberBody(vm,today))
            }
        } }
        until("近 7 天身体状态速览")
        screen.onNodeWithText("收起").performClick()
        until("展开")
        screen.onNodeWithText("近 7 天身体状态速览").performClick()
        until("健康 × 精力")
        screen.onNodeWithText("步数").performClick()
        until("▰  步数  0–11782 步")
        assertTrue(runBlocking { vm.ledger.db.health().snapshots().size == 7 })
        assertTrue(runBlocking { vm.dao.logs().none { it.source == HEALTH_EXERCISE } })
        screen.onNodeWithText("入账").performScrollTo().performClick()
        until("待确认运动", false)
        assertEquals(1, runBlocking { vm.dao.logs().count { it.source == HEALTH_EXERCISE } })
    }

    @Test fun healthSettingsRespectSelectionAndRequireExplicitAutomaticBooking() {
        runBlocking { vm.healthStore.update { HealthPrefs() } }
        val source = Seed.healthSource()
        host.setContent { LedgerTheme {
            Column(Modifier.verticalScroll(rememberScrollState())) { HealthPanel(vm, source) {} }
        } }
        until("健康连接可用 · 尚未开启")
        screen.onNodeWithText("HRV").performScrollTo().performClick()
        screen.onNodeWithText("近 14 天").performScrollTo().performClick()
        screen.onNodeWithText("自动入账").performScrollTo().performClick()
        until("自动补齐运动？")
        assertEquals(ExerciseMode.ASK, runBlocking { vm.healthStore.prefs.first().exercise })
        screen.onNodeWithText("取消").performClick()
        until("自动补齐运动？", false)
        screen.onNodeWithText("仅参考").performScrollTo().performClick()
        until("只在身体趋势里查看，不生成建议或流水。")
        val p = runBlocking { vm.healthStore.prefs.first() }
        assertFalse(p.connect || p.background || p.counter)
        assertFalse(Metric.HRV in p.metrics)
        assertEquals(14, p.days)
        screen.onNodeWithText("自动入账").performScrollTo().performClick()
        until("开启自动入账")
        screen.onNodeWithText("开启自动入账").performClick()
        until("仅补齐空白时段，修改、删除或忽略过的运动不会重记。")
        assertEquals(ExerciseMode.AUTO, runBlocking { vm.healthStore.prefs.first().exercise })
        assertTrue(runBlocking { vm.dao.logs().isEmpty() })
        runBlocking { vm.healthStore.update { HealthPrefs() } }
    }

    @Test fun stalePromptRegeneratesTheSavedDayWithoutChangingTheLogs() {
        val date = EnergyEngine.logicalDate(LocalDateTime.now()).minusDays(1)
        val key = date.toString()
        val journal = vm.ledger.db.journal()
        val (profile, days, logs) = runBlocking(Dispatchers.IO) {
            val catalog = vm.dao.activities().associateBy { it.code }
            vm.ledger.save(Draft(catalog.getValue("work").id,"drain",2,60,date.atTime(10,0)))
            val archived = vm.ledger.autoSummary(date, true) { ApiConfig() }
            assertEquals(1, archived.snapshot().count)
            vm.ledger.save(Draft(catalog.getValue("walk").id,"restore",2,20,date.atTime(15,0)))
            Triple(requireNotNull(vm.dao.profile()), vm.dao.days(), vm.dao.logs())
        }
        host.setContent {
            LedgerTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) { DailyEdition(vm, date, profile, days, logs) }
            }
        }
        val prompt = "当日数据已变动，点击重新生成复盘"
        until(prompt)
        screen.onNodeWithText(prompt).assertHasClickAction().performScrollTo().performClick()
        until("配置 AI 后润色")
        screen.onNodeWithText(prompt).assertDoesNotExist()
        runBlocking(Dispatchers.IO) {
            val after = requireNotNull(journal.archive(key))
            assertEquals(2, after.snapshot().count)
            assertEquals("offline", after.method)
            assertEquals(dayHash(key, logs), after.dataHash)
            assertEquals(logs, vm.dao.logs())
        }
    }

    @Test fun lookupFiltersAndOpensTheLedgerDayWithoutPostingAnything() {
        val today = EnergyEngine.logicalDate(LocalDateTime.now())
        val day = today.minusDays(1)
        val logs = runBlocking(Dispatchers.IO) {
            val work = vm.dao.activities().first { it.code == "work" }
            vm.ledger.save(Draft(work.id, "drain", 2, 45, day.atTime(14, 0), note = "答辩彩排"))
            vm.dao.logs()
        }
        var opened: java.time.LocalDate? = null
        host.setContent {
            LedgerTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    LogSearch(vm, today, logs) { opened = it }
                }
            }
        }
        until("详情")
        screen.onNode(hasSetTextAction()).performTextInput("彩排")
        until("详情")
        screen.onNodeWithText("无变动").performClick()
        until("没有符合条件的流水")
        screen.onNodeWithText("清空筛选").performClick()
        until("详情")
        screen.onNodeWithText("当天复盘 ›").performScrollTo().performClick()
        assertEquals(day, opened)
        screen.onNodeWithText("详情").performScrollTo().performClick()
        until("查看当天流水 ›")
        vm.destination.value = 2
        screen.onNodeWithText("查看当天流水 ›").performScrollTo().performClick()
        assertEquals(day, vm.selected.value)
        assertEquals(0, vm.destination.value)
        assertEquals(logs, runBlocking(Dispatchers.IO) { vm.dao.logs() })
    }

    @Test fun trialForwardsTheSelectedLengthAndChangingChannelDoesNotPost() {
        val day = EnergyEngine.logicalDate(LocalDateTime.now())
        val (activities, logs) = runBlocking(Dispatchers.IO) {
            val catalog = vm.dao.activities()
            val work = catalog.first { it.code == "work" }
            vm.ledger.save(Draft(work.id, "drain", 2, 45, day.minusDays(1).atTime(14, 0)))
            catalog to vm.dao.logs()
        }
        var forwarded by androidx.compose.runtime.mutableIntStateOf(0)
        host.setContent {
            LedgerTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (forwarded == 0) EnergyTrial(vm, DailyState(day.toString(),predictedEndEnergy=45.0),
                        activities, {}) { forwarded = it }
                    else RestControls(vm.ledger, initialMinutes = forwarded)
                    ChannelCard(energyBreakdown(logs,day,7), "近 7 天")
                }
            }
        }
        until("30 分钟")
        screen.onNodeWithText("30 分钟").performScrollTo().performClick()
        until("去设置 30 分钟回血计时")
        screen.onNodeWithText("去设置 30 分钟回血计时").performScrollTo().performClick()
        until("30:00")
        screen.onNodeWithText("情绪").performScrollTo().performClick()
        until("情绪净变化")
        assertNull(runBlocking(Dispatchers.IO) { vm.ledger.db.journal().rest() })
        assertEquals(logs, runBlocking(Dispatchers.IO) { vm.dao.logs() })
    }

    @Test fun clipboardFormulaNeedsConfirmationAndRetainsBothCharacters() {
        val before = CompanionProfile(name="原来的同伴")
        val shared = CompanionProfile(name="小椰", memory="只在本地记住")
        val formula = PersonaRecipe.encode(shared, memory = false)
        runBlocking(Dispatchers.IO) { vm.dao.putCompanion(before) }
        screen.runOnUiThread {
            host.getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(
                ClipData.newPlainText("评论", "试试这个 $formula 一起打卡"))
        }
        host.setContent {
            LedgerTheme {
                val actual by vm.companion.collectAsStateWithLifecycle()
                val preview by vm.recipe.collectAsStateWithLifecycle()
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PersonaShelf(vm, actual ?: before, false)
                }
                preview?.let { RecipePreview(it, { vm.recipe.value = null }) { vm.usePersona(it) } }
            }
        }
        screen.onNodeWithText("粘贴导入").performClick()
        screen.onNodeWithText("读取剪贴板").performClick()
        until("导入 小椰？")
        screen.onNodeWithText(shared.memory).assertDoesNotExist()
        screen.onNodeWithText("取消").performClick()
        until("导入 小椰？", false)
        assertEquals(before, runBlocking(Dispatchers.IO) { vm.dao.companionProfile() })
        screen.onNodeWithText("读取剪贴板").performClick()
        until("导入并使用")
        screen.onNodeWithText("导入并使用").performClick()
        until("当前 · 小椰")
        runBlocking(Dispatchers.IO) {
            val stored = requireNotNull(vm.dao.companionProfile())
            assertEquals("", stored.memory)
            assertEquals(setOf(before, stored), vm.ledger.db.journal().cards().map { it.profile() }.toSet())
        }
    }
}
