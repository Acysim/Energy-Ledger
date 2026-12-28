package com.energy.ledger.ui

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.energy.ledger.QuickActivity
import com.energy.ledger.data.LedgerDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** Interact with the exported translucent activity from a cold start, without MainActivity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], qualifiers="zh-rCN-w360dp-h780dp-xhdpi", application=Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class QuickActivityTest {
    @get:Rule val screen = createAndroidComposeRule<QuickActivity>()
    // Robolectric advances the simulated UI clock faster than real SQLite IO.
    private fun awaitUi(condition: () -> Boolean) {
        repeat(160) {
            screen.mainClock.advanceTimeBy(100)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(50,java.util.concurrent.TimeUnit.MILLISECONDS)
            screen.waitForIdle()
            if (condition()) return
            Thread.sleep(25)
        }
        val roots = screen.onAllNodes(isRoot(),useUnmergedTree=true)
        val dao = LedgerDatabase.open(org.robolectric.RuntimeEnvironment.getApplication()).dao()
        val info = runBlocking(Dispatchers.IO) { "activities=${dao.activities().size} logs=${dao.logs().size}" }
        fail(info + "\n" + roots.fetchSemanticsNodes().indices.joinToString("\n") { roots[it].printToString() })
    }

    private fun expect(label: String) =
        awaitUi { screen.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }

    private fun preview(name: String) {
        screen.mainClock.advanceTimeBy(850)
        screen.waitForIdle()
        val root = screen.activity.window.decorView
        val image = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
        screen.runOnUiThread { root.draw(android.graphics.Canvas(image)) }
        val directory = java.io.File("build/outputs/journal-checks").apply { mkdirs() }
        java.io.File(directory, "$name.png").outputStream().use {
            check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
        image.recycle()
    }

    @Test fun twoTapsWriteOneEntryAndDismissTheTranslucentActivity() {
        val activity = screen.activity
        val dao = LedgerDatabase.open(activity.applicationContext).dao()
        val prior = runBlocking(Dispatchers.IO) { dao.logs().map { it.id }.toSet() }
        expect("编程/工作")
        preview("quick-sheet")
        screen.onNodeWithText("编程/工作").performClick()
        expect("一般")
        screen.onNodeWithText("一般").performClick()
        awaitUi { activity.isFinishing }
        val row = runBlocking(Dispatchers.IO) { dao.logs().single { it.id !in prior } }
        assertEquals(60,row.durationMin)
        assertEquals("quick_tap",row.source)
        assertEquals(2,row.feedbackTier)
    }

    @Test fun invalidTextStaysOpenAndCorrectedBatchCanBePosted() {
        val activity = screen.activity
        val dao = LedgerDatabase.open(activity.applicationContext).dao()
        val prior = runBlocking(Dispatchers.IO) { dao.logs() }
        val batches = runBlocking(Dispatchers.IO) { dao.batches().size }
        expect("学习")
        screen.onNodeWithText("一句话").performClick()
        val input = screen.onNode(hasSetTextAction())
        input.performTextInput("学习")
        screen.onNodeWithText("解析并入账").performClick()
        expect("请写清时长，例如「学习 30 分钟」")
        assertFalse(activity.isFinishing)
        assertEquals(prior,runBlocking(Dispatchers.IO) { dao.logs() })
        input.performTextReplacement("写代码 1h，散步 20 分钟")
        preview("reply-edit")
        screen.onNodeWithText("解析并入账").performClick()
        awaitUi { activity.isFinishing }
        val rows = runBlocking(Dispatchers.IO) { dao.logs() }.filter { row -> prior.none { it.id == row.id } }
        assertEquals(listOf(20,60),rows.map { it.durationMin }.sorted())
        assertEquals(batches+1,runBlocking(Dispatchers.IO) { dao.batches().size })
    }
}
