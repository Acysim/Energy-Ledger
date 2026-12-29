package com.energy.ledger.ui

import android.app.DatePickerDialog
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import com.energy.ledger.domain.QuickDuration
import java.time.LocalDate
import java.time.ZoneId
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun Home(vm: LedgerViewModel, activities: List<Activity>, cutoff: Int, bubble: Boolean,
         onEdit: (EnergyLog) -> Unit, review: () -> Unit, add: () -> Unit, manage: (String?) -> Unit) {
    val today by vm.today.collectAsStateWithLifecycle()
    val guided = LocalGuideAnchors.current != null
    val date = if (guided) today else vm.date.collectAsStateWithLifecycle().value
    val zone = ZoneId.systemDefault()
    // Dispose all date-bound nodes together. The dashboard can temporarily have no rows while
    // Room is switching days, so moving separate keyed subscriptions leaves a stale child list.
    key(date, zone) {
        HomeDay(vm, activities, cutoff, bubble, onEdit, review, add, manage, today, date, zone, guided)
    }
}

@Composable
private fun HomeDay(vm: LedgerViewModel, activities: List<Activity>, cutoff: Int, bubble: Boolean,
                    onEdit: (EnergyLog) -> Unit, review: () -> Unit, add: () -> Unit, manage: (String?) -> Unit,
                    today: LocalDate, date: LocalDate, zone: ZoneId, guided: Boolean) {
    // A tour can start on a historical day. Never change the user's date or its shared flows.
    val day = if (guided) {
        val actual by remember(vm, date) { vm.dao.observeDay(date.toString()) }
            .collectAsStateWithLifecycle(initialValue = null)
        actual ?: DailyState(date.toString())
    } else vm.daily.collectAsStateWithLifecycle().value
    val rules by vm.rules.collectAsStateWithLifecycle()
    val rows by remember(vm, date, zone) {
        vm.dao.observeDashboard(date.toString(), date.atStartOfDay(zone).toInstant().toEpochMilli(),
            date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
    }.collectAsStateWithLifecycle(initialValue = null)
    val visits by remember(vm, date, zone) {
        vm.dao.observeVisits(date.toString(), date.atStartOfDay(zone).toInstant().toEpochMilli(),
            date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
    }.collectAsStateWithLifecycle(emptyList())
    val sessions by remember(vm, date) { vm.dao.observeSleepSessions(date.toString()) }
        .collectAsStateWithLifecycle(emptyList())
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.clip(CardShape).clickable {
            DatePickerDialog(context, { _, y, m, d ->
                vm.selected.value = LocalDate.of(y, m + 1, d).takeUnless { it == today }
            }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(date.format(DateTimeFormatter.ofPattern("M月d日  E", Locale.CHINA)),
                fontWeight = FontWeight.Bold, fontSize = 21.sp)
            Icon(Icons.Default.ArrowDropDown, "选择日期")
        }
        if (today != date) TextButton(onClick = { vm.selected.value = null }) { Text("回今天") }
        Spacer(Modifier.weight(1f))
        Text(clockText(cutoff) + " 日切", Modifier.glass(CircleShape)
            .padding(horizontal = 10.dp, vertical = 5.dp), color = Sub, fontSize = 12.sp)
    }
    if (bubble && today == date && !guided) WarmBanner(vm, today, review)
    val timeline = rows ?: return
    if (day.logicalDate != date.toString()) return
    val logs = remember(timeline, date) { timeline.filter { it.logicalDate == date.toString() } }
    val main = activities.firstOrNull { it.durationCurveType == "sleep_cap" } ?: return
    val rhythm = remember(timeline, date, main.id, rules, zone, visits) {
        dayRhythm(date, timeline, main.id, zone, rules = rules, visits = visits)
    }
    var sheet by rememberSaveable(date) { mutableStateOf<String?>(null) }
    val openSleep = { sheet = rhythm.sleep?.id ?: "add" }
    val check = sessions.filter { it.status == "auto_imported" && it.linkedLogId != null }
        .sortedBy { it.sleepType != "main_sleep" }
        .firstNotNullOfOrNull { item -> logs.find { it.id == item.linkedLogId }?.let { item to it } }
    val replay by vm.tasks.replay.state.collectAsStateWithLifecycle()
    val body = rememberBody(vm, date)
    val liveReadings = body.week.rows.filterNot { it.source == DEMO_HEALTH }
    Balance(day, logs.size, liveReadings.lastOrNull { it.date == date.toString() },
        liveReadings.isNotEmpty() && body.week.restingDelta?.let { it in -6..6 } == true) {
        if (today == date && check != null) {
            val (session, row) = check
            SleepCheckPill(session, row, { sheet = row.id }) {
                vm.runAction { vm.ledger.confirmSleep(row); vm.notifyUser("已确认睡眠记录") }
            }
        }
        (replay as? TaskState.Running)?.let { Text(it.progressText, color = Blue, fontSize = 13.sp) }
    }
    if (today == date) {
        var rest by rememberSaveable { mutableStateOf(false) }
        var restMinutes by rememberSaveable { mutableIntStateOf(20) }
        var trial by rememberSaveable { mutableStateOf(false) }
        val session by remember { vm.ledger.db.journal().watchRest() }.collectAsStateWithLifecycle(null)
        Row(Modifier.fillMaxWidth().glass(tint = Mint).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(actionHint(day.predictedEndEnergy/day.maxEnergy), Modifier.weight(1f),
                fontSize = 13.sp, lineHeight = 18.sp, color = Color(0xFF246650))
            TextButton({ trial = !trial; if (trial) rest = false }) {
                Text(if (trial) "收起" else "试算", color = Color(0xFF116B91))
            }
            if (session == null) TextButton({ restMinutes = 20; rest = !rest; if (rest) trial = false }) {
                Text(if (rest) "收起" else "回血 ›", color = Color(0xFF087054))
            }
        }
        if (trial) EnergyTrial(vm,day,activities,{ trial = false }, timerActive = session != null) { trial = false; restMinutes = it; rest = true }
        if (rest || session != null) RestControls(vm.ledger, initialMinutes = restMinutes) { rest = false }
        // Keep pre-upgrade samples available in history without prompting on the dashboard.
        if (liveReadings.isNotEmpty() || body.pending.isNotEmpty()) BodyRecap(vm, body)
        val quick by vm.tasks.quick.state.collectAsStateWithLifecycle()
        QuickPad(activities.filter { it.isPinnedQuick }.take(6), add, manage, quick) { vm.tasks.recordQuick(it) }
    }
    Panel(compact = true, glass = true) {
        val refreshing by vm.refreshingUsage.collectAsStateWithLifecycle()
        CurveHeader(today == date, rhythm.sleep, openSleep, refreshing, vm::refreshUsage)
        EnergyPlot(day, logs, cutoff)
        HorizontalDivider(thickness = 0.5.dp, color = Border)
        RhythmStrip(vm, date, today == date, rhythm, logs, rules, visits, openSleep)
    }
    GapFinder(vm,date,cutoff,timeline,visits,activities)
    LogList(today == date, logs, rules.associate { it.packageName to it.appLabel }, onEdit) { vm.remove(it.id) }
    sheet?.let { target ->
        val sleep = if (target == "add") rhythm.sleep else logs.find { it.id == target } ?: return@let
        val session = sleep?.let { row -> sessions.find { it.linkedLogId == row.id } }
        SleepSheet(vm, date, today, day, main, cutoff, sleep, session, onEdit) { sheet = null }
    }
}

@Composable
private fun WarmBanner(vm: LedgerViewModel, today: LocalDate, review: () -> Unit) {
    val slot by vm.warmSlot.collectAsStateWithLifecycle()
    val current = slot?.takeIf { it.key.day == today.toString() } ?: return
    key(current) {
        val state by current.state.collectAsStateWithLifecycle()
        val message = (state as? TaskState.Success)?.value
        LaunchedEffect(current) { vm.tasks.generateWarm(current) }
        CompanionBanner(current.key.character.name, message?.text ?: current.key.band.label,
            state is TaskState.Running, { vm.tasks.generateWarm(current, refresh = true) }, review)
        (message?.details ?: (state as? TaskState.Error)?.details)?.let { AiErrorCard(it) }
    }
}

@Composable
internal fun Balance(day: DailyState, count: Int, health: HealthSnapshot? = null, stable: Boolean = false,
                     footer: @Composable () -> Unit = {}) {
    EnergyOverview(day, count, health, stable, footer)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickPad(pins: List<Activity>, add: () -> Unit, manage: (String?) -> Unit,
                     state: TaskState<Posted>, save: (Draft) -> Unit) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val current = pins.find { it.id == selected }
    Panel(Modifier.guideTarget(GuideTargetId.QUICK), compact = true, glass = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("快速记一笔", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            Text("全部活动", color = Blue, fontSize = 13.sp,
                modifier = Modifier.clickable(onClick = add).padding(8.dp))
            Text("管理", color = Pink, fontSize = 13.sp,
                modifier = Modifier.clickable(onClickLabel = "活动管理") { manage(null) }.padding(8.dp))
        }
        if (state is TaskState.Running) Text(state.progressText, color = Blue, fontSize = 13.sp)
        if (state is TaskState.Error) Text(state.details, color = NightPink, fontSize = 13.sp)
        if (pins.isEmpty()) Text("在「我的」置顶常用活动，即可两步记账。", fontSize = 13.sp, color = Sub)
        pins.chunked(3).forEach { group ->
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                group.forEach { a ->
                    ActivityTile(a,a.id == selected,Modifier.weight(1f),state !is TaskState.Running,
                        edit = { manage(a.id) }) { selected = if (selected == a.id) null else a.id }
                }
                repeat(3 - group.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (current != null) key(current.id, current.defaultDurationMin, current.defaultPolarity, current.isDualAttribute) {
            val a = current
            var minutes by rememberSaveable { mutableIntStateOf(a.defaultDurationMin) }
            var polarity by rememberSaveable { mutableStateOf(a.defaultPolarity) }
            if (a.isDualAttribute) {
                Choices(listOf("偏消耗", "偏恢复"), if (polarity == "drain") 0 else 1) {
                    polarity = if (it == 0) "drain" else "restore"
                }
            }
            DurationControls(minutes) { minutes = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                tiers(polarity).forEachIndexed { i, label ->
                    Button(onClick = {
                        save(Draft(a.id, polarity, i + 1, minutes, LocalDateTime.now().minusMinutes(minutes.toLong()),
                            source = "quick_tap"))
                        selected = null
                    }, enabled = state !is TaskState.Running, modifier = Modifier.weight(1f), contentPadding = PaddingValues(6.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = if (polarity == "drain") Pink else Green)) {
                        Text(label)
                    }
                }
            }
        }
    }
}

@Composable
internal fun DurationControls(minutes: Int, change: (Int) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        listOf(-15, -5, 0, 5, 15).forEach { step ->
            val custom = step == 0
            val label = when {
                custom -> "$minutes 分钟 ✎"
                step < 0 -> "−${-step}分"
                else -> "+${step}分"
            }
            val adjusted = QuickDuration.adjust(minutes, step)
            val enabled = custom || adjusted != minutes
            Box(Modifier.weight(if (custom) 2.1f else 1f).clip(RoundedCornerShape(10.dp))
                .background(if (custom) Blush else CanvasBg)
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = if (custom) "自定义时长" else label) {
                    if (custom) editing = true else change(adjusted)
                }.heightIn(min = 46.dp), contentAlignment = Alignment.Center) {
                Text(label, fontWeight = if (custom) FontWeight.Bold else FontWeight.Medium,
                    fontSize = if (custom) 14.sp else 13.sp, textAlign = TextAlign.Center,
                    color = if (!enabled) Muted else if (custom) Pink else Ink)
            }
        }
    }
    if (editing) {
        val focus = remember { FocusRequester() }
        var input by rememberSaveable(stateSaver = TextFieldValue.Saver) {
            val text = minutes.toString()
            mutableStateOf(TextFieldValue(text, TextRange(0, text.length)))
        }
        val value = QuickDuration.parse(input.text)
        fun select(amount: Int) { change(amount); editing = false }
        AlertDialog(onDismissRequest = { editing = false }, title = { Text("自定义时长") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth().focusRequester(focus),
                    singleLine = true, label = { Text("分钟") }, isError = value == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { value?.let(::select) }))
                LaunchedEffect(focus) { focus.requestFocus() }
                Text("请输入 1 至 1440 的整数", color = if (value == null) NightPink else Sub, fontSize = 13.sp)
                listOf(15 to "15分", 30 to "30分", 45 to "45分", 60 to "1小时",
                    90 to "1.5小时", 120 to "2小时").chunked(3).forEach { group ->
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        group.forEach { (amount, label) ->
                            FilterChip(value == amount, onClick = { select(amount) },
                                label = { Text(label, fontSize = 12.sp) }, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }, confirmButton = {
            TextButton(enabled = value != null, onClick = { value?.let(::select) }) { Text("确定") }
        }, dismissButton = { TextButton(onClick = { editing = false }) { Text("取消") } })
    }
}
