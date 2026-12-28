package com.energy.ledger.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LogSearch(vm: LedgerViewModel, today: LocalDate, logs: List<EnergyLog>, open: (LocalDate) -> Unit) {
    val rules by vm.rules.collectAsStateWithLifecycle()
    val catalog by vm.activities.collectAsStateWithLifecycle()
    val labels = remember(rules) { rules.associate { it.packageName to it.appLabel } }
    val names = remember(catalog) { catalog.associate { it.id to it.name } }
    var query by rememberSaveable { mutableStateOf("") }
    var window by rememberSaveable { mutableStateOf(LogWindow.ALL) }
    var change by rememberSaveable { mutableStateOf(LogChange.ALL) }
    var page by rememberSaveable(query, window, change) { mutableIntStateOf(0) }
    var expanded by rememberSaveable(query, window, change, page) { mutableStateOf<String?>(null) }
    val focus = LocalFocusManager.current
    val scroll = LocalPageScroll.current
    val scope = rememberCoroutineScope()
    val text = query.trim()
    val range = window
    val filter = change
    val result by loadedState<LogMatches?>(null, logs, today, text, range, filter, labels, names) {
        withContext(Dispatchers.Default) {
            searchLogs(logs, today, System.currentTimeMillis(), text, range, filter, labels, names)
        }
    }
    OutlinedTextField(query, { query = it.take(80) }, modifier = Modifier.fillMaxWidth(),
        placeholder = { Text("日期、活动、备注、来源或 App", fontSize = 13.sp) },
        leadingIcon = { Symbol(Mark.Search, BlueInk) },
        trailingIcon = if (query.isNotEmpty()) { { TextButton({ query = "" }) { Text("清除") } } } else null,
        singleLine = true, shape = CardShape,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Color.White.copy(.84f),
            focusedContainerColor = Color.White, unfocusedBorderColor = Color.White, focusedBorderColor = Pink))
    Choices(LogWindow.entries.map { it.title }, window.ordinal) {
        window = LogWindow.entries[it]
        focus.clearFocus()
    }
    Choices(LogChange.entries.map { it.title }, change.ordinal) {
        change = LogChange.entries[it]
        focus.clearFocus()
    }
    val found = result
    if (found == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    if (found.rows.isEmpty()) {
        Panel(glass = true) {
            if (text.isNotEmpty() || window != LogWindow.ALL || change != LogChange.ALL) {
                Text("没有符合条件的流水", fontWeight = FontWeight.SemiBold)
                Text("试试更短的关键词，或扩大日期范围。", color = Sub, fontSize = 13.sp)
                TextButton({
                    query = ""
                    window = LogWindow.ALL
                    change = LogChange.ALL
                    focus.clearFocus()
                }) { Text("清空筛选") }
            } else Text("记下第一笔后，就能在这里查找过去的活动。", color = Sub)
        }
        return
    }
    val index = page.coerceIn(0, found.pages - 1)
    Panel(compact = true, glass = true) {
        Text("共 ${found.rows.size} 笔 · 累计 ${logDuration(found.minutes)}", fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Total("消耗", found.drain, CoralInk, Blush, Modifier.weight(1f))
            Total("恢复", found.restore, MintInk, Mint, Modifier.weight(1f))
        }
        Text("按逻辑日和实际精力变动统计。多个关键词用空格隔开。", color = Sub, fontSize = 12.sp,
            lineHeight = 17.sp)
    }
    found.page(index).groupBy { it.logicalDate }.forEach { (date, rows) ->
        Panel(compact = true, glass = true) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(date, Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                TextButton({ focus.clearFocus(); open(LocalDate.parse(date)) }) {
                    Text("当天复盘 ›", fontSize = 13.sp, color = BlueInk)
                }
            }
            rows.forEach { log ->
                HorizontalDivider(color = Border, thickness = .5.dp)
                LogMatchRow(log, labels[log.packageName], names[log.activityId], expanded == log.id,
                    toggle = {
                        focus.clearFocus()
                        expanded = if (expanded == log.id) null else log.id
                    }, showDay = {
                        vm.selected.value = LocalDate.parse(date).takeUnless { it == today }
                        vm.destination.value = 0
                    })
            }
        }
    }
    if (found.pages > 1) {
        fun move(target: Int) {
            focus.clearFocus()
            page = target
            scope.launch { scroll?.scrollTo(0) }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ move(index - 1) }, enabled = index > 0) { Text("‹ 上一页") }
            Text("${index + 1} / ${found.pages}", fontSize = 13.sp, color = Sub)
            TextButton({ move(index + 1) }, enabled = index + 1 < found.pages) { Text("下一页 ›") }
        }
    }
}

private fun logDuration(minutes: Long): String = when {
    minutes < 60 -> "${minutes} 分钟"
    minutes % 60 == 0L -> "${minutes / 60} 小时"
    else -> "${minutes / 60} 小时 ${minutes % 60} 分"
}

@Composable
private fun Total(label: String, value: Double, ink: Color, fill: Color, modifier: Modifier) {
    Column(modifier.background(fill, RoundedCornerShape(14.dp)).padding(vertical = 8.dp, horizontal = 12.dp)) {
        Text(label, color = ink, fontSize = 12.sp)
        Text(number(value), fontSize = 19.sp, color = ink, fontWeight = FontWeight.Bold)
    }
}

private val logTime = DateTimeFormatter.ofPattern("HH:mm")
private val logDateTime = DateTimeFormatter.ofPattern("M/d HH:mm")

@Composable
private fun LogMatchRow(log: EnergyLog, app: String?, currentName: String?, expanded: Boolean,
                        toggle: () -> Unit, showDay: () -> Unit) {
    val tint = when {
        log.deltaEnergy < 0 -> CoralInk
        log.deltaEnergy > 0 -> MintInk
        else -> Sub
    }
    val name = app?.takeIf { it.isNotBlank() } ?: log.activityNameSnapshot
    val start = log.startedAt.localTime()
    val source = log.sourceTitle() + if (log.isUserOverridden) " · 已修正" else ""
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
        .clickable(onClickLabel = if (expanded) "收起详情" else "展开流水详情", onClick = toggle)
        .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(7.dp).background(tint, CircleShape))
        Column(Modifier.weight(1f)) {
            Text(name, color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
            Text("${start.format(logTime)} · ${minuteLabel(log.durationMin)} · $source", color = Sub,
                fontSize = 12.sp, lineHeight = 17.sp)
            if (log.note.isNotBlank()) Text(log.note, color = BlueInk, fontSize = 12.sp, lineHeight = 17.sp,
                maxLines = if (expanded) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
        }
        Text((if (log.deltaEnergy > 0) "+" else "") + number(log.deltaEnergy),
            color = tint, fontWeight = FontWeight.Bold)
        Text(if (expanded) "收起" else "详情", fontSize = 12.sp, color = BlueInk)
    }
    if (expanded) {
        Column(Modifier.fillMaxWidth().background(CanvasBg, RoundedCornerShape(12.dp)).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val end = log.endedAt.localTime()
            Text("${start.format(logDateTime)} — ${end.format(logDateTime)}", color = Ink, fontSize = 13.sp)
            if (name != log.activityNameSnapshot) Text("活动 · ${log.activityNameSnapshot}", fontSize = 13.sp)
            if (currentName != null && currentName != log.activityNameSnapshot) {
                Text("现用名 · $currentName", color = Sub, fontSize = 13.sp)
            }
            Text("精力 ${number(log.energyBefore)} → ${number(log.energyAfter)}", color = Sub, fontSize = 13.sp)
            TextButton(showDay, Modifier.align(Alignment.End)) { Text("查看当天流水 ›", color = BlueInk) }
        }
    }
}
