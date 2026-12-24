package com.energy.ledger.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val CENTER = "权限与后台保活中心"

@Composable
internal fun PermissionOnboardingDialog(vm: LedgerViewModel, finish: (PermissionChoice?) -> Unit) {
    val context = LocalContext.current
    val access = remember(vm, context) { PermissionAccess(context, vm.collector) }
    val latestFinish by rememberUpdatedState(finish)
    var prompt by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(access) {
        try {
            if (access.onboarding.shouldPrompt(access::core)) prompt = true else latestFinish(null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CollectionDiagnostics.record(e, "读取权限引导")
            latestFinish(null)
        }
    }
    if (!prompt) return
    val scope = rememberCoroutineScope()
    fun choose(choice: PermissionChoice) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                access.onboarding.choose(choice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CollectionDiagnostics.record(e, "保存权限引导")
                vm.notifyUser("未能保存引导状态，下次打开时可能再次显示")
            }
            latestFinish(choice)
        }
    }
    Dialog(onDismissRequest = { choose(PermissionChoice.SKIP) }) {
        LiquidDialogSurfaceScope {
            Column(Modifier.fillMaxWidth().glass(
                shape = RoundedCornerShape(24.dp),
                surfaceAlpha = 0.80f,
                blurRadius = 16.dp,
                refractionHeight = 14.dp,
                refractionAmount = 24.dp,
                depthEffect = true
            ).verticalScroll(rememberScrollState())
                .padding(19.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("开启权限，解锁自动记录", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = Ink)
            for ((title, message) in listOf(
                "使用情况访问权限" to "在本机统计屏幕时间、推算睡眠，不录音、不上传。",
                "后台无限制 / 忽略电池优化" to "减少后台被关闭造成的同步延迟或漏记。",
                "通知权限（可选）" to "用于新版本更新提示与低精力提醒。"
            )) {
                Column {
                    Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text(message, color = Sub, fontSize = 13.sp, lineHeight = 19.sp)
                }
            }
            Text("手动记账随时可用，也可以稍后在「我的」中设置。", fontSize = 12.sp, color = Sub)
            Button(onClick = { choose(PermissionChoice.SETTINGS) }, enabled = !busy,
                modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Pink)) {
                Text("去设置权限")
            }
            OutlinedButton(onClick = { choose(PermissionChoice.SKIP) }, enabled = !busy,
                modifier = Modifier.fillMaxWidth(), border = BorderStroke(1.dp, Border)) {
                Text("暂不授权，直接体验", color = Sub)
            }
        }
        }
    }
}

// Registering on an already resumed screen also delivers its current ON_RESUME.
// A new refresh cancels the previous query so stale results cannot replace newer permissions.
@Composable
private fun permissionStatus(vm: LedgerViewModel, revision: Int = 0): PermissionStatus? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    val access = remember(context, vm) { PermissionAccess(context, vm.collector) }
    var resume by remember { mutableIntStateOf(0) }
    var current by remember(access) { mutableStateOf<PermissionStatus?>(null) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resume++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(access, resume, revision) {
        if (resume > 0) current = access.status()
    }
    return current
}

@Composable
internal fun PermissionEntry(vm: LedgerViewModel, open: () -> Unit) {
    val missing = permissionStatus(vm)?.missingCount
    val badge = when (missing) {
        null -> "检测中…"
        0 -> "已全部就绪"
        else -> "待完善 $missing 项"
    }
    Panel(Modifier.clickable(onClick = open), compact = true, glass = true) {
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(CENTER, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Text(badge, Modifier.background(if (missing == 0) Mint else Sky, CircleShape).padding(10.dp, 4.dp),
                fontSize = 12.sp, color = if (missing == 0) Green else Blue)
            Text("  ›", color = Muted)
        }
    }
}

@Composable
private fun AccessCard(title: String, hint: String, ready: Boolean, open: () -> Unit,
                       status: String = if (ready) "已开启" else "去开启",
                       extra: @Composable ColumnScope.() -> Unit = {}) {
    Panel(compact = true, glass = true) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text(hint, fontSize = 12.sp, color = Sub, lineHeight = 18.sp)
            }
            TextButton(onClick = open, enabled = !ready) {
                Text(status, color = if (ready) Green else Blue, fontSize = 14.sp)
            }
        }
        extra()
    }
}

@SuppressLint("BatteryLife")
@Composable
internal fun PermissionCenter(vm: LedgerViewModel, back: () -> Unit, collection: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val pkg = context.packageName
    val uri = Uri.fromParts("package", pkg, null)
    var revision by remember { mutableIntStateOf(0) }
    val state = permissionStatus(vm, revision)
    val prefs by vm.collector.prefs.collectAsStateWithLifecycle(initialValue = null)
    fun details() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
    fun open(vararg intents: Intent) {
        for (intent in intents) {
            try {
                context.startActivity(intent)
                return
            } catch (_: RuntimeException) {
                // Some OEMs advertise but reject package-specific Settings destinations.
            }
        }
        vm.notifyUser("系统未提供此入口，请在设置中搜索「精力账本」")
    }
    fun notifications() = open(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg), details()
    )
    val notification = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        revision++
        if (!granted && Build.VERSION.SDK_INT >= 33 &&
            activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == false) {
            notifications()
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = back, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("‹ 返回") }
        Text(CENTER, fontWeight = FontWeight.Bold, fontSize = 19.sp)
    }
    if (state == null) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        return
    }
    Panel(glass = true) {
        val count = state.core.readyCount
        SectionTitle("核心权限 $count/2 已就绪")
        LinearProgressIndicator(progress = { count / 2f }, modifier = Modifier.fillMaxWidth(),
            color = Blue, trackColor = TrackGray)
        prefs?.let { p ->
            val screen = if (p.screen) "已开" else "未开"
            val sleep = if (p.sleep) "已开" else "未开"
            Text("自动采集开关 · 屏幕时间$screen，睡眠识别$sleep", fontSize = 13.sp, color = Sub)
            if (!p.screen || !p.sleep) Text("授权后，请在「自动采集与规则」中开启需要的项目。", fontSize = 13.sp, color = Sub)
        }
        OutlinedButton(onClick = collection, modifier = Modifier.fillMaxWidth()) { Text("自动采集与规则  ›") }
    }
    AccessCard("使用情况访问权限", "核心 · 自动屏幕时间与睡眠", state.core.usage,
        open = { open(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, uri),
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS), details()) })
    AccessCard("忽略电池优化 / 后台无限制", "核心 · 减少后台同步延迟", state.core.background,
        open = { open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, uri),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), details()) }) {
        var expanded by rememberSaveable { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().background(Sky, CardShape).padding(horizontal = 10.dp)) {
            TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
                Text(if (expanded) "收起自启动与省电设置  ∧" else "小米 / OPPO / vivo / 华为保活指引  ∨",
                    color = Blue, fontSize = 13.sp)
            }
            if (expanded) {
                Text("小米 HyperOS、OPPO ColorOS、vivo OriginOS 和华为鸿蒙设备，请在应用详情中开启「自启动」，将省电策略设为「无限制」。部分机型可在「应用启动管理」里允许后台活动。",
                    fontSize = 13.sp, color = Sub, lineHeight = 20.sp)
                TextButton(onClick = { open(details()) }) { Text("打开本应用系统详情  ›") }
            }
        }
    }
    AccessCard("通知权限", "推荐 · 提醒与更新通知", state.notifications, open = {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            try {
                notification.launch(Manifest.permission.POST_NOTIFICATIONS)
            } catch (_: RuntimeException) {
                notifications()
            }
        } else notifications()
    })
    AccessCard("安装应用内更新权限", "可选 · 云更新一键安装", state.installs,
        open = { open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, uri),
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES), details()) })
    AccessCard("读取已安装应用列表", "自动采集 · App 规则页", state.appsVisible,
        open = { open(details()) }, status = if (state.appsVisible) "已就绪" else "去检查") {
        Text(state.appCount?.let { "扫描到 $it 个可启动的第三方应用" } ?: "系统未能返回应用列表",
            color = Ink, fontSize = 13.sp)
        if (!state.appsVisible) {
            Text("如有遗漏，请在应用详情中检查「读取应用列表」权限。", color = Sub, fontSize = 13.sp)
        }
    }
    TestSync(vm, state.core.usage)
}

@Composable
private fun TestSync(vm: LedgerViewModel, granted: Boolean) {
    var busy by remember { mutableStateOf(false) }
    var summary by rememberSaveable { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    Panel(glass = true) {
        Text(if (granted) "仅本次同步屏幕时间和睡眠，符合条件的记录会写入账本。自动采集开关保持原样。"
            else "请先开启使用情况访问权限，即可测试屏幕时间与睡眠同步。", fontSize = 13.sp, color = Sub)
        Button(onClick = {
            busy = true
            summary = null
            problem = null
            vm.runAction {
                val start = SystemClock.elapsedRealtime()
                try {
                    val report = vm.collector.syncReport(testBoth = true)
                    val elapsed = SystemClock.elapsedRealtime() - start
                    val message = "同步完成 · 耗时 ${elapsed}ms"
                    summary = "$message\n屏幕 ${report.screenCount} 条 · 睡眠 ${report.sleepCount} 条 · 写入 ${report.written} 笔"
                    vm.notifyUser("$message · 屏幕 ${report.screenCount} 条 · 睡眠 ${report.sleepCount} 条")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    problem = e.operationDetails("测试同步")
                } finally {
                    busy = false
                }
            }
        }, enabled = granted && !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "正在同步…" else "立即测试同步一次")
        }
        summary?.let { Text(it, color = Ink, fontSize = 14.sp) }
        problem?.let { AiErrorCard(it) }
    }
}
