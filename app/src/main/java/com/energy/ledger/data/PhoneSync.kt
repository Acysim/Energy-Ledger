@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.energy.ledger.data

import android.app.Application
import android.os.SystemClock
import android.util.AtomicFile
import com.energy.ledger.sync.LanClient
import com.energy.ledger.sync.LanCredentials
import com.energy.ledger.sync.shortFingerprint
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

@Serializable
private data class LinkRecord(
    val credentials: LanCredentials,
    val cursor: String? = null,
    val automatic: Boolean = false,
    val lastSync: Long = 0,
    val sent: Int = 0,
    val received: Int = 0
) {
    override fun toString() = "LinkRecord(已隐藏)"
    fun display() = PhoneSyncState(
        loaded = true, address = credentials.address, fingerprint = shortFingerprint(credentials.fingerprint),
        automatic = automatic, lastSync = lastSync, sent = sent, received = received
    )
}

@Serializable
private data class EncryptedLink(val key: String, val payload: String)

/** Never expose a pairing token or the sync cursor to a composition or Bundle. */
internal data class PhoneSyncState(
    val loaded: Boolean = false,
    val address: String? = null,
    val fingerprint: String = "",
    val automatic: Boolean = false,
    val lastSync: Long = 0,
    val sent: Int = 0,
    val received: Int = 0,
    val busy: Boolean = false,
    val invalid: Boolean = false,
    val error: String? = null
)

internal class PhoneSync(app: Application, private val ledger: Ledger) {
    private val file = AtomicFile(File(app.noBackupFilesDir, "lan-link-v1.json"))
    private val vault = LanVault()
    private val status = MutableStateFlow(PhoneSyncState())
    val state = status.asStateFlow()

    private companion object {
        // Also serializes overlapping activity instances during destruction/recreation.
        val gate = Mutex()
        var lastAttempt: Long? = null
    }

    private fun read(): LinkRecord? {
        val stream = try {
            file.openRead()
        } catch (e: FileNotFoundException) {
            if (file.baseFile.exists()) throw e
            return null
        }
        val data = stream.use { Json.decodeFromStream<EncryptedLink>(it) }
        return Json.decodeFromString<LinkRecord>(vault.decrypt(data.key, data.payload))
    }

    private fun save(record: LinkRecord) {
        val (key, payload) = vault.encrypt(Json.encodeToString(record))
        val stream = file.startWrite()
        try {
            Json.encodeToStream(EncryptedLink(key, payload), stream)
            file.finishWrite(stream)
        } catch (e: Throwable) {
            file.failWrite(stream)
            throw e
        }
        status.value = record.display()
    }

    suspend fun load() = withContext(Dispatchers.IO) {
        gate.withLock {
            status.value = try {
                read()?.display() ?: PhoneSyncState(loaded = true)
            } catch (_: Exception) {
                PhoneSyncState(loaded = true, invalid = true, error = "无法解锁本机配对信息，请清除后重新配对。")
            }
        }
    }

    private suspend fun operation(block: suspend () -> Unit) = withContext(Dispatchers.IO) {
        if (!gate.tryLock()) return@withContext
        try {
            status.update { it.copy(busy = true, error = null) }
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            status.update { it.copy(error = friendlyLanError(error)) }
        } finally {
            status.update { it.copy(busy = false) }
            gate.unlock()
        }
    }

    suspend fun pair(address: String, code: String, fingerprint: String) = operation {
        if (read() != null) return@operation
        save(LinkRecord(LanClient.pair(address, code, fingerprint)))
        lastAttempt = null
    }

    suspend fun setAutomatic(enabled: Boolean) = operation {
        val previous = read() ?: return@operation
        save(previous.copy(automatic = enabled))
        lastAttempt = null
    }

    suspend fun changeAddress(address: String) = operation {
        val previous = read() ?: return@operation
        // A DHCP address may change. An identity never changes without a new pairing.
        if (LanClient.inspect(address) != previous.credentials.fingerprint) {
            throw IOException("电脑指纹不一致，原地址已保留")
        }
        save(previous.copy(credentials = previous.credentials.copy(address = address)))
    }

    suspend fun sync(auto: Boolean = false, afterEdit: Boolean = false) {
        val current = state.value
        if (current.address == null || (auto && !current.automatic)) return
        operation {
            val previous = read() ?: return@operation
            val now = SystemClock.elapsedRealtime()
            if (auto && (!previous.automatic || !afterEdit && lastAttempt?.let { now - it < 60_000 } == true)) return@operation
            lastAttempt = now
            val job = currentCoroutineContext().job
            val result = ledger.exchangeLan(previous.cursor) {
                job.ensureActive()
                LanClient.sync(previous.credentials, it)
            }
            save(previous.copy(cursor = result.cursor, lastSync = System.currentTimeMillis(),
                sent = result.sent, received = result.received))
            if (result.received > 0) JournalRuntime.changed()
        }
    }

    private fun forget() {
        file.delete()
        runCatching { vault.forget() }
        lastAttempt = null
        status.value = PhoneSyncState(loaded = true)
        check(!file.baseFile.exists()) { "无法清除本机配对文件" }
    }

    suspend fun unlink() = operation { forget() }

    /** Never resume an old peer's foreground sync against a different or restored database. */
    suspend fun replaceLedger(replace: suspend () -> Unit) = withContext(Dispatchers.IO) {
        gate.withLock {
            forget()
            replace()
        }
    }
}

// Only return known client diagnostics. Neither parser errors nor remote response bodies reach UI.
internal fun friendlyLanError(error: Exception): String {
    if (error is GeneralSecurityException) return "无法使用设备密钥，请解锁手机后再试。"
    val message = error.message
    if (message != null && message in setOf(
        "同步期间账本有新记录，已保留，请再同步一次", "配对已失效，请重新配对", "配对码不正确，请核对电脑显示", "配对码失效，请在电脑上生成新码",
        "电脑正在同步，请稍后重试", "同步内容无法读取，请检查两端版本", "电脑端未完成请求，请稍后重试",
        "电脑证书不匹配或已过期。请核对指纹，确认无误后重新配对。", "电脑指纹不一致，原地址已保留",
        "连接超时，请检查电脑端服务和局域网", "无法连接电脑，请检查局域网、端口和防火墙",
        "请输入局域网 IPv4 地址和端口，例如 192.168.1.5:38473", "同步内容超过 32 MiB，请分批同步"
    )) return message
    return "未完成操作，请检查电脑服务、局域网、两端版本和可用存储后重试。"
}
