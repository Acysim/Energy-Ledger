package com.energy.ledger.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*

@Composable
fun ActivityManager(vm: LedgerViewModel, initialId: String?, onBack: () -> Unit) {
    val all by remember(vm) { vm.ledger.catalog.observeAll() }.collectAsStateWithLifecycle(emptyList())
    var query by rememberSaveable { mutableStateOf("") }
    var editorId by rememberSaveable(initialId) { mutableStateOf(initialId) }
    var archivedOpen by rememberSaveable { mutableStateOf(false) }
    var reset by rememberSaveable { mutableStateOf(false) }
    val active = all.filterNot { it.isArchived }
    val pinned = active.filter { it.isPinnedQuick }
    val needle = query.trim()
    fun matches(a: Activity) = a.name.contains(needle, ignoreCase = true) ||
        (!a.isBuiltin && a.category != "custom" && a.category.contains(needle, ignoreCase = true))
    val visible = active.filter(::matches)
    val archived = all.filter { it.isArchived && matches(it) }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        Text("活动管理", Modifier.weight(1f), fontSize = 21.sp, fontWeight = FontWeight.Bold)
        TextButton(onClick = { editorId = "" }) {
            Icon(Icons.Default.Add, null)
            Text("新增活动")
        }
    }
    OutlinedTextField(
        query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, shape = CardShape,
        placeholder = { Text("搜索活动名称或自定义分类") },
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = {
            if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "清空搜索") }
        }
    )
    if (visible.isEmpty() && archived.isEmpty() && needle.isNotEmpty()) {
        Text("没有匹配的活动", fontSize = 14.sp, color = Sub)
    }
    for (quick in listOf(true, false)) {
        val group = visible.filter { it.isPinnedQuick == quick }
        if (group.isEmpty() && !(quick && needle.isEmpty())) continue
        Panel(compact = true) {
            SectionTitle(if (quick) "首页快捷活动" else "其他活动",
                if (quick) "${pinned.size} / 6" else "${group.size} 项")
            if (group.isEmpty()) Text("编辑活动可将它置顶到首页。", color = Sub, fontSize = 13.sp)
            group.forEachIndexed { index, a ->
                key(a.id) {
                    if (index != 0) HorizontalDivider(color = Border)
                    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "编辑${a.name}") { editorId = a.id },
                        verticalAlignment = Alignment.CenterVertically) {
                        ActivityLabel(a, Modifier.weight(1f))
                        if (quick && needle.isEmpty() && !a.protectedSleep) {
                            val position = pinned.indexOfFirst { it.id == a.id }
                            IconButton(enabled = position > 0, onClick = {
                                vm.runAction { vm.ledger.moveActivity(a.id, -1) }
                            }) { Icon(Icons.Default.KeyboardArrowUp, "上移${a.name}") }
                            IconButton(enabled = position < pinned.lastIndex, onClick = {
                                vm.runAction { vm.ledger.moveActivity(a.id, 1) }
                            }) { Icon(Icons.Default.KeyboardArrowDown, "下移${a.name}") }
                        }
                        Text("编辑", Modifier.padding(8.dp), color = Blue, fontSize = 14.sp)
                    }
                }
            }
        }
    }
    Panel(compact = true) {
        val expanded = archivedOpen || needle.isNotEmpty()
        Row(Modifier.fillMaxWidth().clickable(enabled = needle.isEmpty()) { archivedOpen = !archivedOpen }
            .heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("已归档活动（${archived.size}）", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            if (needle.isEmpty()) Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                if (expanded) "收起" else "展开")
        }
        if (expanded) {
            if (archived.isEmpty()) Text("暂无归档记录", fontSize = 13.sp, color = Sub)
            archived.forEach { a ->
                HorizontalDivider(color = Border)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ActivityLabel(a, Modifier.weight(1f))
                    TextButton(onClick = {
                        vm.runAction {
                            vm.ledger.restoreActivity(a.id)
                            vm.notifyUser("已恢复「${a.name}」")
                        }
                    }) { Text("恢复") }
                }
            }
        }
    }
    TextButton(onClick = { reset = true }) { Text("恢复默认预设名称", color = Sub) }
    if (reset) AlertDialog(
        onDismissRequest = { reset = false },
        title = { Text("恢复默认预设名称？") },
        text = { Text("所有预设活动将恢复原名。自定义活动和历史流水的名称保持不变。") },
        confirmButton = { TextButton(onClick = {
            reset = false
            vm.runAction {
                vm.ledger.resetNames()
                vm.notifyUser("已恢复默认预设名称")
            }
        }) { Text("恢复原名") } },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("取消") } }
    )

    val id = editorId ?: return
    val selected = active.firstOrNull { it.id == id }
    // An empty ID explicitly opens creation. A stale ID must never become a new activity.
    if (id.isNotEmpty() && selected == null) return
    val counts by key(id) {
        produceState<Pair<Int, Int>?>(null, id) {
            value = if (selected == null) 0 to 0 else with(vm.ledger.catalog) {
                historyCount(id) to ruleCount(id)
            }
        }
    }
    val (history, rules) = counts ?: return
    key(id) {
        var confirming by rememberSaveable { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        fun submit(action: suspend () -> String) {
            if (busy) return
            busy = true
            vm.runAction {
                try {
                    vm.notifyUser(action())
                    query = ""
                } finally {
                    busy = false
                    editorId = null
                }
            }
        }
        ActivityEditor(selected, all, history, rules,
            onDismiss = { if (!busy) editorId = null },
            onSave = { updated, sync ->
                submit {
                    vm.ledger.saveActivity(updated, sync)
                    if (selected == null) "已新增「${updated.name}」" else "活动已更新"
                }
            },
            onRemove = { confirming = true }
        )
        if (confirming && selected != null && !selected.protectedSleep) {
            val hardDelete = ActivityPolicy.removal(selected, history, rules) == Removal.DELETE
            val fallback = if (rules > 0) remember(all, id) { ActivityPolicy.fallback(all, id).name } else null
            val verb = if (hardDelete) "永久删除" else "归档"
            AlertDialog(
                onDismissRequest = { confirming = false },
                title = { Text("$verb「${selected.name}」？") },
                text = {
                    Text(if (hardDelete) "这项自定义活动没有流水或 App 规则引用。删除后无法恢复。"
                    else buildString {
                        append("保留 $history 笔历史流水和学习记录，隐藏快捷入口。可在「已归档活动」中恢复。")
                        if (fallback != null) append("\n\n$rules 条 App 规则将改绑到「$fallback」。恢复活动后不会自动改回。")
                    })
                },
                confirmButton = { TextButton(enabled = !busy, onClick = {
                    submit {
                        if (vm.ledger.removeActivity(id, rules, history)) "活动已永久删除" else "活动已归档"
                    }
                }) { Text("确认$verb", color = Orange) } },
                dismissButton = { TextButton(onClick = { confirming = false }) { Text("取消") } }
            )
        }
    }
}

@Composable
private fun ActivityLabel(a: Activity, modifier: Modifier) {
    Column(modifier.padding(vertical = 7.dp)) {
        Text(a.name, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.Medium)
        val kind = when {
            a.protectedSleep -> "核心预设"
            a.isBuiltin -> "预设"
            a.category == "custom" -> "自定义"
            else -> a.category
        }
        val polarity = if (a.defaultPolarity == "drain") "消耗" else "恢复"
        val track = if (a.isDualAttribute) "双属性 · 默认$polarity" else polarity
        Text("${a.defaultDurationMin} 分钟 · $track · $kind", maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = Sub, fontSize = 12.sp)
    }
}

@Composable
internal fun ActivityEditor(
    activity: Activity?, activities: List<Activity>, history: Int, rules: Int,
    onDismiss: () -> Unit, onSave: (Activity, Boolean) -> Unit, onRemove: (() -> Unit)? = null
) {
    val sleep = activity?.protectedSleep == true
    var name by rememberSaveable { mutableStateOf(activity?.name.orEmpty()) }
    var category by rememberSaveable { mutableStateOf(activity?.category?.takeUnless { it == "custom" }.orEmpty()) }
    var minutes by rememberSaveable { mutableStateOf((activity?.defaultDurationMin ?: 30).toString()) }
    var drain by rememberSaveable { mutableStateOf(activity?.defaultPolarity != "restore") }
    var dual by rememberSaveable { mutableStateOf(activity?.isDualAttribute == true) }
    var pinned by rememberSaveable { mutableStateOf(activity?.isPinnedQuick == true) }
    var sync by rememberSaveable { mutableStateOf(false) }
    val pinFull = activities.count { it.id != activity?.id && !it.isArchived && it.isPinnedQuick } >= 6
    val duplicate = activities.firstOrNull { it.id != activity?.id && it.name.equals(name.trim(), ignoreCase = true) }
    val duration = minutes.toIntOrNull()?.takeIf { it in 1..1440 }
    val renamed = activity != null && name.trim() != activity.name
    val hardDelete = activity != null && !sleep && ActivityPolicy.removal(activity, history, rules) == Removal.DELETE
    val dialogBackdrop = rememberAmbientCanvasBackdrop()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (activity == null) "新增活动" else "编辑活动") },
        modifier = Modifier.glass(
            shape = RoundedCornerShape(28.dp),
            backdrop = dialogBackdrop,
            surfaceAlpha = 0.82f,
            blurRadius = 16.dp,
            refractionHeight = 14.dp,
            refractionAmount = 22.dp,
            depthEffect = true
        ),
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        text = {
            LiquidDialogSurfaceScope {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (activity != null) Text("历史流水 $history 笔（含已删除） · App 规则 $rules 条", fontSize = 12.sp, color = Sub)
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("活动名称") }, isError = duplicate != null, shape = CardShape)
                if (duplicate != null) Text(if (duplicate.isArchived) "已有同名归档活动，可直接恢复" else "已有同名活动",
                    fontSize = 13.sp, color = Orange)
                if (renamed && history > 0) {
                    EditorCheck("同步更新该活动历史流水的显示名称", sync) { sync = it }
                }
                if (sleep) {
                    Text("睡眠预设只允许改名和切换首页快捷入口。", color = Sub, fontSize = 13.sp)
                } else {
                    if (activity?.isBuiltin != true) {
                        OutlinedTextField(category, { category = it }, Modifier.fillMaxWidth(), singleLine = true,
                            label = { Text("分类（可选）") }, shape = CardShape)
                    }
                    MinutesInput(minutes, "默认时长（分钟）", Modifier.fillMaxWidth()) { minutes = it }
                    if (duration == null) Text("请输入 1 至 1440 分钟", color = Orange)
                    Choices(listOf("默认消耗", "默认恢复"), if (drain) 0 else 1) { drain = it == 0 }
                    EditorCheck("记录时允许切换消耗和恢复", dual) { dual = it }
                }
                EditorCheck("置顶到首页快捷区", pinned, !pinFull || pinned) { pinned = it }
                if (pinFull) Text("已置顶 6 项，请先取消其他活动的置顶。", color = Sub, fontSize = 12.sp)
                if (!sleep && activity != null && onRemove != null) {
                    HorizontalDivider(color = Border)
                    TextButton(onClick = onRemove) {
                        Text(if (hardDelete) "删除活动" else "归档活动", color = Orange)
                    }
                }
            }
            }
        },
        confirmButton = {
            TextButton(
                enabled = duration != null && name.isNotBlank() && duplicate == null && !(pinFull && pinned),
                onClick = {
                    val base = activity ?: Activity(name = name.trim(),
                        sortOrder = (activities.maxOfOrNull { it.sortOrder } ?: -1) + 1)
                    val named = base.copy(name = name.trim(), isPinnedQuick = pinned)
                    val next = if (sleep) named else named.copy(
                        category = if (base.isBuiltin) base.category else category.trim().ifBlank { "custom" },
                        defaultDurationMin = requireNotNull(duration),
                        defaultPolarity = if (drain) "drain" else "restore", isDualAttribute = dual
                    )
                    onSave(next, sync && renamed && history > 0)
                }
            ) { Text(if (activity == null) "创建" else "保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun EditorCheck(text: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange).heightIn(min = 42.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Text(text, Modifier.padding(start = 9.dp), fontSize = 14.sp, color = if (enabled) Ink else Muted)
    }
}
