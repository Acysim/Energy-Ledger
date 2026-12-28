package com.energy.ledger.ui

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun SettingSwitch(label: String, checked: Boolean, onCheck: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 14.sp)
        Switch(checked, onCheckedChange = onCheck)
    }
}

@Composable
private fun ClockSetting(label: String, minute: Int, change: (Int) -> Unit) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = Sub, fontSize = 14.sp)
        TextButton({
            TimePickerDialog(context, { _, h, m -> change(h * 60 + m) }, minute / 60, minute % 60, true).show()
        }) { Text(clockText(minute) + "  ›", color = Blue) }
    }
}

@Composable
internal fun StepSetting(label: String, value: Int, unit: String, range: IntRange, step: Int, change: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 14.sp, color = Sub)
        TextButton({ change((value - step).coerceIn(range)) }, enabled = value > range.first) { Text("−") }
        Text("$value$unit", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        TextButton({ change((value + step).coerceIn(range)) }, enabled = value < range.last) { Text("＋") }
    }
}

@Composable
private fun NoticeHealth(vm: LedgerViewModel) {
    val context = LocalContext.current
    val app = context.applicationContext
    val pkg = app.packageName
    val uri = Uri.parse("package:$pkg")
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    var ready by remember { mutableStateOf(listOf(false, false, false, false)) }
    LaunchedEffect(tick) {
        ready = withContext(Dispatchers.IO) {
            val core = PermissionAccess(app, vm.collector).core()
            listOf(app.noticePermission(), core.usage, core.background, app.exactAccess())
        }
    }
    fun open(vararg options: Intent) {
        for (intent in options.toList() + Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)) {
            if (runCatching { context.startActivity(intent) }.isSuccess) return
        }
        vm.notifyUser("请从系统设置打开精力账本的应用详情")
    }
    fun notificationSettings() = open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg))
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        tick++
        if (!it) notificationSettings()
    }
    fun handle(index: Int) {
        when (index) {
            0 -> if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) request.launch(Manifest.permission.POST_NOTIFICATIONS)
                else notificationSettings()
            1 -> open(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, uri), Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            2 -> open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            3 -> if (Build.VERSION.SDK_INT >= 31) open(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, uri))
        }
    }
    Panel(glass = true) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
            RoundMark(Mark.Shield,BlueInk)
            Column(Modifier.weight(1f)) {
                Text("通知保活体检卡",fontSize=16.sp,fontWeight=FontWeight.Bold)
                Text("${ready.count { it }} / 4 项就绪",color=Sub,fontSize=12.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ready.forEach { granted ->
                    Box(Modifier.width(17.dp).height(7.dp).background(if (granted) Green else Border,
                        androidx.compose.foundation.shape.CircleShape))
                }
            }
        }
        listOf("通知权限", "使用情况访问权限", "忽略电池优化", "精确闹钟").forEachIndexed { i, title ->
            Row(verticalAlignment = Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                Symbol(listOf(Mark.Bell,Mark.Phone,Mark.Bolt,Mark.Clock)[i],
                    if (ready[i]) MintInk else CoralInk,Modifier.size(18.dp))
                Text(title, Modifier.weight(1f), fontSize = 14.sp)
                if (i == 3 && Build.VERSION.SDK_INT < 31) Text("系统支持", color = Green, fontSize = 13.sp)
                else TextButton({ handle(i) }) {
                    Text(if (ready[i]) "已开启  ›" else "去开启  ›", color = if (ready[i]) MintInk else CoralInk)
                }
            }
        }
        Text("未授权也能记账和生成离线复盘。省电限制可能延迟提醒，后台被清理后会在下次调度或打开时补查。",
            color = Sub, fontSize = 12.sp)
        OutlinedButton({
            if (!ready[0]) handle(0)
            else vm.notifyUser(if (NoticeCenter(app).test()) "已发送，请查看通知栏" else "测试渠道已关闭，请检查通知设置")
        }, Modifier.fillMaxWidth()) { Text("发一条测试通知") }
    }
}

@Composable
internal fun ReminderPanel(vm: LedgerViewModel, back: () -> Unit) {
    val p by vm.reminders.collectAsStateWithLifecycle()
    val profile by vm.profile.collectAsStateWithLifecycle()
    val app = LocalContext.current.applicationContext
    fun update(change: (ReminderPrefs) -> ReminderPrefs) {
        vm.runAction {
            vm.reminderStore.update(change)
            JournalSchedule.check(app)
        }
    }
    TextButton(back) { Text("‹  返回偏好设置") }
    SectionTitle("通知与自动复盘")
    NoticeHealth(vm)
    Panel(glass = true) {
        SettingSwitch("每日自动总结", p.autoSummary) { on -> update { it.copy(autoSummary = on) } }
        if (p.autoSummary) {
            ClockSetting("睡前总结", p.summaryAt) { t -> update { it.copy(summaryAt = t) } }
            Text("${clockText(profile?.dayCutoffMinutes ?: 240)} 封账。已配置 Key 且联网时会将汇总、人设和记忆发送给所选模型。无变化不重复请求，失败时自动离线保存。",
                color = Sub, fontSize = 12.sp)
        }
    }
    Panel(glass = true) {
        SectionTitle("场景通知", "可分别关闭")
        Scene.entries.forEach { scene ->
            SettingSwitch(scene.label, scene in p.enabled) { on ->
                update { it.copy(enabled = if (on) it.enabled + scene else it.enabled - scene) }
            }
            if (scene in p.enabled) when (scene) {
                Scene.MORNING -> {
                    Choices(listOf("日切后首次解锁", "指定时间"), if (p.onUnlock) 0 else 1) { i ->
                        update { it.copy(onUnlock = i == 0) }
                    }
                    if (!p.onUnlock) ClockSetting("早安时间", p.morning) { t -> update { it.copy(morning = t) } }
                }
                Scene.RETURN -> StepSetting("连续锁屏", p.awayMinutes, "分钟", 10..360, 5) { n -> update { it.copy(awayMinutes = n) } }
                Scene.GAP -> StepSetting("未记活动", p.gapHours, "小时", 1..12, 1) { n -> update { it.copy(gapHours = n) } }
                Scene.SCREEN -> {
                    StepSetting("连续使用", p.screenMinutes, "分钟", 5..240, 5) { n -> update { it.copy(screenMinutes = n) } }
                    Text("需使用情况访问权限。按本机娱乐、社交和高消耗 App 规则定期检查。", fontSize = 12.sp, color = Sub)
                }
                Scene.NIGHT -> ClockSetting("就寝时间", p.bedtime) { t -> update { it.copy(bedtime = t) } }
                Scene.CAPSULE -> Text("静默显示余额。直接回复仅在本机解析，请写清活动和时长。", fontSize = 12.sp, color = Sub)
                Scene.HEALTH -> Text("仅在接入系统健康后，提醒连续缺觉、静息心率偏高、运动确认或多日回顾。", fontSize = 12.sp, color = Sub)
                else -> Unit
            }
            if (scene != Scene.CAPSULE) HorizontalDivider(color = Border)
        }
    }
    Panel(glass = true) {
        SectionTitle("安静时间")
        StepSetting("同类冷却", p.cooldown, "分钟", 5..360, 5) { n -> update { it.copy(cooldown = n) } }
        StepSetting("逻辑日上限", p.dailyLimit, "条", 1..30, 1) { n -> update { it.copy(dailyLimit = n) } }
        SettingSwitch("全局免打扰", p.quiet) { on -> update { it.copy(quiet = on) } }
        if (p.quiet) {
            ClockSetting("开始", p.quietStart) { t -> update { it.copy(quietStart = t) } }
            ClockSetting("结束", p.quietEnd) { t -> update { it.copy(quietEnd = t) } }
            SettingSwitch("仅允许催睡穿透应用免打扰", p.nightThrough) { on -> update { it.copy(nightThrough = on) } }
        }
        Text("「马上去睡」会暂停所有主动提醒至明早，不受穿透设置影响。静默胶囊、操作回执和测试通知单独显示。",
            color = Sub, fontSize = 12.sp)
    }
    Panel(glass = true) {
        SectionTitle("提醒酱的通知语气")
        SettingSwitch("崩溃保护 · 低于 30% 自动温柔", p.protect) { on -> update { it.copy(protect = on) } }
        SettingSwitch("温柔模式", p.gentle) { on -> update { it.copy(gentle = on) } }
        SettingSwitch("关闭吐槽 · 只报数据", p.noRoast) { on -> update { it.copy(noRoast = on) } }
    }
}
