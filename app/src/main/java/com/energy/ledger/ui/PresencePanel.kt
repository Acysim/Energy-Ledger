package com.energy.ledger.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.energy.ledger.data.*

@Composable
internal fun PresencePanel(vm: LedgerViewModel, usageAllowed: Boolean) {
    val context = LocalContext.current
    val store = remember(context) { PresenceStore(context) }
    val value by store.options.collectAsStateWithLifecycle(null)
    val options = value ?: return
    val music = ComponentName(context, MediaPresenceService::class.java)
    val site = ComponentName(context, BrowserContextService::class.java)
    var accessibility by remember { mutableStateOf(false) }
    var listener by remember { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf<String?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        accessibility = runCatching {
            context.getSystemService(AccessibilityManager::class.java)
                ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .orEmpty().any { it.resolveInfo.serviceInfo.let { svc -> ComponentName(svc.packageName, svc.name) == site } }
        }.getOrDefault(false)
        listener = runCatching {
            if (Build.VERSION.SDK_INT >= 27)
                context.getSystemService(NotificationManager::class.java)?.isNotificationListenerAccessGranted(music) == true
            else Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == music }
        }.getOrDefault(false)
    }
    fun open(web: Boolean) {
        val intents = buildList {
            if (web) add(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) else {
                if (Build.VERSION.SDK_INT >= 30) add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, music.flattenToString()))
                add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        if (intents.none { runCatching { context.startActivity(it) }.isSuccess })
            vm.notifyUser(if (web) "请在系统设置中搜索「无障碍」并选择精力账本 · 网页识别"
                else "请在系统设置中搜索「通知使用权」并选择精力账本 · 听歌识别")
    }
    val ready = options.screen && usageAllowed
    Panel(compact = true, glass = true) {
        SectionTitle("网页、听歌与游戏", "仅按需开启")
        Text(if (ready) "游戏按系统分类和常见手游包名识别。可在规则里调整。"
            else "请先开启上方「屏幕使用时长自动导入」并允许使用情况访问。", color = Sub, fontSize = 13.sp)
        CollectionSwitch("网页识别", options.web, ready || options.web) { on ->
            if (on) confirm = "web" else vm.runAction { store.saveWeb(false) }
        }
        Text("仅匹配支持的浏览器和已配置的域名。未匹配时仍按浏览器统计，不保存网址、搜索词或网页内容。",
            color = Sub, fontSize = 12.sp, lineHeight = 18.sp)
        if (options.web || accessibility) TextButton({ open(true) }) {
            Text(if (accessibility) "无障碍已授权 · 管理" else "未授权 · 打开无障碍设置", color = BlueInk)
        }
        HorizontalDivider(color = Border)
        CollectionSwitch("听歌识别", options.media, ready || options.media) { on ->
            if (on) confirm = "media" else vm.runAction { store.saveMedia(false) }
        }
        Text("只统计支持的音乐和播客应用实际播放的时段。暂停即停止，不读取歌名、消息或通知正文。",
            color = Sub, fontSize = 12.sp, lineHeight = 18.sp)
        if (options.media || listener) TextButton({ open(false) }) {
            Text(if (listener) "通知使用权已授权 · 管理" else "未授权 · 打开通知使用权", color = BlueInk)
        }
        if (options.media) {
            CollectionSwitch("游戏与前台活动优先", options.exclusive) { vm.runAction { store.saveExclusive(it) } }
            Text(if (options.exclusive) "前台操作时不重复计算后台音乐，离开后自动恢复。"
                else "不同应用可以同时入账，可能重复计算精力。", color = Sub, fontSize = 12.sp)
        }
        Text("识别开关仅在本机生效。配对同步和导出备份包含已保存的规则与流水。", color = Sub, fontSize = 12.sp)
    }
    confirm?.let { kind ->
        val web = kind == "web"
        val granted = if (web) accessibility else listener
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text(if (web) "开启网页识别？" else "开启听歌识别？") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (web) "系统无障碍权限可查看屏幕内容。精力账本只在支持的浏览器中匹配静态地址栏或站点标题，跳过输入框，不操作屏幕。"
                        else "系统通知使用权范围较广。精力账本只用它访问媒体会话，判断支持的播放器是否在播放，不收集通知内容。")
                    Text("本机暂存站点键、浏览器或播放器包名和时间。仅回看近 48 小时，读取时清理过期片段。可随时停用或在系统设置中撤销授权。")
                    if (!granted) Text("在系统列表中选择「精力账本 · " + (if (web) "网页识别" else "听歌识别") + "」。")
                }
            },
            confirmButton = { TextButton({
                confirm = null
                vm.runAction {
                    if (web) store.saveWeb(true) else store.saveMedia(true)
                    if (!granted) open(web)
                }
            }) { Text(if (granted) "开启" else "前往授权") } },
            dismissButton = { TextButton({ confirm = null }) { Text("取消") } })
    }
}
