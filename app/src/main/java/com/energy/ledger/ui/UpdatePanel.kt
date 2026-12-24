package com.energy.ledger.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.energy.ledger.BuildConfig
import com.energy.ledger.data.PanDownload
import com.energy.ledger.data.UpdateManifest
import com.energy.ledger.data.updateSources
import java.util.Locale

@Composable
fun UpdatePanel(vm: LedgerViewModel) {
    val updater: UpdateViewModel = viewModel()
    val step by updater.step.collectAsStateWithLifecycle()
    var sources by rememberSaveable { mutableStateOf(updater.savedSources) }
    var trustedSources by remember(updater) {
        mutableStateOf(updater.savedSources.takeIf { updater.customSourcesTrusted }.orEmpty())
    }
    val needsTrust = sources.isNotBlank() && sources.trim() != trustedSources
    val valid = remember(sources) { runCatching { updateSources(sources) }.isSuccess }
    val idle = step is UpdateStep.Idle
    fun save() {
        updater.save(sources)
        sources = updater.savedSources
        trustedSources = sources
    }
    Panel(glass = true) {
        SectionTitle("关于与云更新", "v${BuildConfig.VERSION_NAME} · ${BuildConfig.VERSION_CODE}")
        Text("留空使用 Acysim/Energy-Ledger 默认源，依次检查 jsDelivr、gh-proxy 和 GitHub。自定义 HTTPS 地址每行一条。", color = Sub, fontSize = 13.sp)
        OutlinedTextField(sources, { sources = it }, modifier = Modifier.fillMaxWidth(),
            minLines = 2, maxLines = 6, enabled = idle, isError = !valid,
            label = { Text("更新清单 URL") },
            placeholder = { Text("留空使用默认三源") })
        if (!valid) Text("请检查地址，移除账号、密码和片段标记。", color = NightPink, fontSize = 13.sp)
        if (valid && needsTrust) Text("请核对自定义地址。信任并保存后，每次打开应用都会访问这些地址。", color = Blue, fontSize = 13.sp)
        Text("每次打开应用都会检查更新。「稍后」仅关闭本次提醒，「忽略此版本」后有更高版本才会再次提醒。手动检查仍可查看已忽略的版本。",
            color = Sub, fontSize = 12.sp, lineHeight = 18.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { save(); vm.notifyUser("已保存更新设置") }, enabled = idle && valid) {
                Text(if (needsTrust) "信任并保存" else "保存设置")
            }
            Button(onClick = { if (!needsTrust) save(); updater.checkNow(sources) },
                enabled = idle && valid, modifier = Modifier.weight(1f)) {
                Text(if (step == UpdateStep.Checking) "检查中…" else if (needsTrust) "仅检查一次" else "立即检查更新")
            }
        }
        (step as? UpdateStep.Idle)?.message?.takeIf { it.isNotEmpty() }?.let {
            Text(it, fontSize = 13.sp, color = Sub)
        }
        (step as? UpdateStep.Downloading)?.let { current ->
            TextButton(onClick = { updater.minimizeDownload.value = false }) {
                Text("查看下载进度 · 已下载 " + number(current.bytes / 1048576.0) + " MiB")
            }
        }
    }
    RecoverySettings(vm)
}

private fun Context.showMessage(text: String) =
    Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

private fun Context.copyUpdateText(label: String, value: String): Boolean = runCatching {
    checkNotNull(getSystemService(ClipboardManager::class.java))
        .setPrimaryClip(ClipData.newPlainText(label, value))
}.isSuccess

private fun Context.openShare(share: PanDownload): Boolean {
    showMessage("已自动备份本地数据至下载目录")
    if (share.code.isNotEmpty()) {
        val copied = copyUpdateText("网盘提取码", share.code)
        showMessage(if (copied) "已自动复制提取码：${share.code}，正在打开网盘" else "提取码：${share.code}，请手动输入")
    }
    return try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(share.url)))
        true
    } catch (_: RuntimeException) {
        val copied = copyUpdateText("网盘下载链接", share.url)
        showMessage(if (copied) "链接已复制，请在浏览器中粘贴打开" else "请手动复制网盘链接")
        false
    }
}

private fun Context.installAllowed() = runCatching { packageManager.canRequestPackageInstalls() }.getOrDefault(false)

@Composable
private fun UpdateDialog(dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = dismiss) {
        LiquidDialogSurfaceScope {
            Column(Modifier.fillMaxWidth().glass(
                shape = RoundedCornerShape(24.dp),
                surfaceAlpha = 0.80f,
                blurRadius = 16.dp,
                refractionHeight = 14.dp,
                refractionAmount = 24.dp,
                depthEffect = true
            ).verticalScroll(rememberScrollState()).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content)
        }
    }
}

@Composable
private fun ReleaseOptions(release: UpdateManifest, dismiss: () -> Unit, ignore: () -> Unit,
                           choose: (UpdateChannel) -> Unit) {
    UpdateDialog({ if (!release.forceUpdate) dismiss() }) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (release.forceUpdate) "重要更新" else "发现新版本", color = Blue, fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold)
            Text("精力账本 v${release.versionName}", color = Ink, fontWeight = FontWeight.Bold, fontSize = 23.sp)
            val date = release.publishedAt.ifBlank { "发布日期未提供" }
            val size = release.apkSizeBytes?.let { String.format(Locale.ROOT, "%.2f MiB", it / 1048576.0) }
                ?: "大小未提供"
            Text("$date  ·  $size", color = Sub, fontSize = 13.sp)
        }
        Column(Modifier.fillMaxWidth().heightIn(max = 184.dp).background(Sky.copy(alpha = .65f),
            RoundedCornerShape(14.dp)).verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            release.changelog.filter { it.isNotBlank() }.ifEmpty { listOf("本次更新没有附带说明") }.forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.padding(top = 8.dp).size(5.dp).background(Blue, CircleShape))
                    Text(line, color = Ink, fontSize = 14.sp, lineHeight = 21.sp)
                }
            }
        }
        Text("更新前会自动备份账本、人设和头像至 Download/EnergyLedger/backups/。备份不含 API 密钥。",
            Modifier.fillMaxWidth(), color = Sub, fontSize = 12.sp, lineHeight = 18.sp)
        Button(onClick = { choose(UpdateChannel.DIRECT) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Pink)) { Text("应用内直接更新") }
        release.panDownload?.let { share ->
            OutlinedButton(onClick = { choose(UpdateChannel.PAN) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                border = BorderStroke(1.dp, Blue.copy(alpha = .38f))) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(share.label, color = Blue, fontWeight = FontWeight.SemiBold)
                    if (share.code.isNotEmpty()) Text("提取码：${share.code}", color = Sub, fontSize = 12.sp)
                }
            }
        }
        if (!release.forceUpdate) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = ignore) { Text("忽略此版本", color = Sub, fontSize = 13.sp) }
            TextButton(onClick = dismiss) { Text("稍后", color = Sub, fontSize = 13.sp) }
        }
    }
}

@Composable
fun UpdateDialogs(vm: LedgerViewModel) {
    val updater: UpdateViewModel = viewModel()
    val activity = LocalActivity.current
    LifecycleStartEffect(updater) {
        updater.onStart()
        onStopOrDispose { updater.onStop(activity?.isChangingConfigurations == true) }
    }
    val step by updater.step.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var storageChannel by rememberSaveable { mutableStateOf<UpdateChannel?>(null) }
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val channel = storageChannel
        storageChannel = null
        if (granted && channel != null) updater.start(vm, channel)
        else context.showMessage("更新前需要写入下载目录，请允许存储权限后重试")
    }
    fun start(channel: UpdateChannel) {
        if (Build.VERSION.SDK_INT <= 28 && context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED) {
            storageChannel = channel
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else updater.start(vm, channel)
    }

    fun install(ready: UpdateStep.Ready) {
        if (updater.step.value != ready) return
        if (!ready.apk.isFile) {
            updater.dismiss("请重新检查更新")
            vm.notifyUser("找不到已下载的安装包，请重新检查更新")
            return
        }
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", ready.apk)
            context.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            updater.dismiss()
        } catch (_: RuntimeException) {
            context.showMessage("无法启动系统安装器，请检查安装权限")
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val ready = updater.step.value as? UpdateStep.Ready ?: return@rememberLauncherForActivityResult
        if (context.installAllowed()) install(ready)
        else context.showMessage("暂未取得安装许可。允许此来源后可继续安装。")
    }
    when (val state = step) {
        is UpdateStep.Available -> ReleaseOptions(state.release, { updater.dismiss() }, updater::ignore, ::start)
        UpdateStep.BackingUp, UpdateStep.Cancelling -> UpdateDialog({}) {
            SectionTitle(if (state == UpdateStep.BackingUp) "正在备份账本…" else "正在取消下载…")
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Blue)
        }
        is UpdateStep.OpenPan -> {
            var attempted by rememberSaveable(state.share.url) { mutableStateOf(false) }
            LaunchedEffect(state, lifecycle) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    if (!attempted && updater.step.value == state) {
                        attempted = true
                        if (context.openShare(state.share)) updater.dismiss("已打开网盘下载页")
                    }
                }
            }
            if (attempted) UpdateDialog({ updater.dismiss() }) {
                SectionTitle("请在浏览器中打开")
                Text("系统未能打开网盘，请粘贴下载链接。", color = Sub)
                SelectionContainer { Text(state.share.url, color = Blue) }
                if (state.share.code.isNotEmpty()) SelectionContainer { Text("提取码：${state.share.code}") }
                TextButton(onClick = { updater.dismiss() }) { Text("知道了") }
            }
        }
        is UpdateStep.Downloading -> {
            val minimized by updater.minimizeDownload.collectAsStateWithLifecycle()
            if (minimized) return
            val progress = state.total?.takeIf { it > 0 }?.let { (state.bytes.toFloat() / it).coerceIn(0f, 1f) }
            UpdateDialog({ updater.minimizeDownload.value = true }) {
                SectionTitle("下载并校验安装包", "来源 ${state.source}")
                if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Blue)
                else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = Pink)
                val size = number(state.bytes / 1048576.0)
                Text("已下载 $size MiB" + if (progress == null) "" else " · ${(100 * progress).toInt()}%", color = Sub)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = updater::cancelDownload) { Text("取消下载", color = Sub) }
                    TextButton(onClick = { updater.minimizeDownload.value = true }) { Text("收起进度") }
                }
            }
        }
        is UpdateStep.Ready -> {
            var granted by remember { mutableStateOf(context.installAllowed()) }
            var attempted by rememberSaveable(state.release.versionCode) { mutableStateOf(false) }
            LaunchedEffect(state, lifecycle) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    granted = context.installAllowed()
                    if (granted && !attempted) {
                        attempted = true
                        install(state)
                    }
                }
            }
            UpdateDialog({ updater.dismiss() }) {
                SectionTitle("v${state.release.versionName} 已通过校验")
                Text(if (granted) "请在系统安装器中确认更新。" else "请允许精力账本安装应用，返回后继续安装。")
                Button(onClick = {
                    if (context.installAllowed()) install(state)
                    else try {
                        permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${context.packageName}")))
                    } catch (_: RuntimeException) {
                        context.showMessage("请在系统设置中允许精力账本安装应用")
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text(if (granted) "继续安装" else "前往授权") }
                TextButton(onClick = { updater.dismiss() }) { Text("取消", color = Sub) }
            }
        }
        is UpdateStep.Failed -> {
            val request = state.request
            fun back() {
                if (request == null) updater.dismiss() else updater.showOptions(request.release)
            }
            UpdateDialog(::back) {
                SectionTitle("未能完成更新")
                Text(state.message, color = Sub, fontSize = 14.sp)
                Button(onClick = {
                    if (request == null) updater.retryCheck() else start(request.channel)
                }, modifier = Modifier.fillMaxWidth()) { Text("重试") }
                TextButton(onClick = ::back) { Text(if (request == null) "关闭" else "返回更新选项", color = Sub) }
            }
        }
        else -> Unit
    }
}
