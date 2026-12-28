package com.energy.ledger.ui

import android.Manifest
import android.content.Intent
import android.provider.Settings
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
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { inspect() }
    fun update(sync: Boolean = false, change: (HealthPrefs) -> HealthPrefs) {
        vm.runAction {
            vm.healthStore.update(change)
            if (sync) vm.syncBody(force = true)
        }
    }
    val permission = rememberLauncherForActivityResult(
        remember { PermissionController.createRequestPermissionResultContract() }
    ) {
        inspect()
        vm.syncBody(force = true)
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
        Hint("选好想看的指标，隔几天回来就有一份回顾。未授权时仍可手动记账或通过使用情况估算睡眠。")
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
            TextButton({ launch(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${app.packageName}".toUri())) }) {
                Text("管理系统授权  ›", color = BlueInk)
            }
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
            SettingSwitch("缺少健康步数授权时使用", p.counter && a.counterGranted) { on ->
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
        Hint("可在小米运动健康、华为运动健康、OPPO 健康、三星健康、Zepp 或 Google Fit 中查找「同步至 Health Connect / 健康连接」，允许写入所选项目，再回这里授权读取。")
        Hint("支持情况取决于品牌、地区及版本。没有同步选项或手表没有写入的项目会自动略过。")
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
