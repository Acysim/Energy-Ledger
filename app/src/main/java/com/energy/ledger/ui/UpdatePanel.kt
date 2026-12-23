package com.energy.ledger.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.energy.ledger.BuildConfig
import com.energy.ledger.data.updateSources

@Composable
fun UpdatePanel(vm: LedgerViewModel) {
    val updater: UpdateViewModel = viewModel()
    val step by updater.step.collectAsStateWithLifecycle()
    var sources by rememberSaveable { mutableStateOf(updater.savedSources) }
    var auto by rememberSaveable { mutableStateOf(updater.autoCheck) }
    val valid = remember(sources) { runCatching { updateSources(sources) }.isSuccess }
    val idle = step is UpdateStep.Idle
    fun save() {
        auto = auto && sources.isNotBlank()
        updater.save(sources, auto)
        sources = updater.savedSources
    }
    Panel {
        SectionTitle("关于与云更新", "v${BuildConfig.VERSION_NAME} · ${BuildConfig.VERSION_CODE}")
        Text("每行填一个可信的 HTTPS 清单地址。主站不可用时会按顺序尝试镜像。", color = Sub, fontSize = 13.sp)
        OutlinedTextField(sources, { sources = it }, modifier = Modifier.fillMaxWidth(),
            minLines = 2, maxLines = 6, enabled = idle, isError = !valid,
            label = { Text("更新清单 URL") },
            placeholder = { Text("https://example.com/update-manifest.json") })
        if (!valid) Text("请检查地址，移除账号、密码和片段标记。", color = Orange, fontSize = 13.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("启动时自动检查更新", Modifier.weight(1f), fontSize = 15.sp)
            Switch(checked = auto, enabled = idle && valid && sources.isNotBlank(), onCheckedChange = {
                auto = it
                save()
            })
        }
        Text("只在发现新版本时提醒。下载和安装都由你确认。", color = Sub, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { save(); vm.notifyUser("已保存更新设置") }, enabled = idle && valid) {
                Text("保存地址")
            }
            Button(onClick = { save(); updater.checkNow(sources) },
                enabled = idle && valid && sources.isNotBlank(), modifier = Modifier.weight(1f)) {
                Text(if (step == UpdateStep.Checking) "检查中…" else "立即检查更新")
            }
        }
        (step as? UpdateStep.Idle)?.message?.takeIf { it.isNotEmpty() }?.let {
            Text(it, fontSize = 13.sp, color = Sub)
        }
        (step as? UpdateStep.Downloading)?.let { current ->
            TextButton(onClick = { updater.minimizeDownload.value = false }) {
                Text("查看下载进度 · 已下载 " + number(current.bytes / 1048576.0) + " MB")
            }
        }
    }
    RecoverySettings(vm)
}

@Composable
fun UpdateDialogs(vm: LedgerViewModel) {
    val updater: UpdateViewModel = viewModel()
    val step by updater.step.collectAsStateWithLifecycle()
    val context = LocalContext.current
    fun install(ready: UpdateStep.Ready) {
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
        } catch (_: Exception) {
            vm.notifyUser("无法启动系统安装器，请检查安装权限")
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val ready = updater.step.value as? UpdateStep.Ready ?: return@rememberLauncherForActivityResult
        if (context.packageManager.canRequestPackageInstalls()) install(ready)
        else vm.notifyUser("暂未取得安装许可。允许此来源后可继续安装。")
    }
    when (val state = step) {
        is UpdateStep.Available -> {
            val release = state.release
            AlertDialog(onDismissRequest = { updater.dismiss() },
                title = { Text(if (release.forceUpdate) "重要更新 v${release.versionName}" else "发现新版本 v${release.versionName}") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (release.publishedAt.isNotBlank()) Text(release.publishedAt, color = Sub, fontSize = 13.sp)
                        release.changelog.forEach { Text("•  $it") }
                        HorizontalDivider()
                        Text("更新前会在本机保存一份含账本、人设和头像的 JSON 备份。请妥善保管。", color = Sub, fontSize = 13.sp)
                    }
                },
                confirmButton = { Button(onClick = { updater.backupAndDownload(vm) }) { Text("备份并更新") } },
                dismissButton = { TextButton(onClick = { updater.dismiss() }) { Text("稍后") } })
        }
        UpdateStep.BackingUp -> AlertDialog(onDismissRequest = {}, title = { Text("正在备份账本…") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
        is UpdateStep.BackupFailed -> AlertDialog(onDismissRequest = { updater.dismiss() },
            title = { Text("自动备份失败") },
            text = { Text("未能完成本次更新前备份。建议检查存储空间或手动导出账本，再重试。仍要继续下载吗？") },
            confirmButton = { TextButton(onClick = updater::skipFailedBackup) { Text("跳过备份并继续", color = Orange) } },
            dismissButton = { Button(onClick = { updater.dismiss() }) { Text("取消更新") } })
        is UpdateStep.Downloading -> {
            val minimized by updater.minimizeDownload.collectAsStateWithLifecycle()
            if (minimized) return
            val progress = state.total?.takeIf { it > 0 }?.let { (state.bytes.toFloat() / it).coerceIn(0f, 1f) }
            AlertDialog(onDismissRequest = { updater.minimizeDownload.value = true }, title = { Text("下载并校验安装包") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        val size = number(state.bytes / 1048576.0)
                        Text("下载源 ${state.source} · $size MB" + if (progress == null) "" else " · ${(100 * progress).toInt()}%")
                    }
                }, confirmButton = {
                    TextButton(onClick = { updater.minimizeDownload.value = true }) { Text("收起进度") }
                })
        }
        is UpdateStep.Ready -> {
            val granted = context.packageManager.canRequestPackageInstalls()
            AlertDialog(onDismissRequest = { updater.dismiss() },
                title = { Text("v${state.release.versionName} 已通过校验") },
                text = { Text(if (granted) "接下来请在系统安装器中确认更新。" else "请先允许精力账本安装应用，返回后继续安装。") },
                confirmButton = {
                    Button(onClick = {
                        if (context.packageManager.canRequestPackageInstalls()) install(state)
                        else try {
                            permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:${context.packageName}")))
                        } catch (_: Exception) {
                            vm.notifyUser("请在系统设置中允许精力账本安装应用")
                        }
                    }) { Text(if (granted) "继续安装" else "前往授权") }
                },
                dismissButton = { TextButton(onClick = { updater.dismiss() }) { Text("取消") } })
        }
        is UpdateStep.Failed -> AlertDialog(onDismissRequest = { updater.dismiss() },
            title = { Text("未能完成更新") }, text = { Text(state.message) },
            confirmButton = { TextButton(onClick = { updater.dismiss() }) { Text("知道了") } })
        else -> Unit
    }
}
