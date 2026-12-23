package com.energy.ledger.data

import java.io.File
import java.sql.DriverManager
import java.sql.SQLException
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ScreenMigrationTest {
    @Test fun v5DefaultsChangeWithoutLosingCustomRulesOrCreatingLedgerEntries() {
        val source = File("schemas/com.energy.ledger.data.LedgerDatabase/5.json").readText()
        val tables = Json.parseToJsonElement(source).jsonObject.getValue("database").jsonObject
            .getValue("entities").jsonArray
        Class.forName("org.sqlite.JDBC")
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            val sql = db.createStatement()
            sql.execute("PRAGMA foreign_keys = ON")
            for (table in tables.map { it.jsonObject }) {
                val name = table.getValue("tableName").jsonPrimitive.content
                for (row in listOf(table) + table["indices"]?.jsonArray.orEmpty().map { it.jsonObject }) {
                    sql.execute(row.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", name))
                }
            }
            sql.execute("""
                INSERT INTO activities VALUES ('id1', 'game', '游戏', 'dual', 'drain', 1, 60, 'linear',
                    0.45, 0.1, 0.45, 0, 1, 5, 0, 0, 0)
            """)
            fun insert(pkg: String) = sql.execute("""
                INSERT INTO app_energy_rules(package_name, app_label, category_tag, mapped_activity_id,
                    default_polarity, default_rate_per_hour, updated_at)
                VALUES ('$pkg', '播放器', 'video', 'id1', 'restore', 12.5, '2026-12-01T12:30:00Z')
            """)
            fun int(query: String) = sql.executeQuery(query).use { check(it.next()); it.getInt(1) }
            fun threshold(pkg: String) = int("SELECT min_threshold_min FROM app_energy_rules WHERE package_name='$pkg'")
            insert("video.default")
            insert("video.ignored")
            assertEquals(5, threshold("video.default"))
            sql.execute("UPDATE app_energy_rules SET min_threshold_min=9, is_ignored=1 WHERE package_name='video.ignored'")
            db.autoCommit = false
            migrateScreenCache { sql.execute(it) }
            db.commit()
            assertEquals(3, threshold("video.default"))
            assertEquals(9, threshold("video.ignored"))
            assertEquals(1, int("""SELECT count(*) FROM app_energy_rules WHERE package_name='video.ignored'
                AND is_ignored=1 AND mapped_activity_id='id1' AND default_rate_per_hour=12.5 AND default_polarity='restore'"""))
            insert("video.new")
            assertEquals(3, threshold("video.new"))
            assertThrows(SQLException::class.java) { sql.execute("DELETE FROM activities WHERE id='id1'") }
            assertFalse(sql.executeQuery("PRAGMA foreign_key_check").use { it.next() })
            val visit = """INSERT INTO screen_visits(logical_date, package_name, started_at, ended_at, ref_key)
                VALUES ('2026-12-22', 'video.new', 3000, 20000, 'screen:video.new:3000')"""
            sql.execute(visit)
            assertThrows(SQLException::class.java) { sql.execute(visit) }
            assertEquals(0, int("SELECT count(*) FROM energy_logs"))
            assertEquals(1, int("SELECT count(*) FROM screen_visits"))
        }
    }
}
