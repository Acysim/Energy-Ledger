package com.energy.ledger.ui

import android.app.TimePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    var subPage by rememberSaveable { mutableStateOf(MineSubPage.ROOT) }
    BackHandler(enabled = subPage != MineSubPage.ROOT) { subPage = MineSubPage.ROOT }
    AnimatedContent(
        targetState = subPage,
        transitionSpec = {
            liquidPushPopTransition(pushing = targetState != MineSubPage.ROOT)
        },
        label = "mineSubPage"
    ) { page ->
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (page) {
                MineSubPage.UPDATES -> {
                    TextButton(onClick = { subPage = MineSubPage.ROOT }) { Text("‹  返回偏好设置") }
                    UpdatePanel(vm)
                }
                MineSubPage.CHARACTER -> {
                    CompanionPanel(vm) { subPage = MineSubPage.ROOT }
                }
                MineSubPage.API -> {
                    TextButton(onClick = { subPage = MineSubPage.ROOT }) { Text("‹  返回偏好设置") }
                    ApiPanel(vm, settings)
                }
                MineSubPage.ROOT -> {
                    PermissionEntry(vm, openPermissions)
                    Choices(listOf("偏好设置", "个人模型", "数据备份"), mode) { mode = it }
                    AnimatedContent(
                        targetState = mode,
                        transitionSpec = {
                            liquidLateralTransition(forward = targetState > initialState)
                        },
                        label = "mineMode"
                    ) { activeMode ->
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            when (activeMode) {
                                0 -> {
                                    Panel {
                                        SectionTitle("日常偏好")
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text("显示${name}状态气泡", Modifier.weight(1f), fontSize = 15.sp)
                                            LiquidSwitch(checked = settings.bubble, onCheckedChange = { vm.runAction { vm.settings.showBubble(it) } })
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
                                    Panel(Modifier.clickable { subPage = MineSubPage.CHARACTER }) {
                                        SectionTitle("${name}人设与记忆", "编辑  ›")
                                        Text("改名、头像、一键解析设定与自定义暖心话", color = Sub, fontSize = 13.sp)
                                        if (settings.hasKey && settings.bubble) Text("首页生成提醒时会向所选模型发送人设、记忆、精力区间和主要活动。",
                                            color = Sub, fontSize = 12.sp)
                                    }
                                    Panel(Modifier.clickable(onClick = manage)) {
                                        SectionTitle("活动管理", "已置顶 ${activities.count { it.isPinnedQuick }} / 6  ›")
                                        Text("新增与编辑活动、调整顺序、恢复归档", color = Sub, fontSize = 13.sp)
                                    }
                                    Panel(Modifier.clickable(onClick = openCollection)) {
                                        SectionTitle("自动采集与规则", "设置  ›")
                                        Text("屏幕使用时长、App 规则与睡眠识别", color = Sub, fontSize = 13.sp)
                                    }
                                    Panel(Modifier.clickable { subPage = MineSubPage.UPDATES }) {
                                        SectionTitle("关于与云更新", "v" + com.energy.ledger.BuildConfig.VERSION_NAME + "  ›")
                                        Text("检查新版本、管理更新来源和更新前备份", color = Sub, fontSize = 13.sp)
                                    }
                                    Panel(Modifier.clickable { subPage = MineSubPage.API }) {
                                        SectionTitle("API 设置", if (settings.hasKey) "已启用  ›" else "本地模式  ›")
                                        Text(settings.provider.label + "  ·  " + settings.current.model, fontSize = 13.sp, color = Sub)
                                    }
                                }
                                1 -> Models(vm, profile, activities)
                                2 -> {
                                    BackupPanel(vm)
                                    DemoPanel(vm)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private enum class MineSubPage { ROOT, UPDATES, CHARACTER, API }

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
