package com.energy.ledger.ui

import android.app.TimePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*
import com.energy.ledger.domain.EnergyEngine
import java.time.LocalDate
import java.util.Locale

@Composable
fun Mine(vm: LedgerViewModel, profile: Profile, settings: Settings, activities: List<Activity>,
         openPermissions: () -> Unit, openCollection: () -> Unit, manage: () -> Unit) {
    val context = LocalContext.current
    val companion by vm.companion.collectAsStateWithLifecycle()
    val name = companion?.name ?: "提醒酱"
    var mode by rememberSaveable { mutableIntStateOf(0) }
    var character by rememberSaveable { mutableStateOf(false) }
    var reminders by rememberSaveable { mutableStateOf(false) }
    var health by rememberSaveable { mutableStateOf(false) }
    var lan by rememberSaveable { mutableStateOf(false) }
    var updates by rememberSaveable { mutableStateOf(false) }
    var api by rememberSaveable { mutableStateOf(false) }
    val viewport = LocalPageScroll.current
    LaunchedEffect(mode,character,reminders,updates,api,health,lan) { viewport?.scrollTo(0) }
    if (lan) {
        BackHandler { lan = false }
        LanPanel(vm) { lan = false }
        return
    }
    if (health) {
        BackHandler { health = false }
        HealthPanel(vm) { health = false }
        return
    }
    if (reminders) {
        BackHandler { reminders = false }
        ReminderPanel(vm) { reminders = false }
        return
    }
    if (updates) {
        BackHandler { updates = false }
        TextButton(onClick = { updates = false }) { Text("‹  返回偏好设置") }
        UpdatePanel(vm)
        return
    }
    if (character) {
        BackHandler { character = false }
        CompanionPanel(vm) { character = false }
        return
    }
    if (api) {
        BackHandler { api = false }
        TextButton(onClick = { api = false }) { Text("‹  返回偏好设置") }
        ApiPanel(vm, settings)
        return
    }
    Panel(compact = true, glass = true) {
        PreferenceLink(Mark.Book, "使用教程与功能指南", "跟着高亮走 ${GuideTargetId.entries.size} 步，随时重看", CoralInk,
            Modifier.guideTarget(GuideTargetId.REPLAY)) {
            vm.guide.replay()
        }
    }
    PermissionEntry(vm, openPermissions)
    Choices(listOf("偏好设置", "个人模型", "数据备份"), mode) { mode = it }
    when (mode) {
        0 -> {
            Panel {
                SectionTitle("日常偏好")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("显示${name}状态气泡", Modifier.weight(1f), fontSize = 15.sp)
                    Switch(checked = settings.bubble, onCheckedChange = { vm.runAction { vm.settings.showBubble(it) } })
                }
                HorizontalDivider(color = Border)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("日切时间", Modifier.weight(1f), fontSize = 15.sp)
                    TextButton(onClick = {
                        val t = profile.dayCutoffMinutes
                        TimePickerDialog(context, { _, h, m ->
                            vm.runAction { vm.ledger.cutoff(h * 60 + m); vm.selected.value = null }
                        }, t / 60, t % 60, true).show()
                    }) { Text(clockText(profile.dayCutoffMinutes) + "  ›") }
                }
                Text("可选 00:00 至 08:00，修改后仅影响新记录。", color = Sub, fontSize = 12.sp)
            }
            Panel(compact = true, glass = true) {
                HealthLink(vm) { health = true }
                HorizontalDivider(color = Border)
                val link by vm.phoneSync.state.collectAsStateWithLifecycle()
                PreferenceLink(Mark.Share, "电脑同步", when {
                    link.invalid -> "配对信息需要重置"
                    link.address == null -> "局域网加密直连 · 与 Windows 电脑配对"
                    link.automatic -> "已配对 · 前台自动同步"
                    else -> "已配对 · 手动增量同步"
                }, BlueInk) { lan = true }
                HorizontalDivider(color = Border)
                PreferenceLink(Mark.Bell, "通知与自动复盘", "权限体检、定时封账和通知胶囊", CoralInk) { reminders = true }
                HorizontalDivider(color = Border)
                PreferenceLink(Mark.Bubble, "${name}人设与记忆", "头像、官方预设、分享或导入配方", BlueInk) { character = true }
                if (settings.hasKey && settings.bubble)
                    Text("生成气泡时会向所选模型发送人设、记忆、精力区间和主要活动。",color=Sub,fontSize=12.sp)
                HorizontalDivider(color = Border)
                PreferenceLink(Mark.Sliders, "活动管理", "已置顶 ${activities.count { it.isPinnedQuick }} / 6 · 排序、编辑和归档",
                    MintInk, open = manage)
                HorizontalDivider(color = Border)
                PreferenceLink(Mark.Phone, "自动采集与规则", "屏幕时间、应用规则和睡眠识别", BlueInk,
                    Modifier.guideTarget(GuideTargetId.RULES), openCollection)
            }
            Panel(compact = true, glass = true) {
                PreferenceLink(Mark.Star,"API 设置",if (settings.hasKey)
                    settings.provider.label + "  ·  " + settings.current.model else "本地模式 · 可选接入自己的模型", CoralInk) { api = true }
                HorizontalDivider(color = Border)
                PreferenceLink(Mark.Shield,"关于与云更新","v"+com.energy.ledger.BuildConfig.VERSION_NAME+
                    "  ·  检查更新和更新前备份",BlueInk) { updates = true }
            }
        }
        1 -> Models(vm, profile, activities)
        2 -> {
            BackupPanel(vm)
            ResetLedgerPanel(vm)
        }
    }
}

@Composable
internal fun HealthLink(vm: LedgerViewModel, open: () -> Unit) {
    val prefs by vm.healthStore.prefs.collectAsStateWithLifecycle(HealthPrefs())
    PreferenceLink(Mark.Pulse, "系统健康数据", when {
        prefs.connect -> "已选 ${prefs.metrics.size} 项 · 近 ${prefs.days} 天 · ${prefs.exercise.label}"
        prefs.counter -> "手机计步 · 可接入健康连接"
        else -> "睡眠、步数和手表运动 · 可选接入"
    }, MintInk, Modifier.guideTarget(GuideTargetId.HEALTH), open)
}

@Composable
private fun PreferenceLink(mark: Mark, title: String, subtitle: String, accent: Color,
                           modifier: Modifier = Modifier, open: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(modifier.fillMaxWidth().pressDepth(source,.98f).clip(CardShape)
        .clickable(interactionSource=source,indication=null,onClick=open)
        .padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        RoundMark(mark,accent)
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Text(title,fontWeight=FontWeight.SemiBold,fontSize=15.sp,lineHeight=20.sp)
            Text(subtitle,color=Sub,fontSize=12.sp,lineHeight=18.sp)
        }
        Symbol(Mark.Arrow,Muted,Modifier.size(16.dp))
    }
}

@Composable
private fun Models(vm: LedgerViewModel, profile: Profile, activities: List<Activity>) {
    val models by remember(vm) { vm.dao.observeModels() }.collectAsStateWithLifecycle(emptyList())
    val events by remember(vm) { vm.dao.observeEvents() }.collectAsStateWithLifecycle(emptyList())
    val days by remember(vm) { vm.dao.observeDays() }.collectAsStateWithLifecycle(emptyList())
    val today by vm.today.collectAsStateWithLifecycle()
    val active by remember(vm) { vm.dao.observeLogs() }.collectAsStateWithLifecycle(emptyList())
    val count = active.filter { it.logicalDate <= today.toString() }.distinctBy { it.logicalDate }.size
    val stage = EnergyEngine.stage(LocalDate.parse(profile.onboardingStartDate), today, count)
    var resetting by remember { mutableStateOf<ActivityModel?>(null) }
    Panel {
        SectionTitle(when (stage) { "cold_start" -> "样本收集期"; "calibrating" -> "模型校准期"; else -> "模型成熟期" },
            "有效记录 $count 天")
        Text("全局消耗系数  " + String.format(Locale.ROOT, "%.2f", profile.globalDrainScale) +
            "    ·    预测刚好  ${days.count { it.calibrationStatus == "accurate" }} 次", fontSize = 14.sp)
        Text(if (stage == "cold_start") "记录满 8 天解锁个性化速率对比。当前显示先验范围。"
            else "速率按每小时估计，午休按基准段计算。", fontSize = 13.sp, color = Sub)
    }
    activities.forEach { activity ->
        models.filter { it.activityId == activity.id }.forEach { m ->
            val drain = m.polarity == "drain"
            val tint = if (drain) Pink else Green
            var show by rememberSaveable(m.activityId, m.polarity) { mutableStateOf(false) }
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(activity.name, Modifier.weight(1f), fontWeight = FontWeight.Bold)
                    val confidence = when (m.confidenceLevel) { "high" -> "高"; "medium" -> "中"; else -> "低" }
                    Text((if (drain) "消耗" else "恢复") + "  ·  可信度" + confidence,
                        Modifier.background(if (drain) Blush else Mint, RoundedCornerShape(9.dp)).padding(7.dp, 3.dp),
                        color = tint, fontSize = 12.sp)
                }
                if (activity.durationCurveType == "sleep_cap") {
                    Text("主睡眠单独计算当日上限，不参与小时速率学习。", fontSize = 13.sp, color = Sub)
                } else {
                    Text(if (stage == "cold_start") "先验范围  ${number(m.rateMin)}–${number(m.rateMax)}    初值  ${number(m.priorRatePerHour)}"
                        else "先验速率  ${number(m.priorRatePerHour)}    学习速率  ${number(m.learnedRatePerHour)}", fontSize = 14.sp)
                    Text("样本  ${m.sampleCount}    平均绝对残差  ${number(m.emaAbsError)}", color = Sub, fontSize = 13.sp)
                    Row {
                        TextButton(onClick = { show = !show }) { Text(if (show) "收起历史" else "校准历史", color = Blue) }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { resetting = m }) { Text("重置") }
                    }
                    if (show) {
                        val history = events.filter { it.activityId == activity.id && it.polarity == m.polarity }
                        if (history.isEmpty()) Text("暂无校准记录", color = Muted, fontSize = 13.sp)
                        history.forEach { event ->
                            val desc = when (event.triggerType) {
                                "manual_reset" -> "手动重置"
                                "replay" -> "流水重放"
                                else -> "${number(event.oldValue)} → ${number(event.newValue)}"
                            }
                            Text("${event.logicalDate}    $desc", color = Sub, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
    resetting?.let { model ->
        AlertDialog(onDismissRequest = { resetting = null }, title = { Text("重置这项速率？") },
            text = { Text("从先验速率重新学习，保留已有流水。") },
            confirmButton = { TextButton(onClick = {
                vm.runAction { vm.ledger.resetModel(model, today); vm.notifyUser("已重置单项模型") }
                resetting = null
            }) { Text("确认重置") } },
            dismissButton = { TextButton(onClick = { resetting = null }) { Text("取消") } })
    }
}
