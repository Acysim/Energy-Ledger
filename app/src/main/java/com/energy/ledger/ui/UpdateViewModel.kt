package com.energy.ledger.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.energy.ledger.BuildConfig
import com.energy.ledger.data.CloudUpdates
import com.energy.ledger.data.UpdateFailure
import com.energy.ledger.data.UpdateManifest
import com.energy.ledger.data.updateSha256
import com.energy.ledger.data.updateSources
import com.energy.ledger.data.verifyUpdatePackage
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface UpdateStep {
    data class Idle(val message: String = "") : UpdateStep
    data object Checking : UpdateStep
    data class Available(val release: UpdateManifest) : UpdateStep
    data object BackingUp : UpdateStep
    data class BackupFailed(val release: UpdateManifest) : UpdateStep
    data class Downloading(val source: Int, val bytes: Long, val total: Long?) : UpdateStep
    data class Ready(val release: UpdateManifest, val apk: File) : UpdateStep
    data class Failed(val message: String) : UpdateStep
}

/** Shared by the settings page and the app-wide dialog across navigation and rotation. */
internal class UpdateViewModel(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("cloud_updates", Context.MODE_PRIVATE)
    private val client by lazy { CloudUpdates() }
    val step = MutableStateFlow<UpdateStep>(UpdateStep.Idle())
    val minimizeDownload = MutableStateFlow(false)
    val savedSources get() = prefs.getString("sources", "").orEmpty()
    val autoCheck get() = prefs.getBoolean("auto_check", false)

    init {
        // Some ROMs restart the process when permission to install packages is granted.
        val code = prefs.getInt("pending_code", 0)
        if (code > BuildConfig.VERSION_CODE) {
            val pending = UpdateManifest(code, prefs.getString("pending_name", "").orEmpty(),
                apkUrls = emptyList(), sha256 = prefs.getString("pending_sha", null))
            val apk = File(app.cacheDir, "verified-updates/energy-$code.apk")
            step.value = UpdateStep.Checking
            viewModelScope.launch {
                val valid = withContext(Dispatchers.IO) {
                    runCatching {
                        pending.sha256?.takeIf { it.isNotBlank() }?.let { expected ->
                            check(apk.inputStream().use { it.updateSha256() }.equals(expected, true))
                        }
                        app.verifyUpdatePackage(apk, pending)
                    }.isSuccess
                }
                if (valid) step.value = UpdateStep.Ready(pending, apk)
                else dismiss("安装包已失效，请重新检查更新")
            }
        } else {
            if (code != 0) dismiss()
            if (autoCheck && savedSources.isNotBlank()) checkNow(savedSources, silent = true)
        }
    }

    fun save(sources: String, auto: Boolean) {
        val urls = updateSources(sources)
        prefs.edit().putString("sources", urls.joinToString("\n"))
            .putBoolean("auto_check", auto && urls.isNotEmpty()).apply()
    }

    fun dismiss(message: String = "") {
        prefs.edit().remove("pending_code").remove("pending_name").remove("pending_sha").apply()
        step.value = UpdateStep.Idle(message)
    }

    fun checkNow(sources: String, silent: Boolean = false) {
        if (step.value !is UpdateStep.Idle) return
        step.value = UpdateStep.Checking
        viewModelScope.launch {
            step.value = try {
                val info = withContext(Dispatchers.IO) { client.check(updateSources(sources), BuildConfig.VERSION_CODE) }
                if (info.isNewerThan(BuildConfig.VERSION_CODE)) UpdateStep.Available(info)
                else UpdateStep.Idle("当前已是最新版本")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val why = (e as? UpdateFailure)?.message ?: "请检查更新清单地址后重试"
                if (silent) UpdateStep.Idle(why) else UpdateStep.Failed(why)
            }
        }
    }

    fun backupAndDownload(vm: LedgerViewModel) {
        val release = (step.value as? UpdateStep.Available)?.release ?: return
        step.value = UpdateStep.BackingUp
        viewModelScope.launch {
            try {
                vm.backupBeforeUpdate()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                step.value = UpdateStep.BackupFailed(release)
                return@launch
            }
            download(release)
        }
    }

    fun skipFailedBackup() {
        val release = (step.value as? UpdateStep.BackupFailed)?.release ?: return
        viewModelScope.launch { download(release) }
    }

    private suspend fun download(release: UpdateManifest) {
        minimizeDownload.value = false
        step.value = UpdateStep.Downloading(1, 0L, null)
        step.value = try {
            val apk = withContext(Dispatchers.IO) {
                client.download(release, app.cacheDir, { file -> app.verifyUpdatePackage(file, release) }) { source, received, total ->
                    ensureActive()
                    step.value = UpdateStep.Downloading(source, received, total)
                }
            }
            prefs.edit().putInt("pending_code", release.versionCode)
                .putString("pending_name", release.versionName).putString("pending_sha", release.sha256).apply()
            UpdateStep.Ready(release, apk)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            UpdateStep.Failed((e as? UpdateFailure)?.message ?: "下载失败，请检查网络和可用空间后重试")
        }
    }
}
