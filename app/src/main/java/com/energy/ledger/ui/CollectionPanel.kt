package com.energy.ledger.ui

import android.app.TimePickerDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.energy.ledger.data.*
import com.energy.ledger.domain.PresenceKeys

@Composable
fun CollectionPanel(vm: LedgerViewModel, close: (() -> Unit)? = null, openPermissions: () -> Unit) {
    var health by rememberSaveable { mutableStateOf(false) }
    val viewport = LocalPageScroll.current
    LaunchedEffect(health) { viewport?.scrollTo(0) }
    if (health) {
        androidx.activity.compose.BackHandler { health = false }
        HealthPanel(vm) { health = false }
        return
    }
    if (close != null) TextButton(onClick = close) { Text("‹  返回偏好设置") }
    Panel(compact = true, glass = true) {
        HealthLink(vm) { health = true }
        TextButton({ vm.guide.replay(GuideTargetId.RHYTHM) }) { Text("查看自动记账教程", color = BlueInk) }
    }
    val collector = vm.collector
    val problem by CollectionDiagnostics.last.collectAsStateWithLifecycle()
    problem?.let { details ->
        AiErrorCard(details)
        TextButton(onClick = { CollectionDiagnostics.last.value = null }) { Text("收起采集错误") }
    }
    val stored by collector.prefs.collectAsStateWithLifecycle(initialValue = null)
    val prefs = stored ?: return
    var granted by remember(collector) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        scope.launch { granted = withContext(Dispatchers.IO) { collector.granted() } }
    }
    var sleepEditor by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val enabled = prefs.screen || prefs.sleep

    fun sync(next: CollectionPrefs = prefs) {
        if (busy) return
        busy = true
        vm.runAction {
            try {
                CollectionDiagnostics.last.value = null
                if (next != prefs) collector.save(next)
                granted = withContext(Dispatchers.IO) { collector.granted() }
                if (granted && (next.screen || next.sleep)) {
                    val count = collector.sync()
                    vm.notifyUser(if (count == 0) "已同步，没有新的记录" else "已同步 $count 笔记录")
                }
            } catch (e: OperationFailure) {
                CollectionDiagnostics.record(e)
            } finally {
                busy = false
            }
        }
    }
    Panel(compact = true) {
        SectionTitle("自动采集与规则", if (granted) "使用情况已授权" else "未授权")
        Text("应用使用和亮屏、息屏记录只在本机分析，不录音。关闭采集后仍可手动记账。", color = Sub, fontSize = 13.sp)
        CollectionSwitch("屏幕使用时长自动导入", prefs.screen, !busy) { sync(prefs.copy(screen = it)) }
        CollectionSwitch("睡眠时长自动识别", prefs.sleep, !busy) { sync(prefs.copy(sleep = it)) }
        if (prefs.sleep) {
            Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { sleepEditor = true }
                .heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("睡眠窗口与午睡监测", fontSize = 14.sp)
                    val window = if (prefs.custom) "${clockText(prefs.start)}–${clockText(prefs.end)}" else "20:00–14:00"
                    val naps = if (prefs.naps) "监测午睡" else "不监测午睡"
                    Text("$window · 入睡缓冲 ${prefs.buffer} 分钟 · $naps", color = Sub, fontSize = 12.sp)
                }
                Text("调整  ›", color = Blue, fontSize = 14.sp)
            }
        }
        if (!granted) {
            Column(Modifier.fillMaxWidth().background(Sky, CardShape).padding(12.dp)) {
                Text("在系统的「使用情况访问权限」中找到「精力账本」并允许访问。仅同步已开启的项目。",
                    fontSize = 13.sp, color = Sub)
                TextButton(onClick = openPermissions) { Text("权限与后台保活中心  ›", color = Blue) }
            }
        } else if (enabled) {
            OutlinedButton({ sync() }, Modifier.fillMaxWidth(), enabled = !busy) {
                Text(if (busy) "同步中…" else "立即同步")
            }
        }
        if (enabled) Text("后台同步延迟时，可在系统电池设置中允许精力账本后台运行。打开应用也会自动同步。",
            color = Sub, fontSize = 12.sp)
    }
    if (sleepEditor) SleepOptions(prefs, dismiss = { sleepEditor = false }) {
        sleepEditor = false
        if (it != prefs) sync(it)
    }
    PresencePanel(vm, granted)
    RuleList(vm, openPermissions)
}

@Composable
internal fun CollectionSwitch(label: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, enabled, Role.Switch, change).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 15.sp)
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun SleepOptions(prefs: CollectionPrefs, dismiss: () -> Unit, save: (CollectionPrefs) -> Unit) {
    val context = LocalContext.current
    var custom by rememberSaveable { mutableStateOf(prefs.custom) }
    var start by rememberSaveable { mutableIntStateOf(prefs.start) }
    var end by rememberSaveable { mutableIntStateOf(prefs.end) }
    var buffer by rememberSaveable { mutableStateOf(prefs.buffer.toString()) }
    var naps by rememberSaveable { mutableStateOf(prefs.naps) }
    val delay = buffer.toIntOrNull()?.takeIf { it in 0..60 }
    val valid = !custom || (end - start + 1440) % 1440 >= 150
    fun pick(time: Int, set: (Int) -> Unit) {
        TimePickerDialog(context, { _, h, m -> set(h * 60 + m) }, time / 60, time % 60, true).show()
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("睡眠监测窗口") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Choices(listOf("20:00–14:00", "自定义"), if (custom) 1 else 0) { custom = it == 1 }
                if (custom) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { pick(start) { start = it } }) { Text("开始 " + clockText(start)) }
                        TextButton(onClick = { pick(end) { end = it } }) { Text("结束 " + clockText(end)) }
                    }
                    Text(if (valid) "可跨午夜，也可按夜班作息安排在白天。" else "监测窗口至少 2 小时 30 分。",
                        color = if (valid) Sub else Orange, fontSize = 13.sp)
                } else Text("从昨晚 20:00 回看至今天 14:00。凌晨 4 点后入睡也可识别。", fontSize = 13.sp, color = Sub)
                MinutesInput(buffer, "静置后入睡缓冲（0–60 分钟）", Modifier.fillMaxWidth()) { buffer = it }
                if (delay == null) Text("请输入 0 至 60 分钟。", fontSize = 13.sp, color = Orange)
                CollectionSwitch("午睡监测", naps) { naps = it }
                Text("12:00–16:30 之间连续息屏 20 至 120 分钟，可能识别为午休。", fontSize = 13.sp, color = Sub)
            }
        },
        confirmButton = {
            TextButton(enabled = delay != null && valid, onClick = {
                save(prefs.copy(custom = custom, start = if (custom) start else prefs.start,
                    end = if (custom) end else prefs.end, buffer = requireNotNull(delay), naps = naps))
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } }
    )
}

@Composable
private fun RuleList(vm: LedgerViewModel, openPermissions: () -> Unit) {
    val rules by vm.rules.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val self = LocalContext.current.packageName
    Panel(Modifier.clickable { expanded = true }, compact = true) {
        SectionTitle("App 规则管理", "已配置 ${rules.count { it.packageName != self }} 项  ›")
        Text("管理手机、电脑、网页和媒体规则。可添加站点、设置时长门槛和每小时点数。", fontSize = 13.sp, color = Sub)
    }
    if (expanded) RulePicker(vm, rules, openPermissions) { expanded = false }
}

@Composable
private fun RulePicker(vm: LedgerViewModel, rules: List<AppEnergyRule>, openPermissions: () -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val catalog = remember(context) { AppCatalog(context) }
    val owner = LocalLifecycleOwner.current
    var scan by remember { mutableStateOf<AppScan?>(null) }
    LaunchedEffect(catalog, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val configured = vm.dao.rules().mapTo(mutableSetOf()) { it.packageName }
            scan = catalog.scan(withContext(Dispatchers.IO) { vm.collector.granted() }, configured)
        }
    }
    val apps = remember(scan, rules) {
        val stored = scan?.merge(context.packageName, rules).orEmpty()
        val keys = stored.mapTo(hashSetOf()) { it.pkg }
        stored + PresenceKeys.suggestions.filterNot { it in keys }.map { CatalogApp(it, null, null, null) }
    }
    // Include archived codes when reserving a unique fallback name and ID for the editor.
    val activities = remember(vm) { vm.ledger.catalog.observeAll() }
        .collectAsStateWithLifecycle(initialValue = null).value ?: return
    val defaults = remember(activities) { AppRuleDefaults(activities) }
    val newOther = defaults.other.takeIf { other -> activities.none { it.id == other.id } }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(AppFilter.ALL) }
    var editor by rememberSaveable { mutableStateOf<String?>(null) }
    var newSite by rememberSaveable { mutableStateOf(false) }
    var revealSite by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = remember(apps, filter, query) {
        val matches = apps.filter { it.matches(filter, query.trim()) }
        if (filter == AppFilter.RECENT) matches.sortedByDescending { it.lastUsed } else matches
    }
    val list = rememberLazyListState()
    LaunchedEffect(query, filter) { list.scrollToItem(0) }
    // Room inserts a new site above the first suggested site. LazyColumn otherwise keeps the
    // previous first visible key anchored and hides the row the user just saved.
    LaunchedEffect(revealSite, shown, editor) {
        val target = revealSite ?: return@LaunchedEffect
        if (editor != null) return@LaunchedEffect
        val index = shown.indexOfFirst { it.pkg == target && it.rule != null }
        if (index >= 0) {
            list.scrollToItem(index)
            revealSite = null
        }
    }
    fun change(rule: AppEnergyRule) {
        val create = newOther?.id == rule.mappedActivityId
        vm.runAction {
            vm.ledger.updateRule(rule, createFallback = create)
            vm.scheduleRuleSync()
        }
    }
    // Keep the existing list window alive behind the bounded form. Rebuilding it on every save
    // needlessly transfers focus via the activity and redraws all visible rows.
    Dialog(onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
            .imePadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = close) { Icon(Icons.Default.Close, "关闭规则管理") }
                Text("App 规则管理", Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                TextButton({ newSite = true }) { Text("＋ 新增站点", color = BlueInk) }
            }
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, shape = CardShape,
                placeholder = { Text("搜索应用、域名或程序名") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Default.Close, "清空搜索") }
                })
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AppFilter.entries.forEach { option ->
                    FilterChip(filter == option, { filter = option },
                        label = { Text(option.title, fontSize = 13.sp) })
                }
            }
            if (scan == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("正在读取本机应用…", color = Sub, fontSize = 13.sp)
            } else if (filter == AppFilter.RECENT && scan?.recent == null) {
                Text("无法读取近期使用记录，请检查系统使用情况访问权限。仍可设置已安装应用。", color = Sub, fontSize = 13.sp)
                TextButton(onClick = openPermissions) { Text("权限与后台保活中心  ›") }
            } else {
                val hint = when {
                    filter == AppFilter.PC -> "配对同步后，在这里编辑电脑规则。下次同步时带回电脑。"
                    filter == AppFilter.WEB -> "点站点改规则。匹配域名及其子域名，子域名有单独规则时优先。"
                    filter == AppFilter.MEDIA -> "只在播放器实际播放时累计，切歌不另起一笔。"
                    filter == AppFilter.GAME -> "游戏优先时，后台音乐不会重复入账。"
                    scan?.partial == true -> "系统限制了应用列表，部分应用可能不可见。"
                    filter == AppFilter.RECENT -> "近 7 天使用过的应用，按最近使用时间排列。"
                    else -> "点名称调整规则。未配置的应用显示建议点数。"
                }
                Text(hint, color = Sub, fontSize = 13.sp)
                if (shown.isEmpty()) Text("没有匹配的应用", Modifier.padding(vertical = 24.dp), color = Sub)
                LazyColumn(Modifier.weight(1f), state = list) {
                    items(shown, key = { it.pkg }) { app ->
                        val rule = remember(app, defaults) { app.editable(defaults) }
                        RuleRow(catalog, rule, app.rule != null, edit = { editor = app.pkg }, change = ::change)
                        HorizontalDivider(color = Border)
                    }
                }
            }
        }
    }
    if (newSite) SiteInput({ newSite = false }) { host ->
        newSite = false
        filter = AppFilter.WEB
        query = ""
        editor = "web:$host"
    }
    editor?.let { pkg ->
        val app = apps.firstOrNull { it.pkg == pkg } ?: if (pkg.startsWith("web:"))
            CatalogApp(pkg, null, null, null) else {
            // The app may have disappeared while a previously saved dialog was being recreated.
            LaunchedEffect(scan, rules) { if (scan != null) editor = null }
            return@let
        }
        key(app.pkg) {
            val options = activities.filterNot { it.protectedSleep || it.isArchived } + listOfNotNull(newOther)
            RuleEditor(app.editable(defaults), options, { editor = null }) {
                if (pkg.startsWith("web:") && app.rule == null) revealSite = pkg
                change(it)
                editor = null
            }
        }
    }
}

@Composable
private fun RuleRow(catalog: AppCatalog, rule: AppEnergyRule, configured: Boolean,
    edit: () -> Unit, change: (AppEnergyRule) -> Unit) {
    val selected = when {
        !configured -> -1
        rule.isIgnored || !rule.autoImportEnabled -> 2
        rule.defaultPolarity == "restore" -> 0
        else -> 1
    }
    val badge = when {
        rule.packageName.startsWith("win:") -> "电脑"
        rule.packageName.startsWith("web:") -> "网页"
        rule.packageName.startsWith("media:") -> "媒体"
        rule.packageName.startsWith("game:") -> "游戏"
        else -> null
    }
    val icon by loadedState<ImageBitmap?>(null, catalog, rule.packageName) {
        if (badge != null) null else catalog.icon(rule.packageName)?.asImageBitmap()
    }
    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(Sky),
            contentAlignment = Alignment.Center) {
            if (badge != null) Text(badge, fontSize = 11.sp, color = BlueInk, fontWeight = FontWeight.Bold)
            else icon?.let { Image(it, null, Modifier.fillMaxSize()) }
                ?: Text(rule.appLabel.take(1), fontWeight = FontWeight.Bold, color = Blue)
        }
        Column(Modifier.weight(1f).clickable(onClickLabel = "编辑${rule.appLabel}规则", onClick = edit)
            .heightIn(min = 48.dp), verticalArrangement = Arrangement.Center) {
            Text(rule.appLabel, fontWeight = FontWeight.Medium, fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(rule.packageName.removePrefix("win:"), fontSize = 11.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val prefix = if (configured) "" else "建议 "
            Text("$prefix${number(rule.defaultRatePerHour)} 点/小时  ›", color = Sub, fontSize = 12.sp)
        }
        Row(Modifier.selectableGroup()) {
            listOf("回血", "扣血", "忽略").forEachIndexed { index, label ->
                val active = index == selected
                val background = if (!active) MaterialTheme.colorScheme.surface else when (index) {
                    0 -> Mint
                    1 -> Blush
                    else -> Border
                }
                Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(RoundedCornerShape(12.dp))
                    .background(background).selectable(active, role = Role.RadioButton) {
                        if (!active) change(rule.copy(
                            defaultPolarity = when (index) { 0 -> "restore"; 1 -> "drain"; else -> rule.defaultPolarity },
                            isIgnored = index == 2, autoImportEnabled = index != 2))
                    }, contentAlignment = Alignment.Center) {
                    Text(label, color = if (active) Ink else Sub, fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}

/** Use one bounded width for headings, editable fields and the horizontal preset list.
 * The form scrolls independently of its actions, including when the keyboard is visible. */
@Composable
private fun RuleDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit
) {
    Dialog(onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.imePadding().padding(16.dp).widthIn(max = 460.dp).fillMaxWidth()
                .clip(RoundedCornerShape(24.dp)).ambientCanvas().padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ProvideTextStyle(MaterialTheme.typography.titleLarge.copy(color = Ink, fontWeight = FontWeight.Bold)) {
                title()
            }
            Box(Modifier.fillMaxWidth().weight(1f, fill = false), propagateMinConstraints = true) { text() }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                dismissButton()
                confirmButton()
            }
        }
    }
}

@Composable
internal fun RuleEditor(
    rule: AppEnergyRule, activities: List<Activity>, dismiss: () -> Unit, save: (AppEnergyRule) -> Unit
) {
    var rate by rememberSaveable { mutableStateOf(rule.defaultRatePerHour.toString().removeSuffix(".0")) }
    var threshold by rememberSaveable { mutableStateOf(rule.minThresholdMin.toString()) }
    var decay by rememberSaveable { mutableStateOf(rule.overtimeDecayMin.toString()) }
    var tier by rememberSaveable { mutableIntStateOf(rule.defaultFeedbackTier) }
    var flip by rememberSaveable { mutableStateOf(rule.lateNightFlipDrain) }
    var activityId by rememberSaveable { mutableStateOf(rule.mappedActivityId) }
    var menu by remember { mutableStateOf(false) }
    val activity = activities.firstOrNull { it.id == activityId }
    val hourly = rate.toDoubleOrNull()?.takeIf { it in 0.0..100.0 }
    val minimum = threshold.toIntOrNull()?.takeIf { it in 1..1440 }
    val stop = decay.toIntOrNull()?.takeIf { it in 1..1440 }
    var ignored by rememberSaveable { mutableStateOf(rule.isIgnored || !rule.autoImportEnabled) }
    var restore by rememberSaveable { mutableStateOf(rule.defaultPolarity == "restore") }
    RuleDialog(
        onDismissRequest = dismiss,
        title = { Text(rule.appLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (rule.packageName.startsWith("win:")) "电脑 · " + rule.packageName.removePrefix("win:")
                    else rule.packageName, fontSize = 12.sp, color = Sub)
                CollectionSwitch("忽略，不自动入账", ignored) { ignored = it }
                Choices(listOf("消耗精力", "恢复精力"), if (restore) 1 else 0) { restore = it == 1 }
                Box {
                    OutlinedButton({ menu = true }, Modifier.fillMaxWidth()) {
                        Text("关联活动 · ${activity?.name ?: "请选择"}", maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f))
                        Icon(Icons.Default.ArrowDropDown, null)
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        activities.forEach { item ->
                            DropdownMenuItem(text = { Text(item.name) }, onClick = { activityId = item.id; menu = false })
                        }
                    }
                }
                OutlinedTextField(rate, { rate = it.replace(',', '.') }, Modifier.fillMaxWidth(), singleLine = true,
                    shape = RoundedCornerShape(12.dp), isError = hourly == null,
                    label = { Text(if (restore) "每小时回血（0–100 点）" else "每小时扣血（0–100 点）", fontSize = 12.sp) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                MinutesInput(threshold, "导入门槛（1–1440 分钟）", Modifier.fillMaxWidth()) { threshold = it }
                if (minimum == null) Text("导入门槛应为 1 至 1440 分钟。", color = Orange, fontSize = 13.sp)
                Text("默认体感", fontSize = 13.sp)
                Choices(tiers(if (restore) "restore" else "drain"), tier - 1) { tier = it + 1 }
                if (restore || rule.overtimeDecayMin !in 1..1440) {
                    MinutesInput(decay, "停止回血（1–1440 分钟）", Modifier.fillMaxWidth()) { decay = it }
                    if (stop == null) Text("停止回血时间应为 1 至 1440 分钟。", color = Orange, fontSize = 13.sp)
                }
                if (restore) {
                    CollectionSwitch("凌晨转为轻度扣血", flip) { flip = it }
                    Text("00:00–04:00 不回血。打开后，这段时间按轻度消耗计算。", color = Sub, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = hourly != null && minimum != null && activity != null && stop != null,
                onClick = {
                    save(rule.copy(defaultPolarity = if (restore) "restore" else "drain", mappedActivityId = activityId, defaultRatePerHour = requireNotNull(hourly),
                        minThresholdMin = requireNotNull(minimum), defaultFeedbackTier = tier,
                        overtimeDecayMin = requireNotNull(stop),
                        lateNightFlipDrain = flip, isIgnored = ignored, autoImportEnabled = !ignored))
                }) { Text("保存规则") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } }
    )
}

@Composable
private fun SiteInput(dismiss: () -> Unit, accept: (String) -> Unit) {
    // Only a valid hostname is passed to the editor or a saved-state handle.
    var host by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    val valid = if (invalid) null else PresenceKeys.domain(host.trim())
    RuleDialog(onDismissRequest = dismiss, title = { Text("新增网页站点") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("只填域名。已有规则会直接打开编辑。", color = Sub, fontSize = 13.sp)
                OutlinedTextField(host, { input ->
                    invalid = input.length > 254 || input.any { it in ":/?#@%" || it.isWhitespace() }
                    host = if (invalid) "" else input
                }, Modifier.fillMaxWidth(), label = { Text("域名") }, placeholder = { Text("bilibili.com") },
                    isError = invalid || host.isNotEmpty() && valid == null, singleLine = true, shape = CardShape,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                if (invalid) Text("请只填主机名，不要粘贴完整网址。", color = CoralInk, fontSize = 13.sp)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PresenceKeys.sites.forEach { (site, preset) ->
                        FilterChip(host == site, { host = site; invalid = false }, { Text(preset.title) })
                    }
                }
            }
        },
        confirmButton = { TextButton({ valid?.let(accept) }, enabled = valid != null) { Text("设置规则") } },
        dismissButton = { TextButton(dismiss) { Text("取消") } })
}
