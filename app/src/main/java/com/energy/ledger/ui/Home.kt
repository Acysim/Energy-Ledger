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
    val date by vm.date.collectAsStateWithLifecycle()
    val today by vm.today.collectAsStateWithLifecycle()
    val day by vm.daily.collectAsStateWithLifecycle()
    val rules by vm.rules.collectAsStateWithLifecycle()
    val zone = ZoneId.systemDefault()
    val rows by key(date, zone) {
        remember(vm, date, zone) {
            vm.dao.observeDashboard(date.toString(), date.atStartOfDay(zone).toInstant().toEpochMilli(),
                date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
        }.collectAsStateWithLifecycle(initialValue = null)
    }
    val visits by key(date, zone) {
        remember(vm, date, zone) {
            vm.dao.observeVisits(date.toString(), date.atStartOfDay(zone).toInstant().toEpochMilli(),
                date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
        }.collectAsStateWithLifecycle(emptyList())
    }
    val sessions by key(date) {
        remember(vm, date) { vm.dao.observeSleepSessions(date.toString()) }
            .collectAsStateWithLifecycle(emptyList())
    }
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
        Text(clockText(cutoff) + " 日切", Modifier.glass(
            shape = CircleShape,
            surfaceAlpha = 0.64f,
            blurRadius = 10.dp,
            refractionHeight = 7.dp,
            refractionAmount = 12.dp,
            shadow = LiquidSoftShadow
        ).padding(horizontal = 10.dp, vertical = 5.dp), color = Sub, fontSize = 12.sp)
    }
    if (bubble && today == date) WarmBanner(vm, today, review)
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
    Balance(day, logs.size) {
        if (today == date && check != null) {
            val (session, row) = check
            SleepCheckPill(session, row, { sheet = row.id }) {
                vm.runAction { vm.ledger.confirmSleep(row); vm.notifyUser("已确认睡眠记录") }
            }
        }
        (replay as? TaskState.Running)?.let { Text(it.progressText, color = Blue, fontSize = 13.sp) }
    }
    if (today == date) {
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
internal fun Balance(day: DailyState, count: Int, footer: @Composable () -> Unit = {}) {
    val remaining = day.predictedEndEnergy
    val pct = (remaining / day.maxEnergy).coerceIn(0.0, 1.0)
    val color = if (pct < .35) NightPink else Pink
    val net = day.totalRestore - day.totalDrain
    Panel(compact = true, glass = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column {
                Text("剩余精力", fontSize = 14.sp, color = Sub)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(number(remaining), fontSize = 39.sp, fontWeight = FontWeight.Bold, color = color)
                    Text(" / " + number(day.maxEnergy), Modifier.padding(bottom = 5.dp), fontSize = 18.sp, color = Sub)
                }
            }
            Spacer(Modifier.weight(1f))
            Text(if (count == 0) "等待第一笔" else if (pct >= .8) "精力充沛" else if (pct >= .35) "节奏平稳" else "需要休息",
                Modifier.background(Blush, CircleShape).padding(horizontal = 12.dp, vertical = 6.dp),
                color = color, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        }
        Box(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape).background(CanvasBg)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(pct.toFloat()).clip(CircleShape)
                .background(Brush.horizontalGradient(listOf(Blue, SleepBlue, Pink))))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            listOf(Triple("消耗", number(day.totalDrain), Pink), Triple("恢复", number(day.totalRestore), Green),
                Triple("净结余", (if (net > 0) "+" else "") + number(net), Ink)).forEachIndexed { index, (name, value, tint) ->
                if (index > 0) VerticalDivider(Modifier.height(24.dp), color = Border)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(name, color = Sub, fontSize = 12.sp)
                    Text(value, fontSize = 17.sp, color = tint, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        footer()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickPad(pins: List<Activity>, add: () -> Unit, manage: (String?) -> Unit,
                     state: TaskState<Posted>, save: (Draft) -> Unit) {
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val current = pins.find { it.id == selected }
    Panel(compact = true, glass = true) {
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
                    val tint = if (a.defaultPolarity == "drain") Pink else Green
                    val bg = if (a.defaultPolarity == "drain") Blush else Mint
                    val active = a.id == selected
                    val shape = RoundedCornerShape(14.dp)
                    Column(Modifier.weight(1f).clip(shape).background(bg)
                        .border(1.dp, if (active) tint else Color.Transparent, shape)
                        .combinedClickable(onLongClickLabel = "编辑活动", onLongClick = { manage(a.id) },
                            onClick = { selected = if (active) null else a.id })
                        .padding(vertical = 5.dp, horizontal = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(6.dp).background(tint, CircleShape))
                            Spacer(Modifier.width(5.dp))
                            Text(a.name, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Text("${a.defaultDurationMin} 分钟", color = Sub, fontSize = 11.sp)
                    }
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
private fun DurationControls(minutes: Int, change: (Int) -> Unit) {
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
