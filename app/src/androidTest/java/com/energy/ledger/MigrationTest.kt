package com.energy.ledger

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.energy.ledger.data.*
import com.energy.ledger.domain.Signal
import com.energy.ledger.domain.SignalKind
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
class MigrationTest {
    /** Use the original exported DDL so a direct v3 upgrade also covers its real defaults. */
    private fun createSchema(db: SQLiteDatabase, version: Int) {
        val path = "com.energy.ledger.data.LedgerDatabase/$version.json"
        val input = if (java.lang.Boolean.getBoolean("ledger.hostAndroid"))
            requireNotNull(javaClass.classLoader?.getResourceAsStream(path))
        else InstrumentationRegistry.getInstrumentation().context.assets.open(path)
        val source = input.bufferedReader().use { it.readText() }
        val schema = JSONObject(source).getJSONObject("database")
        val entities = schema.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val table = entities.getJSONObject(i)
            fun execute(row: JSONObject) {
                db.execSQL(row.getString("createSql").replace("\${TABLE_NAME}", table.getString("tableName")))
            }
            execute(table)
            val indices = table.optJSONArray("indices") ?: continue
            for (j in 0 until indices.length()) execute(indices.getJSONObject(j))
        }
        val setup = schema.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
        db.version = version
        db.execSQL("""
            INSERT INTO user_profile(id,display_name,day_cutoff_minutes,global_drain_scale,onboarding_start_date,updated_at)
            VALUES (?, '用户', 300, 1.12, '2026-01-01', 123)
        """, arrayOf(UUID.randomUUID().toString()))
    }

    @Test fun v7UpgradeKeepsTimerBadgePersonaJournalAndReceiptsAfterTwoOpens() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "from-v7-${UUID.randomUUID()}.db"
        val start = System.currentTimeMillis() - 60_000
        try {
            context.openOrCreateDatabase(name, 0, null).use { db ->
                createSchema(db, 7)
                db.execSQL("INSERT INTO rest_session VALUES (1,'ongoing',?,20,'pink')", arrayOf(start))
                db.execSQL("INSERT INTO badge_unlocks VALUES ('full',20)")
                db.execSQL("INSERT INTO persona_cards VALUES ('saved','{}',18)")
                db.execSQL("INSERT INTO action_receipts VALUES ('old','旧回执',21)")
                db.execSQL("""INSERT INTO daily_archives VALUES ('2026-10-12','report','旧版四段','offline','local',
                    NULL,'{}','old',42,43,'manual')""")
            }
            repeat(2) { attempt ->
                val db = Room.databaseBuilder(context, LedgerDatabase::class.java, name)
                    .addMigrations(MIGRATION_7_8).build()
                try {
                    assertEquals(300, db.dao().profile()?.dayCutoffMinutes)
                    assertEquals("旧版四段", db.journal().archives().single().bodyJson)
                    assertEquals("旧回执", db.journal().receipt("old"))
                    assertEquals("saved", db.journal().cards().single().id)
                    assertEquals("full", db.journal().badges().single().code)
                    assertEquals(RestSession(token="ongoing",startedAt=start,minutes=20,sound="pink"), db.journal().rest())
                    assertEquals(attempt, db.health().snapshots().size)
                    assertEquals(attempt, db.health().receipts().size)
                    db.health().put(HealthSnapshot("2026-10-12", HEALTH_CONNECT, start, steps=100, stepSource=HEALTH_CONNECT))
                    val item = HealthReceipt("test", 0, 60000, "2026-10-12", "跑步", "ignored", 1)
                    db.health().record(item)
                    db.health().record(item)
                    assertEquals(1, db.health().receipts().size)
                    db.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
                } finally { db.close() }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun directV6UpgradeKeepsHistoryProfileAndOriginalDailyTextAcrossReopening() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-${UUID.randomUUID()}.db"
        val saved = Json.encodeToString(Narrative("旧版原文",Breakdown(listOf("游戏"),"有消耗"),
            "留些余量",listOf("散步"),"有效样本较少", MEDICAL_NOTE))
        try {
            context.openOrCreateDatabase(name,0,null).use { db ->
                createSchema(db,6)
                db.execSQL("""INSERT INTO companion_profile VALUES
                    (1,'小墨','我的搭子','平和','简短','小鱼','每周跑步','提醒休息','[]','手写设定')""")
                db.execSQL("""INSERT INTO activities VALUES ('act','game','游戏','dual','drain',1,60,
                    'linear',0.45,0.1,0.45,0,1,5,0,0,0)""")
                db.execSQL("""INSERT INTO daily_states VALUES ('2026-01-01',100,0,0,NULL,NULL,18,0,82,
                    'pending',NULL,NULL,'cold_start',123)""")
                db.execSQL("""INSERT INTO energy_logs VALUES ('log','2026-01-01','act','游戏','drain',2,
                    0,3600000,60,'quick_tap',NULL,0,100,82,-18,-8.1,-1.8,-8.1,18,'high','旧流水',
                    0,NULL,10,10,NULL,0,NULL)""")
                db.execSQL("""INSERT INTO ai_reports VALUES ('first','daily','2026-01-01','2026-01-01',
                    'hash','{}',?,'local','daily_report_v2.0','历史报告',1,'fallback_rule',1,NULL,99)""",arrayOf(saved))
            }
            repeat(2) {
                val db = Room.databaseBuilder(context,LedgerDatabase::class.java,name).addMigrations(MIGRATION_6_7, MIGRATION_7_8).build()
                try {
                    Ledger(db).initialize()
                    assertEquals("旧流水",db.dao().logs().single().note)
                    assertEquals(300,db.dao().profile()?.dayCutoffMinutes)
                    assertEquals("每周跑步",db.dao().companionProfile()?.memory)
                    assertEquals("手写设定",db.dao().companionProfile()?.rawPromptBackup)
                    assertEquals(saved,db.dao().reports().single().reportJson)
                    val archived = db.journal().archives().single()
                    assertEquals(saved,archived.bodyJson)
                    assertEquals("legacy",archived.origin)
                    assertNull(archived.personaJson)
                    assertEquals(82.0,archived.snapshot().end,0.001)
                } finally { db.close() }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun directV3UpgradeSeedsAnEditableCompanionAndKeepsProfile() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-${UUID.randomUUID()}.db"
        try {
            context.openOrCreateDatabase(name, 0, null).use { createSchema(it, 3) }
            fun open() = Room.databaseBuilder(context, LedgerDatabase::class.java, name)
                .addMigrations(MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8).build()
            val edited = CompanionProfile(name = "小星", memory = "练琴", customFallbackLines = listOf("休息", "喝水"))
            val db = open()
            try {
                val profile = requireNotNull(db.dao().profile())
                assertEquals(5, profile.schemaVersion)
                assertEquals(300, profile.dayCutoffMinutes)
                assertEquals(1.12, profile.globalDrainScale, 1e-8)
                assertEquals(CompanionProfile(), db.dao().companionProfile())
                db.dao().putCompanion(edited)
            } finally { db.close() }
            val reopened = open()
            try {
                assertEquals(edited, reopened.dao().companionProfile())
            } finally { reopened.close() }
        } finally { context.deleteDatabase(name) }
    }

    private fun createVersion2(db: SQLiteDatabase, activity: String, log: String) {
        createSchema(db, 2)
        db.execSQL("""
            INSERT INTO activities VALUES (?, 'game', '自定游戏名称', 'dual', 'drain', 1, 60, 'linear',
                0.45, 0.1, 0.45, 0, 1, 5, 0, 0, 0)
        """, arrayOf(activity))
        db.execSQL("""
            INSERT INTO activities VALUES (?, 'work', '已归档', 'drain', 'drain', 0, 60, 'linear',
                0.8, 0.1, 0.1, 0, 1, 6, 1, 0, 0)
        """, arrayOf(UUID.randomUUID().toString()))
        db.execSQL("""
            INSERT INTO activity_models VALUES (?, 'drain', 18, 19.5, 6, 38, 0.18, 0.5, 11, 'high', 10, 10)
        """, arrayOf(activity))
        db.execSQL("""
            INSERT INTO activity_models VALUES (?, 'restore', 17, 17, 5, 35, 0.3, 0, 0, 'low', NULL, 10)
        """, arrayOf(activity))
        db.execSQL("""
            INSERT INTO daily_states VALUES ('2026-01-01', 100, 0, 0, NULL, NULL, 18, 0, 82, 'pending',
                NULL, NULL, 'cold_start', 123)
        """)
        db.execSQL("""
            INSERT INTO energy_logs VALUES (?, '2026-01-01', ?, '原名', 'drain', 2, 0, 3600000, 60,
                'quick_tap', NULL, 0, 100, 82, -18, -8.1, -1.8, -8.1, 18, 'high', '旧流水', 0, NULL, 10, 10)
        """, arrayOf(log, activity))
    }

    @Test fun migratedRulesUseExistingIdsAndPreserveHistory() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-${UUID.randomUUID()}.db"
        val activity = UUID.randomUUID().toString()
        val log = UUID.randomUUID().toString()
        try {
            context.openOrCreateDatabase(name, 0, null).use { createVersion2(it, activity, log) }
            val db = Room.databaseBuilder(context, LedgerDatabase::class.java, name)
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8).build()
            try {
                val dao = db.dao()
                val profile = requireNotNull(dao.profile())
                assertEquals(5, profile.schemaVersion)
                assertEquals(CompanionProfile(), dao.companionProfile())
                assertEquals(300, profile.dayCutoffMinutes)
                assertEquals(1.12, profile.globalDrainScale, 1e-8)
                val original = requireNotNull(dao.log(log))
                assertEquals("原名", original.activityNameSnapshot)
                assertEquals(activity, original.activityId)
                assertNull(original.externalRefKey)
                assertNull(original.packageName)
                assertFalse(original.isUserOverridden)
                assertEquals("自定游戏名称", dao.activity(activity)?.name)
                assertEquals(19.5, dao.model(activity, "drain")!!.learnedRatePerHour, 1e-8)
                val rule = dao.rules().single { it.packageName == "tv.danmaku.bili" }
                assertTrue(dao.rules().all { it.mappedActivityId == activity })
                assertEquals("tv.danmaku.bili", rule.packageName)
                assertEquals(activity, rule.mappedActivityId)
                assertEquals(3, rule.minThresholdMin)
                assertTrue(dao.sessions().isEmpty())
                val now = LocalDate.of(2026, 1, 2).atTime(12, 0)
                    .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                val signals = listOf(Signal(now - 3600000L, SignalKind.RESUME, rule.packageName),
                    Signal(now, SignalKind.PAUSE, rule.packageName))
                val ledger = Ledger(db)
                assertEquals(1, ledger.importUsage(signals, CollectionPrefs(screen = true), now, emptyMap()))
                assertEquals(0, ledger.importUsage(signals, CollectionPrefs(screen = true), now, emptyMap()))
                assertEquals(original, dao.log(log))
                assertEquals(19.5, dao.model(activity, "drain")!!.learnedRatePerHour, 1e-8)
                val imported = dao.logs().single { it.source == "auto_screen_time" }
                assertEquals(activity, imported.activityId)
                assertEquals(rule.packageName, imported.packageName)
                assertEquals("自定游戏名称", imported.activityNameSnapshot)
                val sql = db.openHelper.writableDatabase
                sql.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
                assertTrue(runCatching { sql.execSQL("DELETE FROM activities WHERE code = 'game'") }.isFailure)
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
