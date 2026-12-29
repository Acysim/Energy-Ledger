package com.energy.ledger.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.energy.ledger.data.Activity
import com.energy.ledger.data.Draft
import com.energy.ledger.data.EnergyLog
import com.energy.ledger.data.localTime
import com.energy.ledger.data.protectedSleep
import com.energy.ledger.domain.EnergyEngine
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private val hourMinute = DateTimeFormatter.ofPattern("HH:mm")
private val dayAndTime = DateTimeFormatter.ofPattern("M月d日 HH:mm")
private val polarities = listOf("drain", "restore")

private fun justEnded(minutes: Int) =
    LocalDateTime.now().withSecond(0).withNano(0).minusMinutes(minutes.toLong())

@Composable
fun ManualForm(
    catalog: List<Activity>,
    cutoff: Int,
    editing: EnergyLog?,
    onSave: (Draft) -> Unit,
    onAdd: (Activity) -> Unit,
    appLabel: String? = null,
    onIgnore: ((EnergyLog, Boolean) -> Unit)? = null,
    onCancel: () -> Unit,
) {
    val activities = catalog.filterNot { it.isArchived }
    val initial = if (editing == null) activities.firstOrNull() ?: return
        else activities.find { it.id == editing.activityId } ?: return
    val screen = editing?.source == "auto_screen_time"
    val automatic = editing?.source?.startsWith("auto_") == true
    val key = editing?.id
    var selectedId by rememberSaveable(key) { mutableStateOf(initial.id) }
    var polarity by rememberSaveable(key) { mutableStateOf(editing?.polarity ?: initial.defaultPolarity) }
    var minutes by rememberSaveable(key) {
        mutableStateOf((editing?.durationMin ?: initial.defaultDurationMin).toString())
    }
    var start by rememberSaveable(key) {
        mutableStateOf(editing?.startedAt?.localTime() ?: justEnded(initial.defaultDurationMin))
    }
    var wake by rememberSaveable(key) { mutableStateOf(editing?.endedAt?.localTime() ?: justEnded(0)) }
    var awake by rememberSaveable(key) {
        mutableLongStateOf(if (editing == null) 0L else
            ((editing.endedAt - editing.startedAt) / 60_000 - editing.durationMin).coerceAtLeast(0))
    }
    var fixedTime by rememberSaveable(key) { mutableStateOf(editing != null) }
    var tier by rememberSaveable(key) { mutableIntStateOf(editing?.feedbackTier ?: 2) }
    var note by rememberSaveable(key) { mutableStateOf(editing?.note.orEmpty()) }
    var adding by rememberSaveable(key) { mutableStateOf(false) }
    var ignoreApp by rememberSaveable(key) { mutableStateOf<Boolean?>(null) }
    val current = activities.find { it.id == selectedId }
    val duration = minutes.toIntOrNull()?.takeIf { it in 1..1440 }
    val focus = LocalFocusManager.current
    val sleepEdit = automatic && editing?.activityId == selectedId && current?.protectedSleep == true
    val zone = ZoneId.systemDefault()
    fun elapsed() = ChronoUnit.MINUTES.between(start.atZone(zone), wake.atZone(zone))
    val span = elapsed()
    val valid = duration != null && (!sleepEdit || span in duration.toLong()..1440L)
    val endTime = when {
        sleepEdit -> wake
        // Preserve short breaks in a merged screen span when editing just the feeling or note.
        screen && start == editing.startedAt.localTime() && duration == editing.durationMin &&
            span >= editing.durationMin -> wake
        else -> null
    }

    fun adjustSleep() {
        if (sleepEdit && elapsed() in 1L..1440L) {
            minutes = (elapsed() - awake).coerceAtLeast(1L).toString()
        }
    }

    fun adjustDuration(value: String) {
        minutes = value
        val amount = value.toLongOrNull() ?: return
        if (sleepEdit && amount in 1L..span) awake = span - amount
    }

    fun select(item: Activity) {
        if (item.id == selectedId) return
        selectedId = item.id
        polarity = item.defaultPolarity
        if (editing == null) {
            minutes = item.defaultDurationMin.toString()
            if (!fixedTime) start = justEnded(item.defaultDurationMin)
        }
    }

    Panel {
        if (automatic) {
            Text(when {
                screen -> "自动 · 屏幕时间"
                editing?.source?.startsWith("auto_health_") == true -> "来自系统健康"
                else -> "自动 · 睡眠识别"
            },
                Modifier.background(Sky, RoundedCornerShape(9.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
                fontSize = 13.sp, color = Blue)
            if (screen) Text(appLabel ?: editing?.packageName ?: initial.name, fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("保存后以本次修改为准，后续自动同步会跳过这条记录。", fontSize = 13.sp, color = Sub)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(if (editing == null) "选择活动" else "编辑流水", fontWeight = FontWeight.SemiBold,
                    fontSize = 17.sp, color = Ink, modifier = Modifier.weight(1f))
                TextButton(onClick = { adding = true }) { Text("＋ 自定义活动") }
            }
            ActivityGrid(activities, { it.id == selectedId }, onPick = ::select)
            val sleep = activities.find { it.durationCurveType == "sleep_cap" }
            if (sleep != null) {
                TextButton(onClick = {
                    select(sleep)
                    minutes = sleep.defaultDurationMin.toString()
                    start = LocalDate.now().minusDays(1).atTime(23, 0)
                    wake = start.plusMinutes(sleep.defaultDurationMin.toLong())
                    awake = 0
                    fixedTime = true
                }) { Text("补记昨晚${sleep.name}  ·  23:00 开始", color = Blue) }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionTitle(if (sleepEdit) "入睡时间" else "开始时间", current?.name.orEmpty())
            StartPicker(start) {
                start = it
                fixedTime = true
                adjustSleep()
            }
            if (sleepEdit) {
                SectionTitle("醒来时间")
                StartPicker(wake) {
                    wake = it
                    adjustSleep()
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val label = when {
                    sleepEdit -> "净睡眠（分钟）"
                    screen -> "有效时长（分钟）"
                    else -> "时长（分钟）"
                }
                MinutesInput(minutes, label, Modifier.weight(1f), ::adjustDuration)
                for (step in listOf(-15, 15)) {
                    OutlinedButton(
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        onClick = {
                            val max = if (sleepEdit) span.coerceIn(1L, 1440L).toInt() else 1440
                            adjustDuration(((minutes.toIntOrNull() ?: 0) + step).coerceIn(1, max).toString())
                        }
                    ) { Text(if (step > 0) "＋15" else "－15") }
                }
            }
            when {
                sleepEdit && span !in 1L..1440L ->
                    Text("醒来时间应在入睡后 1 分钟至 24 小时内。", color = Orange, fontSize = 13.sp)
                duration == null -> Text("请输入 1 至 1440 分钟", color = Orange, fontSize = 13.sp)
                sleepEdit && duration > span ->
                    Text("净睡眠不能超过这段时间的 $span 分钟。", color = Orange, fontSize = 13.sp)
                else -> {
                    if (sleepEdit) Text("共 $span 分钟，已扣除中途清醒 ${span - duration} 分钟。", color = Sub, fontSize = 13.sp)
                    DatePreview(start, duration, current?.durationCurveType == "sleep_cap", cutoff, endTime)
                }
            }
            if (screen || current?.isDualAttribute == true) {
                Choices(listOf("偏消耗", "偏恢复"), polarities.indexOf(polarity)) {
                    polarity = polarities[it]
                }
            }
            SectionTitle("实际感受", if (polarity == "restore") "恢复" else "消耗")
            Choices(tiers(polarity), tier - 1) { tier = it + 1 }
            OutlinedTextField(
                value = note, onValueChange = { note = it },
                label = { Text("备注（可选）") }, maxLines = 4,
                shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (editing != null) OutlinedButton(onClick = onCancel) { Text("取消") }
                Button(
                    modifier = Modifier.weight(1f),
                    enabled = valid && current != null,
                    onClick = {
                        if (valid && current != null) {
                            focus.clearFocus()
                            onSave(Draft(current.id, polarity, tier, duration, start, note.trim(), wakeTime = endTime))
                        }
                    }
                ) { Text(if (editing == null) "记入账本" else "保存修改") }
            }
            if (screen && onIgnore != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { ignoreApp = false }) { Text("忽略此条", color = Sub) }
                    if (editing.packageName != null) TextButton(onClick = { ignoreApp = true }) {
                        Text("以后不再自动导入该 App", color = Orange)
                    }
                }
                ignoreApp?.let { future ->
                    AlertDialog(
                        onDismissRequest = { ignoreApp = null },
                        title = { Text(if (future) "忽略这个应用？" else "忽略这条记录？") },
                        text = { Text(if (future) "移除本条记录，并停止导入此应用。可在 App 规则管理中重新开启。"
                            else "移除本条记录并重新计算当天精力。自动同步不会再导入这一条。") },
                        confirmButton = { TextButton(onClick = {
                            ignoreApp = null
                            onIgnore(editing, future)
                        }) { Text("确认忽略") } },
                        dismissButton = { TextButton(onClick = { ignoreApp = null }) { Text("取消") } }
                    )
                }
            }
        }
    }
    if (adding) {
        ActivityEditor(null, catalog, 0, 0, onDismiss = { adding = false },
            onSave = { item, _ ->
                onAdd(item)
                select(item)
                adding = false
            })
    }
}

@Composable
internal fun StartPicker(start: LocalDateTime, onPick: (LocalDateTime) -> Unit) {
    val context = LocalContext.current
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(
            onClick = {
                DatePickerDialog(context, { _, year, month, day ->
                    onPick(LocalDate.of(year, month + 1, day).atTime(start.toLocalTime()))
                }, start.year, start.monthValue - 1, start.dayOfMonth).show()
            },
            shape = RoundedCornerShape(10.dp), color = CanvasBg, modifier = Modifier.weight(1.4f)
        ) {
            Text(start.toLocalDate().toString(), Modifier.padding(vertical = 13.dp),
                textAlign = TextAlign.Center, color = Ink)
        }
        Surface(
            onClick = {
                TimePickerDialog(context, { _, hour, minute ->
                    onPick(start.toLocalDate().atTime(hour, minute))
                }, start.hour, start.minute, true).show()
            },
            shape = RoundedCornerShape(10.dp), color = CanvasBg, modifier = Modifier.weight(1f)
        ) {
            Text(start.format(hourMinute), Modifier.padding(vertical = 13.dp),
                textAlign = TextAlign.Center, color = Ink)
        }
    }
}

@Composable
internal fun DatePreview(
    start: LocalDateTime, minutes: Int, sleep: Boolean, cutoff: Int, actualEnd: LocalDateTime? = null
) {
    val zoned = start.atZone(ZoneId.systemDefault())
    val end = actualEnd?.atZone(zoned.zone)?.toLocalDateTime() ?: zoned.plusMinutes(minutes.toLong()).toLocalDateTime()
    val date = EnergyEngine.logicalDate(zoned.toLocalDateTime(), end, sleep, cutoff)
    val crosses = EnergyEngine.crossesCutoff(zoned.toLocalDateTime(), end, cutoff)
    Column(
        Modifier.fillMaxWidth().background(if (crosses) Sky else CanvasBg, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text("${end.format(dayAndTime)} 结束  ·  计入 $date", fontSize = 13.sp, color = Sub)
        if (sleep || crosses) {
            val hint = if (sleep) "主睡眠按醒来时的逻辑日计算精力上限"
            else "跨过 ${clockText(cutoff)} 日切，按开始时间归账"
            Text(hint, fontSize = 12.sp, color = Blue)
        }
    }
}

@Composable
internal fun MinutesInput(value: String, label: String, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = { if (it.length <= 4 && it.all(Char::isDigit)) onChange(it) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true, label = { Text(label, maxLines = 1, fontSize = 12.sp) },
        shape = RoundedCornerShape(12.dp), modifier = modifier
    )
}

@Composable
private fun ActivityGrid(
    activities: List<Activity>,
    selected: (Activity) -> Boolean,
    onPick: (Activity) -> Unit,
) {
    Column(Modifier.selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        activities.chunked(3).forEach { group ->
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                for (item in group) {
                    val chosen = selected(item)
                    val action = Modifier.selectable(chosen, role = Role.RadioButton) { onPick(item) }
                    Text(
                        item.name, modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                            .background(if (chosen) Blush else CanvasBg).then(action)
                            .padding(horizontal = 3.dp, vertical = 12.dp),
                        textAlign = TextAlign.Center, fontSize = 13.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (chosen) Pink else Ink,
                        fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
                repeat(3 - group.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
