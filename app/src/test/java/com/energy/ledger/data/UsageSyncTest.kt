package com.energy.ledger.data

import com.energy.ledger.domain.*
import com.energy.ledger.domain.SignalKind.*
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class UsageSyncTest {
    private val date = LocalDate.of(2026, 12, 22)
    private fun at(hour: Int, min: Int) = date.atTime(hour, min).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val events = listOf(Signal(at(4,56), PAUSE, "read"), Signal(at(9,10), RESUME, "work"),
        Signal(at(9,20), PAUSE, "work"))
    private val json = Json { encodeDefaults = true }

    private inline fun <reified T> Connection.put(table: String, value: T) {
        val row = json.encodeToJsonElement(value).jsonObject
        val sql = "INSERT INTO $table (" + row.keys.joinToString() + ") VALUES (" + row.keys.joinToString { "?" } + ")"
        prepareStatement(sql).use { statement ->
            row.values.forEachIndexed { i, v ->
                val p = v.jsonPrimitive
                statement.setObject(i + 1, when {
                    p.isString -> p.content
                    p == JsonNull -> null
                    else -> p.booleanOrNull?.let { if (it) 1 else 0 } ?: p.content
                })
            }
            statement.executeUpdate()
        }
    }

    @Test fun realRoomSchemaAcceptsBothImportsStartingWithoutDailyStates() = runBlocking {
        val schema = File("schemas/com.energy.ledger.data.LedgerDatabase/5.json").readText()
        val tables = json.parseToJsonElement(schema).jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray
        Class.forName("org.sqlite.JDBC")
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            val sql = db.createStatement()
            sql.execute("PRAGMA foreign_keys=ON")
            for (table in tables.map { it.jsonObject }) {
                val name = table.getValue("tableName").jsonPrimitive.content
                for (item in listOf(table) + table["indices"]?.jsonArray.orEmpty().map { it.jsonObject }) {
                    sql.execute(item.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", name))
                }
            }
            db.autoCommit = false
            val plan = planUsage(events, CollectionPrefs(screen = true, sleep = true), at(10,0), 240, emptySet())
            val rest = plan.rests.single()
            val span = plan.spans.single()
            assertEquals(254, rest.minutes)
            assertEquals(10, span.minutes)
            assertEquals(setOf(date.toString()), plan.dates)
            fun exists(day: String) = sql.executeQuery("SELECT 1 FROM daily_states WHERE logical_date='$day'").use { it.next() }
            assertFalse(exists(date.toString()))
            repeat(2) {
                ensureDailyStateExists(plan.dates, ::exists) { rows -> rows.forEach { db.put("daily_states", it) } }
            }
            assertTrue(exists(date.toString()))
            val catalog = Seed.activities()
            val screen = catalog.single { it.code == "work" }
            val sleep = catalog.single { it.code == "sleep" }
            for (a in listOf(screen, sleep)) {
                db.put("activities", a)
                Seed.models(a).forEach { db.put("activity_models", it) }
            }
            val phone = EnergyLog(logicalDate = date.toString(), activityId = screen.id, activityNameSnapshot = screen.name,
                polarity = "drain", feedbackTier = 2, startedAt = span.start, endedAt = span.end, durationMin = span.minutes,
                source = "auto_screen_time", externalRefKey = SyncPolicy.key(span), packageName = span.pkg)
            val night = phone.copy(id = java.util.UUID.randomUUID().toString(), activityId = sleep.id,
                activityNameSnapshot = sleep.name, polarity = "restore", feedbackTier = SyncPolicy.tier(rest),
                startedAt = rest.start, endedAt = rest.end, durationMin = rest.minutes, source = "auto_sleep",
                packageName = null, externalRefKey = "sleep:$date:main")
            db.put("energy_logs", phone)
            db.put("energy_logs", night)
            db.put("auto_sleep_sessions", AutoSleepSession(logicalDate = date.toString(), sleepType = "main_sleep",
                inferredBedtime = rest.start.localTime().toString(), inferredWaketime = rest.end.localTime().toString(),
                rawSpanMin = 254, effectiveSleepMin = rest.minutes, signalsJson = "[]",
                confidenceScore = rest.confidence, linkedLogId = night.id))
            db.commit()
            assertFalse(sql.executeQuery("PRAGMA foreign_key_check").use { it.next() })
        }
    }

    @Test fun missingOrArchivedBindingsUseOneLiveDualActivity() {
        val all = Seed.activities()
        val defaults = AppRuleDefaults(all)
        val map = all.associateBy { it.id }
        val rule = defaults.suggest("org.example", AppInfo("test", "game"))
        val missing = safeMapping(rule.copy(mappedActivityId = "gone"), map, defaults)
        assertEquals(defaults.other.id, missing.mappedActivityId)
        val archived = map.getValue(rule.mappedActivityId).copy(isArchived = true, isPinnedQuick = false)
        assertEquals(missing, safeMapping(rule, map + (archived.id to archived), defaults))
        assertFalse(defaults.other.isArchived)
        assertTrue(defaults.other.isDualAttribute)
    }

    @Test fun malformedDurationsAndConfidenceNeverReachRoom() {
        val broken = Rest(0, 60000, 0, -1, 5, Double.NaN)
        val fixed = requireNotNull(safeRest(broken))
        assertEquals(1, fixed.minutes)
        assertEquals(0, fixed.awakeMinutes)
        assertEquals(0.0, fixed.confidence, 0.0)
        assertNull(safeRest(broken.copy(end = -1)))
        assertEquals(0, storedBuffer(10, false))
        assertEquals(10, storedBuffer(10, true))
    }

    @Test fun failureKeepsInnermostStageAndRealCause() {
        val error = assertThrows(OperationFailure::class.java) {
            atStage("数据库事务写入") {
                atStage("睡眠推断") { throw IllegalArgumentException("无效时刻") }
            }
        }
        assertEquals("[睡眠推断] IllegalArgumentException · 无效时刻", error.operationDetails("同步"))
    }
}
