package com.energy.ledger.data

import java.io.File
import java.sql.DriverManager
import java.sql.SQLException
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class JournalMigrationTest {
    private fun tables(version: Int) = Json.parseToJsonElement(File(
        "schemas/com.energy.ledger.data.LedgerDatabase/$version.json").readText()).jsonObject
        .getValue("database").jsonObject.getValue("entities").jsonArray.map { it.jsonObject }
        .associateBy { it.getValue("tableName").jsonPrimitive.content }

    @Test fun v6ToV7PreservesEveryOldTableAndAllRealForeignKeysAndRoomColumns() {
        Class.forName("org.sqlite.JDBC")
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            val sql = db.createStatement()
            sql.execute("PRAGMA foreign_keys=ON")
            val before = tables(6)
            val after = tables(7)
            assertEquals(before,after.filterKeys { it in before })
            for ((name, table) in before) {
                for (row in listOf(table) + table["indices"]?.jsonArray.orEmpty().map { it.jsonObject })
                    sql.execute(row.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}",name))
            }
            sql.execute("""INSERT INTO user_profile(id,display_name,day_cutoff_minutes,global_drain_scale,onboarding_start_date,updated_at)
                VALUES ('u','昵称',300,1.12,'2026-01-01',77)""")
            sql.execute("""INSERT INTO activities VALUES ('act','game','历史活动','dual','drain',1,60,'linear',
                0.45,0.1,0.45,0,1,5,0,0,0)""")
            sql.execute("INSERT INTO activity_models VALUES ('act','drain',18,19.5,6,38,0.18,0.5,11,'high',10,10)")
            sql.execute("""INSERT INTO daily_states VALUES ('2026-01-01',100,0,0,NULL,NULL,18,0,82,
                'pending',NULL,NULL,'cold_start',123)""")
            sql.execute("""INSERT INTO energy_logs VALUES ('log','2026-01-01','act','历史活动','drain',2,
                0,3600000,60,'quick_tap',NULL,0,100,82,-18,-8.1,-1.8,-8.1,18,'high','旧流水',
                0,NULL,10,10,NULL,0,NULL)""")
            sql.execute("""INSERT INTO ai_reports VALUES ('old','daily','2026-01-01','2026-01-01',
                'hash','{}','{}','local','daily_report_v2.0','历史报告',1,'fallback_rule',1,NULL,99)""")
            sql.execute("INSERT INTO screen_visits VALUES ('2026-01-01','app',1,60001,'orig')")
            fun value(q: String) = sql.executeQuery(q).use { check(it.next()); it.getString(1) }
            db.autoCommit = false
            migrateJournal { sql.execute(it) }
            db.commit()
            assertEquals("旧流水",value("SELECT note FROM energy_logs"))
            assertEquals("300",value("SELECT day_cutoff_minutes FROM user_profile"))
            assertEquals("19.5",value("SELECT learned_rate_per_hour FROM activity_models"))
            assertEquals("历史报告",value("SELECT confidence_note FROM ai_reports"))
            assertEquals("orig",value("SELECT ref_key FROM screen_visits"))
            assertFalse(sql.executeQuery("PRAGMA foreign_key_check").use { it.next() })
            assertEquals("ok",value("PRAGMA integrity_check"))
            for ((name, table) in after.filterKeys { it !in before }) {
                val actual = mutableMapOf<String, Pair<String,Boolean>>()
                val primary = mutableListOf<String>()
                sql.executeQuery("PRAGMA table_info($name)").use {
                    while (it.next()) {
                        val column = it.getString("name")
                        actual[column] = it.getString("type") to (it.getInt("notnull") == 1)
                        if (it.getInt("pk") > 0) primary += column
                    }
                }
                val expected = table.getValue("fields").jsonArray.associate {
                    val f = it.jsonObject
                    f.getValue("columnName").jsonPrimitive.content to
                        (f.getValue("affinity").jsonPrimitive.content to (f["notNull"]?.jsonPrimitive?.boolean ?: false))
                }
                assertEquals(expected,actual)
                assertEquals(table.getValue("primaryKey").jsonObject.getValue("columnNames").jsonArray
                    .map { it.jsonPrimitive.content },primary)
            }
            val insert = """INSERT INTO daily_archives VALUES ('2026-01-01','old','{}','offline',
                'local',NULL,'{}','legacy',99,NULL,'legacy')"""
            sql.execute(insert)
            assertThrows(SQLException::class.java) { sql.execute(insert) }
        }
    }
}
