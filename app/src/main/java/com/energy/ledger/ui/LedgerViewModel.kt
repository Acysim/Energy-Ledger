package com.energy.ledger.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.energy.ledger.data.*
import com.energy.ledger.domain.EnergyEngine
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

data class Notice(val message: String, val undoId: String? = null)

@OptIn(ExperimentalCoroutinesApi::class)
class LedgerViewModel(app: Application) : AndroidViewModel(app) {
    val tasks = AiTaskCoordinator.get(app)
    val ledger = tasks.ledger
    val dao = ledger.dao
    val collector = UsageCollector(app)
    val rules = dao.observeRules().state(emptyList())
    private val refreshing = MutableStateFlow(false)
    internal val refreshingUsage = refreshing.asStateFlow()
    fun refreshUsage() {
        if (!refreshing.compareAndSet(false, true)) return
        runAction {
            try {
                val start = android.os.SystemClock.elapsedRealtime()
                val result = collector.syncReport(manual = true)
                val took = android.os.SystemClock.elapsedRealtime() - start
                notifyUser("已刷新 · ${took}ms · 屏幕 ${result.screenCount} 段 · 睡眠 ${result.sleepCount} 段")
            } finally {
                refreshing.value = false
            }
        }
    }
    val settings = tasks.settings
    internal val apiPanel = ApiPanelState()
    val prefs = settings.values.stateIn(viewModelScope, SharingStarted.Eagerly, Settings(bubble = false))
    val companion = dao.observeCompanion().stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun parseCompanion(input: String, current: CompanionProfile) = tasks.parseCompanion(input, current)

    fun saveCompanion(profile: CompanionProfile) = runAction {
        profile.validate()
        dao.putCompanion(profile)
        notifyUser("已保存${profile.name}的人设与记忆")
    }
    private val feedback = Channel<Notice>(Channel.UNLIMITED)
    val notices = feedback.receiveAsFlow()
    fun notifyUser(message: String, undoId: String? = null) { feedback.trySend(Notice(message, undoId)) }
    internal val failure = MutableStateFlow<String?>(null)
    fun runAction(block: suspend () -> Unit) = viewModelScope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure.value = e.operationDetails(if (e is IllegalArgumentException) "输入校验" else "账本操作")
        }
    }
    internal val recovery = Recovery(app, this)
    suspend fun backupBeforeUpdate(): String = recovery.backup()

    init { runAction { ledger.initialize(); recovery.startup() } }

    fun <T> Flow<T>.state(initial: T) = stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), initial)
    val profile = dao.observeProfile().state(null)
    val activities = dao.observeActivities().state(emptyList())
    private val tick = flow {
        while (true) {
            emit(LocalDateTime.now())
            delay(1000)
        }
    }
    val today = combine(profile, tick) { p, now ->
        EnergyEngine.logicalDate(now, p?.dayCutoffMinutes ?: 240)
    }.distinctUntilChanged().state(EnergyEngine.logicalDate(LocalDateTime.now()))
    // Wait for Room's actual current day before choosing a band. The placeholder used by
    // the balance card must not trigger a paid request for a second, incorrect band.
    val warmSlot = today.flatMapLatest { now ->
        combine(dao.observeDay(now.toString()), companion, prefs) { day, person, config ->
            if (person == null || !config.bubble) null else {
                val ratio = if (day == null) 1.0 else day.predictedEndEnergy / day.maxEnergy
                tasks.warm.slot(WarmKey(now.toString(), EnergyBand.fromRatio(ratio), person, config.revision))
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val selected = MutableStateFlow<LocalDate?>(null)
    val date = combine(today, selected) { now, picked -> picked ?: now }.state(today.value)
    val daily = date.flatMapLatest { d -> dao.observeDay(d.toString()).map { it ?: DailyState(d.toString()) } }
        .state(DailyState(date.value.toString()))

    fun record(draft: Draft, replaceId: String? = null, after: () -> Unit = {}) = runAction {
        val id = ledger.save(draft, replaceId)
        val day = dao.log(id)?.logicalDate?.let(LocalDate::parse)
        selected.value = day?.takeUnless { it == today.value }
        after()
        if (replaceId == null) notifyUser("已记入 " + day, id) else notifyUser("已更新并重算")
    }

    fun remove(id: String) {
        if (!tasks.remove(id)) notifyUser("正在重算上一笔，请稍后再试")
    }
    fun simulateScreen() = simulate(false)
    fun simulateSleep() = simulate(true)

    private fun simulate(sleep: Boolean) = runAction {
        val count = ledger.simulateUsage(today.value, sleep)
        selected.value = null
        notifyUser(if (count > 0) "已模拟导入 $count 笔，去首页查看" else "无新增记录，已有流水和手动修改均保留")
    }

    fun demo() = runAction { ledger.demo(today.value); selected.value = null; notifyUser("已添加 3 天演示数据") }
}
