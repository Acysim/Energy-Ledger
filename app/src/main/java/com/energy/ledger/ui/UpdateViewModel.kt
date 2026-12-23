package com.energy.ledger.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.energy.ledger.BuildConfig
import com.energy.ledger.data.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class UpdateChannel { DIRECT, PAN }
internal data class UpdateRequest(val release: UpdateManifest, val channel: UpdateChannel)

internal sealed interface UpdateStep {
    data class Idle(val message: String = "") : UpdateStep
    data object Checking : UpdateStep
    data class Available(val release: UpdateManifest) : UpdateStep
    data object BackingUp : UpdateStep
    data class Downloading(val source: Int, val bytes: Long, val total: Long?) : UpdateStep
    data object Cancelling : UpdateStep
    data class Ready(val release: UpdateManifest, val apk: File) : UpdateStep
    data class OpenPan(val share: PanDownload) : UpdateStep
    data class Failed(val message: String, val request: UpdateRequest? = null) : UpdateStep
}

/** Neither channel may leave this gate until the local backup is actually on disk. */
internal suspend fun prepareUpdate(
    request: UpdateRequest,
    backup: suspend () -> String,
    download: suspend (UpdateManifest) -> File
): UpdateStep {
    try {
        check(backup().isNotBlank()) { "下载目录没有返回有效的备份位置" }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        return UpdateStep.Failed(e.operationDetails("自动备份失败") + "\n请检查存储权限和剩余空间后重试。", request)
    }
    currentCoroutineContext().ensureActive()
    val release = request.release
    return when (request.channel) {
        UpdateChannel.PAN -> UpdateStep.OpenPan(requireNotNull(release.panDownload))
        UpdateChannel.DIRECT -> UpdateStep.Ready(release, download(release))
    }
}

internal class UpdateViewModel(private val app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("cloud_updates", Context.MODE_PRIVATE)
    private val client = CloudUpdates()
    private val current = MutableStateFlow<UpdateStep>(UpdateStep.Idle())
    val step = current.asStateFlow()
    val minimizeDownload = MutableStateFlow(false)
    val savedSources get() = prefs.getString("sources", "").orEmpty()
    // Keep the old flag only as permission to contact custom URLs.
    val customSourcesTrusted get() = prefs.getBoolean("auto_check", false)
    private val foreground = ForegroundUpdates()
    private val ignoredCode get() = prefs.getInt("ignored_update_version_code", 0)
    private var transfer: Job? = null
    private var activeRequest: UpdateRequest? = null
    private var lastSources = ""

    init {
        // Some ROMs restart the process when permission to install packages is granted.
        val code = prefs.getInt("pending_code", 0)
        if (code > BuildConfig.VERSION_CODE) {
            val pending = UpdateManifest(code, prefs.getString("pending_name", "").orEmpty(),
                apkUrls = emptyList(), sha256 = prefs.getString("pending_sha", null))
            val apk = File(app.cacheDir, "verified-updates/energy-$code.apk")
            current.value = UpdateStep.Checking
            viewModelScope.launch {
                val valid = withContext(Dispatchers.IO) {
                    runCatching {
                        check(apk.inputStream().use { it.updateSha256() }.equals(pending.sha256, true))
                        app.verifyUpdatePackage(apk, pending)
                    }.isSuccess
                }
                if (valid) current.value = UpdateStep.Ready(pending, apk)
                else {
                    dismiss("安装包已失效，请重新检查更新")
                    foreground.expiredInstall(::checkOnOpen)
                }
            }
        } else {
            if (code != 0) dismiss()
        }
    }

    fun onStart() = foreground.start(current.value, ::checkOnOpen)

    fun onStop(changingConfigurations: Boolean) = foreground.stop(changingConfigurations)

    private fun checkOnOpen() =
        checkNow(automaticSourceText(savedSources, customSourcesTrusted), silent = true)

    fun save(sources: String) {
        prefs.edit().putString("sources", customUpdateSources(sources).joinToString("\n"))
            .putBoolean("auto_check", true).apply()
    }

    fun dismiss(message: String = "") {
        prefs.edit().remove("pending_code").remove("pending_name").remove("pending_sha").apply()
        current.value = UpdateStep.Idle(message)
    }

    fun ignore() {
        val release = (current.value as? UpdateStep.Available)?.release ?: return
        if (release.forceUpdate) return
        prefs.edit().putInt("ignored_update_version_code", maxOf(ignoredCode, release.versionCode)).apply()
        dismiss("已忽略 v${release.versionName}，仍可手动检查更新")
    }

    fun checkNow(sources: String, silent: Boolean = false) {
        if (current.value !is UpdateStep.Idle) return
        lastSources = sources
        current.value = UpdateStep.Checking
        viewModelScope.launch {
            current.value = try {
                val info = withContext(Dispatchers.IO) {
                    client.check(updateSources(sources), BuildConfig.VERSION_CODE, ignoredCode, manual = !silent)
                }
                info.promptState(BuildConfig.VERSION_CODE, ignoredCode, manual = !silent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val why = (e as? UpdateFailure)?.message ?: "请检查更新清单地址后重试"
                if (silent) UpdateStep.Idle(why) else UpdateStep.Failed(why)
            }
        }
    }

    fun retryCheck() {
        dismiss()
        checkNow(lastSources)
    }

    fun showOptions(release: UpdateManifest) {
        current.value = UpdateStep.Available(release)
    }

    fun start(vm: LedgerViewModel, channel: UpdateChannel) {
        val release = when (val state = current.value) {
            is UpdateStep.Available -> state.release
            is UpdateStep.Failed -> state.request?.release
            else -> null
        } ?: return
        if (channel == UpdateChannel.PAN && release.panDownload == null) return
        val request = UpdateRequest(release, channel)
        activeRequest = request
        minimizeDownload.value = false
        current.value = UpdateStep.BackingUp
        transfer = viewModelScope.launch {
            val result = try {
                prepareUpdate(request, vm::backupBeforeUpdate, ::download)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UpdateStep.Failed((e as? UpdateFailure)?.message ?: e.operationDetails("下载失败"), request)
            }
            ensureActive()
            if (result is UpdateStep.Ready) {
                prefs.edit().putInt("pending_code", release.versionCode)
                    .putString("pending_name", release.versionName).putString("pending_sha", release.sha256).apply()
            }
            current.value = result
        }
    }

    private suspend fun download(release: UpdateManifest): File {
        current.value = UpdateStep.Downloading(1, 0L, release.apkSizeBytes)
        return withContext(Dispatchers.IO) {
            client.download(release, app.cacheDir, { file -> app.verifyUpdatePackage(file, release) }) { source, bytes, total ->
                ensureActive()
                val before = current.value
                if (before is UpdateStep.Downloading) {
                    current.compareAndSet(before, UpdateStep.Downloading(source, bytes, total))
                }
            }
        }
    }

    fun cancelDownload() {
        if (current.value !is UpdateStep.Downloading) return
        current.value = UpdateStep.Cancelling
        val job = transfer
        job?.cancel()
        client.cancelDownload()
        viewModelScope.launch {
            job?.join()
            val request = activeRequest
            if (request != null) showOptions(request.release) else dismiss("已取消下载")
        }
    }

    override fun onCleared() {
        client.cancelDownload()
        super.onCleared()
    }
}
