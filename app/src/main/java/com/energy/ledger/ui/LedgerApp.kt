package com.energy.ledger.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.energy.ledger.data.*
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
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
    } else if (startupDone) UpdateDialogs(vm)
    val canvasBackdrop = rememberLayerBackdrop()
    val pageBackdrop = rememberLayerBackdrop()
    val floatingBackdrop = rememberCombinedBackdrop(canvasBackdrop, pageBackdrop)
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().layerBackdrop(canvasBackdrop).ambientCanvas())
        CompositionLocalProvider(LocalCanvasBackdrop provides canvasBackdrop) {
            Scaffold(
                containerColor = Color.Transparent,
                snackbarHost = { LiquidSnackbarHost(host, floatingBackdrop) },
                bottomBar = {
                    LiquidBottomTabs(
                        selectedTabIndex = { tab },
                        onTabSelected = { go(it) },
                        backdrop = floatingBackdrop,
                        tabsCount = titles.size,
                        accentColor = Pink
                    ) {
                        titles.forEachIndexed { index, title ->
                            val selected = tab == index && !managing && !permissions && !collecting
                            val tint = if (selected) Pink else Sub
                            LiquidBottomTab(onClick = { go(index) }) {
                                Icon(icons[index], contentDescription = title, tint = tint, modifier = Modifier.size(22.dp))
                                Text(
                                    title,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = tint
                                )
                            }
                        }
                    }
                }
            ) { insets ->
                val route = when {
                    permissions -> AppRoute.Permissions
                    collecting -> AppRoute.Collection
                    managing -> AppRoute.Manage
                    else -> AppRoute.Tab(tab)
                }
                Box(Modifier.fillMaxSize().layerBackdrop(pageBackdrop)) {
                    AnimatedContent(
                        targetState = route,
                        modifier = Modifier.fillMaxSize(),
                        transitionSpec = {
                            val from = initialState
                            val to = targetState
                            when {
                                from is AppRoute.Tab && to is AppRoute.Tab ->
                                    liquidLateralTransition(forward = to.index > from.index, clipSize = true)
                                from is AppRoute.Tab ->
                                    liquidPushPopTransition(pushing = true, clipSize = true)
                                to is AppRoute.Tab ->
                                    liquidPushPopTransition(pushing = false, clipSize = true)
                                from == AppRoute.Permissions && to == AppRoute.Collection ->
                                    liquidPushPopTransition(pushing = true, clipSize = true)
                                from == AppRoute.Collection && to == AppRoute.Permissions ->
                                    liquidPushPopTransition(pushing = false, clipSize = true)
                                else ->
                                    liquidLateralTransition(forward = true, clipSize = true)
                            }
                        },
                        contentKey = { it.key },
                        label = "ledgerRoute"
                    ) { target ->
                        pages.SaveableStateProvider(target.key) {
                            Column(Modifier.fillMaxSize()
                                .padding(top = insets.calculateTopPadding()).imePadding().verticalScroll(rememberScrollState())
                                .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = insets.calculateBottomPadding() + 14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (target is AppRoute.Tab && target.index != 0) Text(
                                    if (target.index == 1 && editing != null) "编辑流水" else titles[target.index],
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 22.sp,
                                    modifier = Modifier.padding(vertical = 6.dp)
                                )
                                if (p == null || activities.isEmpty()) CircularProgressIndicator()
                                else when (target) {
                                    AppRoute.Permissions -> PermissionCenter(vm, back = { permissions = false }) {
                                        permissions = false
                                        collecting = true
                                    }
                                    AppRoute.Collection -> {
                                        TextButton(onClick = { collecting = false }) { Text("‹  返回偏好设置") }
                                        CollectionPanel(vm) { permissions = true }
                                    }
                                    AppRoute.Manage -> ActivityManager(vm, initialId) { managing = false }
                                    is AppRoute.Tab -> when (target.index) {
                                        0 -> Home(vm, activities, cutoff, prefs.bubble, { row ->
                                            if (activities.any { it.id == row.activityId }) {
                                                editing = row
                                                if (!row.source.startsWith("auto_")) tab = 1
                                            }
                                            else vm.notifyUser("该活动已归档，请在活动管理中恢复后编辑")
                                        }, { go(2) }, { mode = 1; go(1) }, ::manage)
                                        1 -> {
                                            if (editing == null) Choices(listOf("一句话批量补录", "标准手动补录"), mode) { mode = it }
                                            val formMode = if (editing != null) -1 else mode
                                            AnimatedContent(
                                                targetState = formMode,
                                                transitionSpec = {
                                                    liquidLateralTransition(forward = targetState > initialState)
                                                },
                                                label = "entryMode"
                                            ) { activeMode ->
                                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                                    if (activeMode == 0) BatchForm(vm, activities, cutoff)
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
                }
            }
        }
    }
    editing?.takeIf { it.source.startsWith("auto_") }?.let { row ->
        val rules by vm.rules.collectAsStateWithLifecycle()
        val rule = rules.find { it.packageName == row.packageName }
        ModalBottomSheet(onDismissRequest = { editing = null }, containerColor = CanvasBg,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            LiquidDialogSurfaceScope {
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
fun DemoPanel(vm: LedgerViewModel) {
    var clear by remember { mutableStateOf(false) }
    Panel {
        SectionTitle("调试 · 演示与重置")
        var director by rememberSaveable { mutableStateOf(false) }
        OutlinedButton(onClick = { director = true }, modifier = Modifier.fillMaxWidth()) {
            Text("宣传片导演模式")
        }
        if (director) DirectorPreview { director = false }
        Text("演示包含 01:15 熬夜和跨日主睡眠，会计入模型样本。", color = Sub, fontSize = 13.sp)
        OutlinedButton(onClick = { vm.demo() }, modifier = Modifier.fillMaxWidth()) { Text("填充 3 天演示数据") }
        TextButton(onClick = { clear = true }) { Text("清空数据", color = Orange) }
    }
    if (clear) AlertDialog(onDismissRequest = { clear = false }, title = { Text("清空本地账本？") },
        text = { Text("所有流水、自定义活动、模型学习记录和报告都将被删除。请先备份。") },
        confirmButton = { TextButton(onClick = {
            clear = false
            vm.runAction { vm.recovery.clearLedger(); vm.selected.value = null; vm.notifyUser("账本已重置") }
        }) { Text("确认清空", color = Orange) } },
        dismissButton = { TextButton(onClick = { clear = false }) { Text("取消") } })
}

private sealed interface AppRoute {
    val key: String
    data class Tab(val index: Int) : AppRoute { override val key: String get() = "tab-$index" }
    data object Permissions : AppRoute { override val key: String = "permissions" }
    data object Collection : AppRoute { override val key: String = "collection" }
    data object Manage : AppRoute { override val key: String = "manage" }
}
