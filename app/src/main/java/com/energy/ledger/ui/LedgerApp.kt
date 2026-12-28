package com.energy.ledger.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.energy.ledger.data.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LedgerApp(vm: LedgerViewModel = viewModel()) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val pages = rememberSaveableStateHolder()
    var mode by rememberSaveable { mutableIntStateOf(1) }
    var editing by remember { mutableStateOf<EnergyLog?>(null) }
    var suggestion by remember { mutableStateOf<AppEnergyRule?>(null) }
    val host = remember { SnackbarHostState() }
    val activities by vm.activities.collectAsStateWithLifecycle()
    val p by vm.profile.collectAsStateWithLifecycle()
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val cutoff = p?.dayCutoffMinutes ?: 240
    val titles = listOf("首页", "补录", "复盘", "我的")
    val icons = listOf(Icons.Default.Home, Icons.Default.AddCircle, Icons.Default.DateRange, Icons.Default.Person)
    var managing by rememberSaveable { mutableStateOf(false) }
    var permissions by rememberSaveable { mutableStateOf(false) }
    var collecting by rememberSaveable { mutableStateOf(false) }
    var initialId by rememberSaveable { mutableStateOf<String?>(null) }
    fun manage(id: String?) { pages.removeState("manage"); initialId = id; managing = true }
    fun go(index: Int) {
        editing = null
        tab = index
        managing = false
        permissions = false
        collecting = false
    }
    val destination by vm.destination.collectAsStateWithLifecycle()
    LaunchedEffect(destination) {
        destination?.let {
            go(it)
            vm.destination.value = null
        }
    }
    BackHandler(enabled = managing || tab != 0) {
        when {
            permissions -> permissions = false
            collecting -> collecting = false
            managing -> managing = false
            else -> go(0)
        }
    }
    LaunchedEffect(vm) {
        vm.notices.collectLatest { n ->
            val result = withTimeoutOrNull(if (n.undoId != null) 5000L else 3000L) {
                host.showSnackbar(n.message, actionLabel = n.undoId?.let { "撤销" }, duration = SnackbarDuration.Indefinite)
            }
            if (n.undoId != null && result == SnackbarResult.ActionPerformed) vm.remove(n.undoId)
        }
    }
    // Acknowledge completed transactions at the navigation host, even on another tab.
    val quick by vm.tasks.quick.state.collectAsStateWithLifecycle()
    val batchWrite by vm.tasks.batchWrite.state.collectAsStateWithLifecycle()
    val replay by vm.tasks.replay.state.collectAsStateWithLifecycle()
    LaunchedEffect(replay) {
        when (val state = replay) {
            is TaskState.Success -> vm.notifyUser("已移除，余额已重算")
            is TaskState.Error -> vm.notifyUser(state.details)
            else -> return@LaunchedEffect
        }
        vm.tasks.replay.reset()
    }
    LaunchedEffect(quick) {
        when (val state = quick) {
            is TaskState.Success -> {
                val post = state.value
                vm.selected.value = post.day.takeUnless { it == vm.today.value }
                vm.notifyUser("已记入 ${post.day}", post.ids.single())
                vm.tasks.quick.reset()
            }
            is TaskState.Error -> vm.notifyUser(state.details)
            else -> Unit
        }
    }
    LaunchedEffect(batchWrite) {
        val post = (batchWrite as? TaskState.Success)?.value ?: return@LaunchedEffect
        vm.selected.value = post.day.takeUnless { it == vm.today.value }
        vm.notifyUser("已记入 ${post.ids.size} 笔流水")
        if (tab == 1 && mode == 0 && editing == null && !managing) go(0)
        vm.tasks.batchWrite.reset()
    }
    val operationError by vm.failure.collectAsStateWithLifecycle()
    operationError?.let { details ->
        AlertDialog(onDismissRequest = { vm.failure.value = null }, title = { Text("操作未完成") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { AiErrorCard(details) } },
            confirmButton = { TextButton({ vm.failure.value = null }) { Text("知道了") } })
    }
    RecoveryDialogs(vm)
    val startupDone by vm.recovery.ready.collectAsStateWithLifecycle()
    var permissionCheckDone by rememberSaveable { mutableStateOf(false) }
    if (startupDone && !permissionCheckDone) {
        PermissionOnboardingDialog(vm) { choice ->
            permissionCheckDone = true
            when (choice) {
                PermissionChoice.SETTINGS -> {
                    go(3)
                    permissions = true
                }
                PermissionChoice.SKIP -> go(0)
                null -> Unit
            }
        }
    } else if (startupDone) {
        val recipe by vm.recipe.collectAsStateWithLifecycle()
        val card = recipe
        if (card != null) RecipePreview(card, { vm.recipe.value = null }) { vm.usePersona(card) }
        else UpdateDialogs(vm)
    }
    val viewport = rememberGraphicsLayer()
    Scaffold(snackbarHost = { SnackbarHost(host) }, bottomBar = {
        FrostedBar(viewport) {
            LedgerDock(titles, icons, tab, ::go)
        }
    }) { insets ->
        val page = when {
            permissions -> "permissions"
            collecting -> "collection"
            managing -> "manage"
            else -> "tab-$tab"
        }
        pages.SaveableStateProvider(page) {
            val scroll = rememberScrollState()
            val section by vm.reviewSection.collectAsStateWithLifecycle()
            val picked by vm.reviewDate.collectAsStateWithLifecycle()
            LaunchedEffect(tab, section, picked, destination) {
                if (tab == 2 || destination != null) scroll.scrollTo(0)
            }
            CompositionLocalProvider(LocalPageScroll provides scroll) {
                val navigation = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                val dock = (insets.calculateBottomPadding() - navigation).coerceAtLeast(0.dp)
                Column(Modifier.fillMaxSize().recordViewport(viewport).ambientCanvas()
                    .safeDrawingPadding().drawWithContent {
                        // Clip the scrolled text even on pre-P devices with software rendering.
                        clipRect { this@drawWithContent.drawContent() }
                    }.verticalScroll(scroll)
                    .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = dock + 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (tab != 0 && !managing && !permissions && !collecting) Text(if (editing != null) "编辑流水" else titles[tab], fontWeight = FontWeight.Bold,
                        fontSize = 22.sp, modifier = Modifier.padding(vertical = 6.dp))
                    if (p == null || activities.isEmpty()) CircularProgressIndicator()
                    else if (permissions) PermissionCenter(vm, back = { permissions = false }) {
                        permissions = false
                        collecting = true
                    }
                    else if (collecting) {
                        CollectionPanel(vm, close = { collecting = false }) { permissions = true }
                    }
                    else if (managing) ActivityManager(vm, initialId) { managing = false }
                    else when (tab) {
                        0 -> Home(vm, activities, cutoff, prefs.bubble, { row ->
                            if (activities.any { it.id == row.activityId }) {
                                editing = row
                                if (!row.source.startsWith("auto_")) tab = 1
                            }
                            else vm.notifyUser("该活动已归档，请在活动管理中恢复后编辑")
                        }, { vm.reviewDate.value = null; vm.reviewSection.value = 0; go(2) },
                            { mode = 1; go(1) }, ::manage)
                        1 -> {
                            if (editing == null) Choices(listOf("一句话批量补录", "标准手动补录"), mode) { mode = it }
                            if (editing == null && mode == 0) BatchForm(vm, activities, cutoff)
                            else {
                                val catalog by remember(vm) { vm.ledger.catalog.observeAll() }
                                    .collectAsStateWithLifecycle(activities)
                                key(editing?.id) {
                                    ManualForm(catalog, cutoff, editing,
                                        { vm.record(it, editing?.id) { if (tab == 1) go(0) } },
                                        { item -> vm.runAction { vm.ledger.saveActivity(item) } }) { go(0) }
                                }
                            }
                        }
                        2 -> Review(vm, requireNotNull(p), prefs.bubble)
                        3 -> Mine(vm, requireNotNull(p), prefs, activities,
                            openPermissions = { permissions = true }, openCollection = { collecting = true }) { manage(null) }
                    }
                }
            }
        }
    }
    editing?.takeIf { it.source.startsWith("auto_") }?.let { row ->
        val rules by vm.rules.collectAsStateWithLifecycle()
        val rule = rules.find { it.packageName == row.packageName }
        ModalBottomSheet(onDismissRequest = { editing = null }, containerColor = CanvasBg,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(14.dp)) {
                ManualForm(activities, cutoff, row, onSave = { draft ->
                    vm.record(draft, row.id) {
                        editing = null
                        if (rule != null) suggestion = rule.copy(defaultPolarity = draft.polarity,
                            defaultFeedbackTier = draft.tier)
                    }
                }, onAdd = {}, appLabel = rule?.appLabel, onIgnore = { item, future ->
                    vm.runAction {
                        vm.ledger.ignoreScreen(item, future)
                        editing = null
                        vm.notifyUser(if (future) "已移除本条并停止导入该 App" else "已忽略本条，余额已重算")
                    }
                }) { editing = null }
            }
        }
    }
    suggestion?.let { rule ->
        val direction = if (rule.defaultPolarity == "drain") "扣血" else "回血"
        val tier = tiers(rule.defaultPolarity)[rule.defaultFeedbackTier - 1]
        AlertDialog(onDismissRequest = { suggestion = null },
            title = { Text("更新「${rule.appLabel}」默认规则？") },
            text = { Text("这笔记录已保存。后续导入将使用$direction · $tier，每小时点数保持不变。") },
            confirmButton = { TextButton(onClick = {
                suggestion = null
                vm.runAction {
                    vm.ledger.updateRule(rule)
                    vm.notifyUser("已更新默认规则")
                }
            }) { Text("同步规则") } },
            dismissButton = { TextButton(onClick = { suggestion = null }) { Text("仅此一次") } })
    }
}

@Composable
internal fun ResetLedgerPanel(vm: LedgerViewModel) {
    var clear by remember { mutableStateOf(false) }
    Panel(compact = true, glass = true) {
        SectionTitle("重置账本")
        Text("清空后无法撤销。建议先导出完整的 JSON 备份。", color = Sub, fontSize = 13.sp)
        TextButton(onClick = { clear = true }) { Text("清空本地账本", color = Orange) }
    }
    if (clear) AlertDialog(onDismissRequest = { clear = false }, title = { Text("清空本地账本？") },
        text = { Text("将删除本机流水、复盘、人设、徽章、自定义活动、模型学习记录与健康快照。系统健康连接中的原始记录和已导出的备份会保留。") },
        confirmButton = { TextButton(onClick = {
            clear = false
            vm.runAction { vm.recovery.clearLedger(); vm.selected.value = null; vm.notifyUser("账本已重置") }
        }) { Text("确认清空", color = Orange) } },
        dismissButton = { TextButton(onClick = { clear = false }) { Text("取消") } })
}
