package com.energy.ledger.data

import android.app.AppOpsManager
import android.app.Application
import android.content.ComponentName
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Looper
import android.os.Process
import android.view.accessibility.AccessibilityEvent
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import com.energy.ledger.R
import com.energy.ledger.domain.BrowserMark
import com.energy.ledger.domain.MINUTE_MS
import com.energy.ledger.domain.PresenceKeys
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhoneFeatureHostTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Suppress("DEPRECATION")
    @Test fun serviceManifestIsNarrowAndCategoryGamesAreDetectedOnFirstUse() {
        val pm = app.packageManager
        val web = pm.getServiceInfo(ComponentName(app, BrowserContextService::class.java), PackageManager.GET_META_DATA)
        val audio = pm.getServiceInfo(ComponentName(app, MediaPresenceService::class.java), PackageManager.GET_META_DATA)
        assertEquals("android.permission.BIND_ACCESSIBILITY_SERVICE", web.permission)
        assertEquals("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE", audio.permission)
        assertFalse(audio.exported)
        assertEquals(R.xml.browser_context_service, web.metaData.getInt("android.accessibilityservice"))
        val ns = "http://schemas.android.com/apk/res/android"
        app.resources.getXml(R.xml.browser_context_service).use { xml ->
            while (xml.next() != XmlPullParser.START_TAG && xml.eventType != XmlPullParser.END_DOCUMENT) Unit
            assertEquals(PresenceKeys.browsers, xml.getAttributeValue(ns, "packageNames").split(',').toSet())
            assertFalse(xml.getAttributeBooleanValue(ns, "canPerformGestures", true))
            assertEquals(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                xml.getAttributeIntValue(ns, "accessibilityEventTypes", 0))
        }
        val info = ApplicationInfo().apply {
            packageName = "org.example.mygame"
            nonLocalizedLabel = "Example"
            category = ApplicationInfo.CATEGORY_GAME
        }
        assertEquals("game", info.appInfo(pm).category)
    }

    @Test fun listenerUsesPlayingSessionsOnlyAndUnregistersOnDisconnect() {
        val manager = shadowOf(requireNotNull(app.getSystemService(MediaSessionManager::class.java)))
        val appOps = shadowOf(requireNotNull(app.getSystemService(AppOpsManager::class.java)))
        val sessions = Robolectric.buildService(MediaPresenceService::class.java).create()
        val player = MediaSession(app, "test music")
        val controller = shadowOf(player.controller)
        fun state(code: Int) = PlaybackState.Builder().setState(code, 0L, 1f).build()
        val pkg = "com.tencent.qqmusic"
        val settings = PresenceStore(app)
        val main = shadowOf(Looper.getMainLooper())
        val start = System.currentTimeMillis()
        fun recent() = PresenceJournal.history(app, EventWindow(start, start + 10 * MINUTE_MS),
            PresenceOptions(screen = true, media = true), emptyList()).media
        PresenceJournal.clear(app)
        try {
            appOps.setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), app.packageName, AppOpsManager.MODE_ALLOWED)
            runBlocking {
                app.collectionStore.edit { it[collectScreen] = true }
                settings.saveMedia(true)
            }
            controller.setPackageName(pkg)
            controller.setPlaybackState(state(PlaybackState.STATE_PAUSED))
            manager.addController(player.controller)
            sessions.get().onListenerConnected()
            for (i in 0..150) {
                main.idleFor(20, TimeUnit.MILLISECONDS)
                if (controller.callbacks.isNotEmpty()) break
                Thread.sleep(10)
            }
            assertEquals(1, controller.callbacks.size)
            assertTrue(recent().isEmpty())
            controller.executeOnPlaybackStateChanged(state(PlaybackState.STATE_PLAYING))
            main.idleFor(1, TimeUnit.SECONDS)
            val open = recent().single()
            assertEquals("media:$pkg", open.pkg)
            // Advancing Robolectric's looper does not advance JVM wall time. Ensure a nonzero
            // interval for the callback, which timestamps with System.currentTimeMillis().
            if (System.currentTimeMillis() <= open.start) Thread.sleep(10)
            controller.executeOnPlaybackStateChanged(state(PlaybackState.STATE_PAUSED))
            main.idleFor(1, TimeUnit.SECONDS)
            val closed = recent().single()
            assertTrue(closed.end > closed.start)
            assertTrue(closed.end < start + 10 * MINUTE_MS)
            controller.executeOnPlaybackStateChanged(state(PlaybackState.STATE_STOPPED))
            main.idleFor(1, TimeUnit.SECONDS)
            assertEquals(listOf(closed), recent())
            sessions.get().onListenerDisconnected()
            assertTrue(controller.callbacks.isEmpty())
        } finally {
            sessions.destroy()
            player.release()
            manager.clearControllers()
            PresenceJournal.clear(app)
            runBlocking {
                settings.saveMedia(false)
                app.collectionStore.edit { it.remove(collectScreen) }
            }
        }
    }

    @Test fun onlyOneActivityMayClaimTheAutomaticGuide() = runBlocking {
        val ledger = Ledger(Room.inMemoryDatabaseBuilder(app, LedgerDatabase::class.java)
            .allowMainThreadQueries().build())
        try {
            ledger.initialize()
            val info = shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName)
            info.firstInstallTime = 12345L
            info.lastUpdateTime = 12345L
            assertFalse(ledger.dao.hasLedgerEntries())
            assertFalse(ledger.db.journal().hasArchives())
            val stores = List(3) { TutorialStore(app) }
            val answers = stores.map { async { it.claim(ledger) } }.awaitAll()
            assertEquals(1, answers.count { it == GuideLaunch.FIRST })
            assertEquals(2, answers.count { it == GuideLaunch.ANOTHER_WINDOW })
            val owner = stores[answers.indexOf(GuideLaunch.FIRST)]
            assertFalse(owner.completed())
            assertEquals(GuideLaunch.ANOTHER_WINDOW, TutorialStore(app).claim(ledger))
            // A process can disappear before the first tap. Only an explicit exit is permanent.
            owner.release()
            val recreated = TutorialStore(app)
            assertEquals(GuideLaunch.FIRST, recreated.claim(ledger))
            assertFalse(recreated.completed())
            recreated.finish()
            assertTrue(TutorialStore(app).completed())
            assertEquals(GuideLaunch.SILENT, TutorialStore(app).claim(ledger))
            assertFalse(PermissionOnboarding(app.collectionStore).alreadySeen())
        } finally { ledger.db.close() }
    }

    @Test fun anUpdateSilentlyMarksTheGuideEvenWithAnEmptyLedger() = runBlocking {
        val ledger = Ledger(Room.inMemoryDatabaseBuilder(app, LedgerDatabase::class.java)
            .allowMainThreadQueries().build())
        try {
            ledger.initialize()
            val info = shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName)
            info.firstInstallTime = 10L
            info.lastUpdateTime = 20L
            val store = TutorialStore(app)
            assertEquals(GuideLaunch.SILENT, store.claim(ledger))
            assertTrue(store.completed())
            info.lastUpdateTime = info.firstInstallTime
            assertEquals(GuideLaunch.SILENT, TutorialStore(app).claim(ledger))
        } finally { ledger.db.close() }
    }

    @Test fun localEventsOnlyKeepApprovedKeysAndStopAtPauseOrDeletion() {
        val start = System.currentTimeMillis() - 20 * MINUTE_MS
        val browser = "com.android.chrome"
        val player = "com.netease.cloudmusic"
        val interval = EventWindow(start, start + 15 * MINUTE_MS)
        val prefs = PresenceOptions(web = true, media = true, screen = true)
        fun history() = PresenceJournal.history(app, interval, prefs, emptyList())
        PresenceJournal.clear(app)
        try {
            PresenceJournal.page(app, "other.app", "web:github.com", start, PresenceKeys.sites.keys)
            PresenceJournal.page(app, browser, "web:github.com?q=private", start, PresenceKeys.sites.keys)
            PresenceJournal.page(app, browser, "web:other.example", start, PresenceKeys.sites.keys)
            PresenceJournal.player(app, "other.player", start)
            assertTrue(history().pages.isEmpty())
            assertTrue(history().media.isEmpty())
            val key = PresenceKeys.website("https://m.bilibili.com/watch?secret=private")
            PresenceJournal.page(app, browser, key, start, PresenceKeys.sites.keys)
            PresenceJournal.player(app, player, start - MINUTE_MS)
            PresenceJournal.player(app, player, start + MINUTE_MS)
            assertEquals(15, history().media.single().minutes)
            PresenceJournal.player(app, null, start + 7 * MINUTE_MS)
            assertEquals(7, history().media.single().minutes)
            assertEquals("media:$player", history().media.single().pkg)
            assertEquals(listOf(BrowserMark(start, browser, "web:bilibili.com")), history().pages)
            val local = app.getSharedPreferences("local_presence", Application.MODE_PRIVATE).all.toString()
            listOf("private", "secret", "other.app", "other.player", "other.example", "https://").forEach {
                assertFalse(local.contains(it))
            }
        } finally { PresenceJournal.clear(app) }
        assertTrue(history().pages.isEmpty())
        assertTrue(history().media.isEmpty())
    }
}
