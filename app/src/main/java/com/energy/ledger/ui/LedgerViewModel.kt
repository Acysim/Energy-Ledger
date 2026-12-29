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
    internal val healthStore = HealthStore(app)
    internal val tutorialStore = TutorialStore(app)
    internal val guide = GuideSession(viewModelScope, { tutorialStore.claim(ledger) },
        tutorialStore::finish, { notifyUser(it) })
    override fun onCleared() {
        tutorialStore.release()
        super.onCleared()
    }
    internal var healthPanelActive = false
    internal fun syncBody(force: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            safelyRead { HealthRuntime.sync(getApplication(), ledger, background = false, force = force) }
        }
    }
    internal fun openBody() {
        reviewDate.value = null
        reviewSection.value = 6
        destination.value = 2
    }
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
    internal val reminderStore = ReminderStore(app)
    val reminders = reminderStore.values.stateIn(viewModelScope, SharingStarted.Eagerly, ReminderPrefs())
    internal val apiPanel = ApiPanelState()
    val prefs = settings.values.stateIn(viewModelScope, SharingStarted.Eagerly, Settings(bubble = false))
    val companion = dao.observeCompanion().stateIn(viewModelScope, SharingStarted.Eagerly, null)

    internal val recipe = MutableStateFlow<CompanionProfile?>(null)
    private var seenRecipe: String? = null
    fun inspectRecipe(raw: CharSequence?, manual: Boolean = false) {
        if (raw == null || raw.length > PersonaRecipe.MAX_TEXT || !raw.contains("#ELP1:")) {
            if (manual) notifyUser("未找到有效的 ELP1 配方码")
            return
        }
        val text = raw.toString()
        if (!manual && seenRecipe == text) return
        seenRecipe = text
        runAction {
            val card = withContext(Dispatchers.Default) { PersonaRecipe.decode(text) }
            if (card != null && (manual || card != dao.companionProfile())) recipe.value = card
            else if (manual && card == null) notifyUser("配方格式有误或内容不完整")
        }
    }

    fun usePersona(person: CompanionProfile) = runAction {
        ledger.switchPersona(person)
        recipe.value = null
        notifyUser("已切换为${person.name}，原人设已收藏")
    }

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
    internal val phoneSync = PhoneSync(app, ledger)
    private var foregroundSync: Job? = null

    internal fun startLanForeground() {
        foregroundSync?.cancel()
        foregroundSync = viewModelScope.launch {
            recovery.ready.first { it }
            phoneSync.state.first { it.loaded }
            while (isActive) {
                phoneSync.sync(auto = true)
                delay(5 * 60_000L)
            }
        }
    }

    private var pendingRuleSync: Job? = null
    internal fun scheduleRuleSync() {
        if (foregroundSync?.isActive != true || !phoneSync.state.value.automatic) return
        pendingRuleSync?.cancel()
        pendingRuleSync = viewModelScope.launch {
            delay(1200)
            phoneSync.sync(auto = true, afterEdit = true)
        }
    }

    internal fun stopLanForeground() {
        pendingRuleSync?.cancel()
        foregroundSync?.cancel()
        foregroundSync = null
    }

    suspend fun backupBeforeUpdate(): String = recovery.backup()

    init { runAction { ledger.initialize(); recovery.startup(); phoneSync.load() } }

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
    val destination = MutableStateFlow<Int?>(null)
    val reviewDate = MutableStateFlow<LocalDate?>(null)
    val reviewSection = MutableStateFlow(0)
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
}
