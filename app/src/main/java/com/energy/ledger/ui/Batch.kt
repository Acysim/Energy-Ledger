package com.energy.ledger.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import java.time.LocalDateTime

@Serializable
private data class ReviewItem(
    val item: ParsedItem,
    val checked: Boolean = item.code.isNotEmpty(),
    val minutes: String = item.minutes.toString(),
    val start: String = item.start
) {
    val duration get() = minutes.toIntOrNull()?.takeIf { it in 1..1440 }
    fun matches(activity: Activity?) = activity != null &&
        (activity.isDualAttribute || activity.defaultPolarity == item.polarity)
}

private val rowsSaver = listSaver<SnapshotStateList<ReviewItem>, String>(
    save = { rows -> rows.map { Json.encodeToString(it) } },
    restore = { rows -> rows.map { Json.decodeFromString<ReviewItem>(it) }.toMutableStateList() }
)

@Composable
fun BatchForm(vm: LedgerViewModel, activities: List<Activity>, cutoff: Int) {
    val tasks = vm.tasks
    val input by tasks.batchInput.collectAsStateWithLifecycle()
    val state by tasks.batch.state.collectAsStateWithLifecycle()
    val write by tasks.batchWrite.state.collectAsStateWithLifecycle()
    val parsed = (state as? TaskState.Success)?.value
    val parsing = state is TaskState.Running
    val saving = write is TaskState.Running
    val settings by vm.prefs.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    Panel {
        SectionTitle("描述做过的事", if (settings.hasKey) "AI 解析" else "本地解析")
        OutlinedTextField(
            value = input, onValueChange = tasks::editInput,
            placeholder = { Text("上午学了两小时数学很累，午睡半小时回血一般，晚上跑步 40 分钟很爽") },
            modifier = Modifier.fillMaxWidth(), enabled = !parsing && !saving,
            minLines = 3, maxLines = 6, shape = RoundedCornerShape(12.dp)
        )
        Text(if (settings.hasKey) "解析会发送这段文字和活动库到已配置的接口。失败时自动转为本地解析。"
             else "用逗号或换行分隔多项活动。可在「我的」配置 AI 接口。",
             color = Sub, fontSize = 12.sp)
        Button(
            onClick = {
                focus.clearFocus()
                tasks.parse(activities, cutoff)
            },
            enabled = input.isNotBlank() && !parsing && !saving && parsed == null,
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (parsing) "正在解析…" else if (parsed != null) "已解析，请核对" else "解析活动") }
    }
    (state as? TaskState.Error)?.let { AiErrorCard(it.details) }
    (write as? TaskState.Error)?.let { Text(it.details, color = Orange) }
    val result = parsed ?: return
    val rows = key(result.batch.id) {
        rememberSaveable(saver = rowsSaver) { result.items.map { ReviewItem(it) }.toMutableStateList() }
    }
    val byCode = remember(activities) { activities.associateBy { it.code } }
    val selected = rows.filter { it.checked }
    val label = if (result.batch.modelName == "local_rule") "本地规则" else result.batch.modelName
    result.details?.let {
        AiErrorCard(it)
        OutlinedButton(onClick = { tasks.parse(activities, cutoff) }, enabled = !saving && settings.hasKey) {
            Text("用当前模型重新解析")
        }
    }
    Text("$label · 请核对估算时间、时长和感受", color = Sub, fontSize = 13.sp)
    rows.forEachIndexed { index, row ->
        ReviewCard(row, activities, byCode[row.item.code], cutoff) { if (!saving) rows[index] = it }
    }
    Button(
        enabled = selected.isNotEmpty() && !saving &&
            selected.all { it.duration != null && it.matches(byCode[it.item.code]) },
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            focus.clearFocus()
            val items = selected.map { row ->
                row.item.copy(minutes = requireNotNull(row.duration), start = row.start)
            }
            tasks.confirm(result, items, byCode)
        }
    ) { Text(if (saving) "正在入账…" else "确认入账（${selected.size} 笔）") }
}

@Composable
private fun ReviewCard(
    row: ReviewItem, activities: List<Activity>, activity: Activity?, cutoff: Int,
    update: (ReviewItem) -> Unit
) {
    val item = row.item
    var menu by remember { mutableStateOf(false) }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(row.checked, { update(row.copy(checked = it)) }, enabled = row.checked || activity != null)
            Box(Modifier.weight(1f)) {
                TextButton({ menu = true }) {
                    Text((activity?.name ?: "选择活动") + " ▾", fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    activities.forEach { a ->
                        DropdownMenuItem(text = { Text(a.name) }, onClick = {
                            update(row.copy(item = item.copy(code = a.code, name = a.name,
                                polarity = a.defaultPolarity), checked = true))
                            menu = false
                        })
                    }
                }
            }
            MinutesInput(row.minutes, "分钟", Modifier.width(88.dp)) { update(row.copy(minutes = it)) }
        }
        if (activity == null) {
            Text("「${item.name}」未匹配，请选择活动或略过。", color = Orange, fontSize = 13.sp)
        } else if (!row.matches(activity)) {
            Text("活动极性已改变，请重新选择活动或略过。", color = Orange, fontSize = 13.sp)
        } else if (row.checked) {
            val start = LocalDateTime.parse(row.start)
            StartPicker(start) { update(row.copy(start = it.toString())) }
            val duration = row.duration
            if (duration == null) Text("请输入 1 至 1440 分钟", color = Orange, fontSize = 13.sp)
            else DatePreview(start, duration, activity.durationCurveType == "sleep_cap", cutoff)
            if (activity.isDualAttribute) {
                Choices(listOf("偏消耗", "偏恢复"), if (item.polarity == "drain") 0 else 1) {
                    update(row.copy(item = item.copy(polarity = if (it == 0) "drain" else "restore")))
                }
            }
            Choices(tiers(item.polarity), item.tier - 1) {
                update(row.copy(item = item.copy(tier = it + 1)))
            }
        }
    }
}
