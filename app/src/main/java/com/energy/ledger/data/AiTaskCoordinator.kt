package com.energy.ledger.data

import android.app.Application
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

data class ReportResult(val report: AiReport, val details: String?)
data class Posted(val day: LocalDate, val ids: List<String>)

/** One instance per process. Never retain an Activity, a composable callback or a ViewModel. */
class AiTaskCoordinator private constructor(app: Application) {
    companion object {
        @Volatile private var instance: AiTaskCoordinator? = null
        fun get(app: Application) = instance ?: synchronized(this) {
            instance ?: AiTaskCoordinator(app).also { instance = it }
        }
    }

    val ledger = Ledger(LedgerDatabase.open(app))
    val settings = AiConfigRepository(app)
    val quick = ProcessTask<Posted>(applicationScope)
    val replay = ProcessTask<Unit>(applicationScope)
    val batch = ProcessTask<ParsedBatch>(applicationScope)
    val batchWrite = ProcessTask<Posted>(applicationScope)
    val persona = ProcessTask<PersonaResult>(applicationScope)
    val warm = WarmCache(applicationScope)
    private val reports = listOf("daily", "weekly", "monthly").associateWith {
        ProcessTask<ReportResult>(applicationScope)
    }
    private val input = MutableStateFlow("")
    val batchInput = input.asStateFlow()

    fun report(type: String) = reports.getValue(type)
    fun generate(snapshot: Metrics, retryLocal: Boolean = false) =
        report(snapshot.type).start("正在生成复盘…") {
            var details: String? = null
            val report = ledger.generateReport(snapshot, settings.config(), retryLocal) { details = it }
            ReportResult(report, details)
        }

    fun editInput(text: String) {
        if (batch.state.value is TaskState.Running || batchWrite.state.value is TaskState.Running) return
        batch.reset()
        batchWrite.reset()
        input.value = text
    }

    fun parse(activities: List<Activity>, cutoff: Int) {
        val raw = input.value.trim()
        if (batchWrite.state.value is TaskState.Running) return
        batch.start("正在解析活动…") { Parser.parse(raw, activities, cutoff, settings.config()) }
    }

    private suspend fun post(drafts: List<Draft>, source: ParseBatch? = null): Posted {
        val ids = ledger.write(drafts, batch = source)
        return Posted(LocalDate.parse(requireNotNull(ledger.dao.log(ids.last())).logicalDate), ids)
    }

    fun recordQuick(draft: Draft) = quick.start("正在入账并重算…") { post(listOf(draft)) }

    fun remove(id: String) = replay.start("正在撤销并重算…") { ledger.delete(id) }

    fun confirm(parsed: ParsedBatch, items: List<ParsedItem>, activities: Map<String, Activity>) {
        if ((batch.state.value as? TaskState.Success)?.value?.batch?.id != parsed.batch.id) return
        batchWrite.start("正在入账并重算…") {
            val drafts = items.map {
                it.toDraft(requireNotNull(activities[it.code]) { "活动已变更，请重新选择" })
            }
            post(drafts, parsed.batch).also {
                input.value = ""
                batch.reset()
            }
        }
    }

    fun generateWarm(slot: WarmSlot, refresh: Boolean = false) =
        slot.generate(refresh) {
            val config = settings.config()
            // A save may have committed between composition and dispatch. The new
            // revision gets its own request and must not also pay for the old slot.
            if (config.revision != slot.key.revision && config.unavailableReason == null) {
                return@generate WarmMessage(slot.nextLocal())
            }
            val logs = if (config.key.isBlank()) emptyList() else ledger.dao.logsForDay(slot.key.day)
            slot.message(config, logs)
        }

    fun parseCompanion(raw: String, current: CompanionProfile) =
        persona.start("正在解析设定…") { PersonaParser.parse(raw, current, settings.config()) }
}
