package com.energy.ledger.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.HealthRationaleActivity
import com.energy.ledger.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun HealthPanel(vm: LedgerViewModel, healthSource: HealthDataSource? = null, back: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val source = healthSource ?: remember(app) { SystemHealth(app) }
    val scope = rememberCoroutineScope()
    val prefs by vm.healthStore.prefs.collectAsStateWithLifecycle(null)
    val p = prefs ?: return
    val busy by HealthRuntime.syncing.collectAsStateWithLifecycle()
    val message by HealthRuntime.status.collectAsStateWithLifecycle()
    val reminders by vm.reminders.collectAsStateWithLifecycle()
    var access by remember { mutableStateOf<HealthAccess?>(null) }
    var autoDialog by rememberSaveable { mutableStateOf(false) }
    fun inspect() {
        scope.launch { access = withContext(Dispatchers.IO) { safelyRead { source.access() } ?: HealthAccess() } }
    }
    var pendingManagement by rememberSaveable { mutableStateOf(false) }
    var guidance by rememberSaveable { mutableStateOf<String?>(null) }
    DisposableEffect(vm) {
        vm.healthPanelActive = true
        onDispose { vm.healthPanelActive = false }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val returning = pendingManagement
        pendingManagement = false
        vm.runAction {
            resumeHealth(vm.healthStore.prefs.first(), returning,
                inspect = { withContext(Dispatchers.IO) { safelyRead { source.access() } ?: HealthAccess() } },
                enable = { vm.healthStore.update { it.copy(connect = it.metrics.isNotEmpty()) } },
                display = { current, reason -> access = current; guidance = reason },
                sync = { HealthRuntime.sync(app, vm.ledger, background = false, source = source) })
        }
    }
    fun update(sync: Boolean = false, change: (HealthPrefs) -> HealthPrefs) {
        vm.runAction {
            vm.healthStore.update(change)
            if (sync) vm.syncBody(force = true)
        }
    }
    val permission = rememberLauncherForActivityResult(
        remember { PermissionController.createRequestPermissionResultContract() }
    ) {
        // ON_RESUME will sync the selected permissions using the incremental cursor.
        inspect()
    }
    val motion = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        inspect()
        update(ok) { it.copy(counter = ok, metrics = if (ok) it.metrics + Metric.STEPS else it.metrics) }
        if (!ok) vm.notifyUser("未开启手机计步，其他功能照常可用")
    }
    fun launch(vararg intents: Intent) {
        if (intents.none { runCatching { context.startActivity(it) }.isSuccess })
            vm.notifyUser("请在系统设置中搜索「健康连接」或「应用权限」")
    }
    val a = access ?: HealthAccess()
    val supported = a.service == HealthService.AVAILABLE
    val allowed = a.grants intersect p.metrics
    val missing = p.metrics - a.grants
    val active = p.connect && allowed.isNotEmpty()
    fun request(permissions: Set<String>) {
        if (!supported || permissions.isEmpty()) return
        if (runCatching { permission.launch(permissions) }.isFailure)
            vm.notifyUser("未能打开授权页，可在健康连接中手动允许读取")
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        TextButton(back) { Text("‹  返回") }
        TextButton({ vm.guide.replay(GuideTargetId.HEALTH) }) { Text("查看健康教程", color = BlueInk) }
        Spacer(Modifier.weight(1f))
        TextButton({ launch(Intent(context, HealthRationaleActivity::class.java)) }) { Text("隐私说明", color = BlueInk) }
    }
    Panel(compact = true, glass = true) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RoundMark(Mark.Pulse, MintInk)
            Column(Modifier.weight(1f)) {
                Text("系统健康数据", fontWeight = FontWeight.Bold, fontSize = 19.sp)
                Hint(when {
                    access == null -> "正在检查设备…"
                    a.service == HealthService.UNAVAILABLE -> "本机暂不支持健康连接"
                    !supported -> "需安装或更新健康连接"
                    !p.connect -> "健康连接可用 · 尚未开启"
                    else -> "已允许 ${allowed.size} / ${p.metrics.size} 项 · 只读"
                })
            }
            if (p.connect) TextButton({ update { it.copy(connect = false, background = false) }
                NoticeCenter(app).cancel(Scene.HEALTH) }) { Text("停用") }
        }
        if (supported || Build.VERSION.SDK_INT >= 34) {
            Button(onClick = {
                pendingManagement = true
                guidance = null
                if (!launchHealthManagement(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS,
                    Build.VERSION.SDK_INT) { context.startActivity(Intent(it)) }) {
                    pendingManagement = false
                    guidance = HEALTH_SETTINGS_HELP
                }
            }, modifier = Modifier.fillMaxWidth()) {
                Text("一键打开健康连接管理（互通小米运动健康 / 手表应用）", fontWeight = FontWeight.Bold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            Hint("互通小米运动健康或手表应用。允许手表应用写入，允许精力账本读取。返回后仅同步下方已选且获准的项目。")
        }
        guidance?.let { Hint(it) }
        if (!supported && access != null) {
            if (a.service == HealthService.UPDATE_REQUIRED) {
                OutlinedButton({
                    val path = "details?id=com.google.android.apps.healthdata"
                    launch(Intent(Intent.ACTION_VIEW, "market://$path".toUri()),
                        Intent(Intent.ACTION_VIEW, "https://play.google.com/store/apps/$path".toUri()))
                }, Modifier.fillMaxWidth()) { Text("安装或更新健康连接") }
            } else Hint("可在下方查看手机计步器是否可用。")
        }
        if (active || p.counter && a.counterGranted) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Hint(if (busy) "正在读取本机数据…" else message ?: "回到前台时自动同步") }
                TextButton({ vm.syncBody(true); inspect() }, enabled = !busy) { Text("立即同步", color = BlueInk) }
            }
        }
    }
    Panel(compact = true, glass = true) {
        Row(Modifier.fillMaxWidth().toggleable(p.watchFirst, role = Role.Switch) { on ->
            update(p.connect) { it.copy(watchFirst = on) }
        }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("优先采用手表/手环数据", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Switch(checked = p.watchFirst, onCheckedChange = null)
        }
        Hint("当手表与手机同日都有步数、睡眠或运动时，优先导入手表数据，不与手机重复叠加；未佩戴时自动回退手机。")
        HorizontalDivider(color = Border)
        SectionTitle("读取范围", "仅限所选项目")
        Metric.entries.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { metric ->
                    val checked = metric in p.metrics
                    val shape = RoundedCornerShape(14.dp)
                    val tint = if (checked) BlueInk else Sub
                    val icon = when (metric) {
                        Metric.SLEEP -> Mark.Moon
                        Metric.STEPS -> Mark.Steps
                        Metric.EXERCISE -> Mark.Bolt
                        Metric.HEART -> Mark.Heart
                        Metric.RESTING -> Mark.Leaf
                        Metric.HRV -> Mark.Pulse
                    }
                    Row(Modifier.weight(1f).clip(shape).background(if (checked) Sky else CanvasBg)
                        .toggleable(checked, role = Role.Checkbox) { on ->
                            update(p.connect && on && metric in a.grants) {
                                val selected = if (on) it.metrics + metric else it.metrics - metric
                                it.copy(metrics = selected, counter = it.counter && Metric.STEPS in selected,
                                    connect = it.connect && selected.isNotEmpty(), background = it.background && selected.isNotEmpty())
                            }
                        }.padding(horizontal = 9.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Symbol(icon, tint, Modifier.size(16.dp))
                        Text(when (metric) {
                            Metric.SLEEP -> "睡眠分期"
                            Metric.EXERCISE -> "运动"
                            Metric.HRV -> "HRV"
                            else -> metric.title
                        }, Modifier.weight(1f), fontSize = 13.sp, color = tint, fontWeight = FontWeight.SemiBold)
                        if (checked) Symbol(Mark.Check, tint, Modifier.size(14.dp))
                    }
                }
            }
        }
        if (supported) {
            if (!p.connect || missing.isNotEmpty()) Button({
                update(missing.isEmpty()) { it.copy(connect = true) }
                if (missing.isNotEmpty()) request(missing.map { it.permission }.toSet())
            }, Modifier.fillMaxWidth(), enabled = p.metrics.isNotEmpty()) {
                Text(if (!p.connect) "接入健康连接" else "允许读取剩余 ${missing.size} 项")
            }
            if (p.connect && missing.isNotEmpty()) Hint("未授权 · " + missing.joinToString("、") { it.title })
            if (a.supportsBackground && active) {
                SettingSwitch("允许后台同步", p.background && a.backgroundGranted) { on ->
                    update { it.copy(background = on) }
                    if (on && !a.backgroundGranted) request(setOf(BACKGROUND_READ))
                }
                Hint("锁屏后也可按系统调度同步。若未授权，会在下次打开时补齐。")
            } else if (active) Hint("当前系统未提供后台读取，打开应用即可同步。")
        }
        SectionTitle("回溯范围")
        Choices(listOf("近 7 天", "近 14 天"), if (p.days == 7) 0 else 1) { n ->
            update(true) { it.copy(days = if (n == 0) 7 else 14) }
        }
    }
    Panel(compact = true, glass = true) {
        SectionTitle("运动怎么记")
        Choices(ExerciseMode.entries.map { it.label }, p.exercise.ordinal) { n ->
            val mode = ExerciseMode.entries[n]
            if (mode == ExerciseMode.AUTO && p.exercise != mode) autoDialog = true
            else update(true) { it.copy(exercise = mode) }
        }
        Hint(when (p.exercise) {
            ExerciseMode.REFERENCE -> "只在身体趋势里查看，不生成建议或流水。"
            ExerciseMode.ASK -> "在「健康 × 精力」中确认。新结束且满 20 分钟的空白运动，还可在通知栏直接入账。"
            ExerciseMode.AUTO -> "仅补齐空白时段，修改、删除或忽略过的运动不会重记。"
        })
        HorizontalDivider(color = Border)
        StepSetting("睡眠目标", p.sleepGoal, "分", 300..600, 15) { goal -> update { it.copy(sleepGoal = goal) } }
        SettingSwitch("身体状态与运动提醒", Scene.HEALTH in reminders.enabled) { on ->
            vm.runAction { vm.reminderStore.update { it.copy(enabled = if (on) it.enabled + Scene.HEALTH else it.enabled - Scene.HEALTH) } }
        }
        Hint("仅提醒连续缺觉、静息心率偏高、运动确认和多日回顾，遵守免打扰与每日上限。")
    }
    Panel(compact = true, glass = true) {
        SectionTitle("手机计步器", "低功耗补充")
        if (a.hasCounter) {
            SettingSwitch("健康连接没有步数时使用", p.counter && a.counterGranted) { on ->
                if (on && !a.counterGranted) {
                    if (runCatching { motion.launch(Manifest.permission.ACTIVITY_RECOGNITION) }.isFailure)
                        vm.notifyUser("请在系统设置中允许身体活动权限")
                } else update(on) { it.copy(counter = on, metrics = if (on) it.metrics + Metric.STEPS else it.metrics) }
            }
            Hint("首次建立基准，后续只计入当天的净增量。设备重启、长时间停采或日切可能少记，不与健康连接的步数相加。")
        } else Hint("未发现系统硬件计步器，其他数据仍可独立读取。")
    }
    Panel(glass = true) {
        SectionTitle("手表数据怎么进来")
        Hint("不用去小米运动健康里找同步开关。点上方「一键打开健康连接管理」，在系统的「应用权限」列表中分别打开两个应用。")
        Hint("允许小米运动健康或手表配套应用写入所需项目，再允许精力账本读取相同项目。返回本页会自动检查授权并同步已有记录。")
        Hint("华为、OPPO、三星、Zepp 等也可按此方式连接。支持情况随地区和版本而异。若应用未列出或没有写入数据，账本无法代为读取，可用手机计步器或手动记录。")
    }
    if (autoDialog) AlertDialog(onDismissRequest = { autoDialog = false }, title = { Text("自动补齐运动？") },
        text = { Text("近 ${p.days} 天及之后的空白运动时段会入账并重算当天精力。步行记为散步，跑步、骑行和力量等记为运动。") },
        confirmButton = { TextButton({ autoDialog = false; update(true) { it.copy(exercise = ExerciseMode.AUTO) } }) { Text("开启自动入账") } },
        dismissButton = { TextButton({ autoDialog = false }) { Text("取消") } })
}

@Composable
private fun Hint(text: String) {
    Text(text, color = Sub, fontSize = 12.sp, lineHeight = 18.sp)
}
