package com.energy.ledger.data

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody

@Serializable
data class UpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val publishedAt: String = "",
    val changelog: List<String> = emptyList(),
    val apkUrls: List<String>,
    val sha256: String? = null,
    val forceUpdate: Boolean = false
) {
    fun isNewerThan(installedCode: Int) = versionCode > installedCode

    fun validated(): UpdateManifest {
        require(versionCode > 0 && versionName.isNotBlank() && versionName.length <= 64) { "版本信息无效" }
        require(apkUrls.isNotEmpty() && apkUrls.all(::secureUpdateUrl)) { "清单缺少有效的 HTTPS 安装包地址" }
        require(sha256.isNullOrBlank() || sha256.matches(Regex("[a-fA-F0-9]{64}"))) { "清单的 SHA-256 应为 64 位十六进制" }
        return this
    }
}

private fun secureUpdateUrl(url: String): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    return parsed.isHttps && parsed.username.isEmpty() && parsed.password.isEmpty() && parsed.fragment == null
}

fun updateSources(text: String): List<String> = text.lineSequence().map { it.trim() }
    .filter { it.isNotEmpty() }.distinct().toList().also { urls ->
        require(urls.all(::secureUpdateUrl)) { "每行填写一个 HTTPS 清单地址，请去掉账号、密码和片段标记" }
    }

private val manifestJson = Json { ignoreUnknownKeys = true }
private const val MAX_MANIFEST = 256 * 1024L
private const val MAX_APK = 512 * 1024 * 1024L

internal fun InputStream.updateSha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        digest.update(buffer, 0, count)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal class UpdateFailure(message: String) : IOException(message)

private fun Exception.reason() = when (this) {
    is CancellationException -> throw this
    is UpdateFailure -> message
    is SocketTimeoutException -> "请求超时"
    is IOException -> "网络或文件读写失败"
    else -> "请检查清单格式或文件权限"
}

// Keep this HTTP client isolated from BYOK credentials. GitHub Releases needs HTTPS redirects.
class CloudUpdates(private val client: Call.Factory = OkHttpClient.Builder()
    .connectTimeout(12, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .callTimeout(10, TimeUnit.MINUTES)
    .followSslRedirects(false).build()
) {
    fun check(sources: List<String>, installedCode: Int): UpdateManifest {
        require(sources.isNotEmpty()) { "请先填写更新清单地址" }
        var lastError: String? = null
        var current: UpdateManifest? = null
        for (url in sources) {
            try {
                val manifest = fetch(url)
                if (manifest.isNewerThan(installedCode)) return manifest
                current = manifest // A stale mirror may still point to the installed release.
            } catch (e: Exception) {
                lastError = e.reason()
            }
        }
        return current ?: throw UpdateFailure("未能读取更新清单，已尝试 ${sources.size} 个来源。$lastError")
    }

    private fun fetch(url: String): UpdateManifest {
        require(secureUpdateUrl(url))
        val request = Request.Builder().url(url).header("Cache-Control", "no-cache").build()
        val call = client.newCall(request)
        call.timeout().timeout(25, TimeUnit.SECONDS)
        call.execute().use { response ->
            if (response.code != 200) throw UpdateFailure("清单请求返回 HTTP ${response.code}")
            val body = response.body ?: throw UpdateFailure("清单为空")
            if (body.source().request(MAX_MANIFEST + 1)) throw UpdateFailure("清单过大")
            val manifest = try {
                manifestJson.decodeFromString<UpdateManifest>(body.string())
            } catch (_: IllegalArgumentException) {
                throw UpdateFailure("无法解析清单，请检查是否为 JSON 直链")
            }
            return try {
                manifest.validated()
            } catch (e: IllegalArgumentException) {
                throw UpdateFailure(e.message ?: "清单无效")
            }
        }
    }

    /** Resume across mirrors only when they identify the same bytes by hash. */
    fun download(
        manifest: UpdateManifest,
        cache: File,
        verifyPackage: (File) -> Unit,
        progress: (source: Int, bytes: Long, total: Long?) -> Unit
    ): File {
        manifest.validated()
        val partials = File(cache, "pending-updates").apply { mkdirs() }
        val verified = File(cache, "verified-updates").apply { mkdirs() }
        var lastError: String? = null
        val expected = manifest.sha256?.trim()?.lowercase().orEmpty()
        for ((index, url) in manifest.apkUrls.distinct().withIndex()) {
            val id = expected.ifEmpty { url.byteInputStream().use { it.updateSha256() } }
            val part = File(partials, "${manifest.versionCode}-$id.apk")
            partials.listFiles()?.filter { !it.name.startsWith("${manifest.versionCode}-") }?.forEach { it.delete() }
            try {
                val report = { bytes: Long, total: Long? -> progress(index + 1, bytes, total) }
                report(part.length(), null)
                val hasPartial = part.length() > 0
                // An interrupted or changed mirror can make the old prefix invalid.
                for (attempt in 0..1) {
                    try {
                        transfer(url, part, report)
                        if (expected.isNotEmpty() && part.inputStream().use { it.updateSha256() } != expected) {
                            throw UpdateFailure("SHA-256 不匹配，已阻止安装")
                        }
                        verifyPackage(part)
                        break
                    } catch (e: UpdateFailure) {
                        part.delete()
                        if (!hasPartial || attempt == 1) throw e
                    }
                }
                val ready = File(verified, "energy-${manifest.versionCode}.apk")
                if (!part.renameTo(ready)) throw UpdateFailure("无法保存安装包，请检查存储空间")
                verified.listFiles()?.filter { it != ready }?.forEach { it.delete() }
                return ready
            } catch (e: Exception) {
                lastError = e.reason()
            }
        }
        throw UpdateFailure("所有下载源都未成功。$lastError")
    }

    private fun transfer(url: String, file: File, progress: (Long, Long?) -> Unit) {
        val offset = file.length()
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").apply {
            if (offset > 0) header("Range", "bytes=$offset-")
        }.build()
        client.newCall(request).execute().use { response ->
            val body = response.body ?: throw UpdateFailure("安装包为空")
            val append = response.code == 206
            val total = when (response.code) {
                200 -> body.contentLength().takeIf { it >= 0 }
                206 -> rangeSize(response.header("Content-Range"), offset, body)
                416 -> throw UpdateFailure("服务器无法继续上次下载")
                else -> throw IOException("HTTP ${response.code}")
            }
            if (total != null && total > MAX_APK) throw UpdateFailure("安装包过大")
            var downloaded = if (append) offset else 0L
            progress(downloaded, total)
            val buffer = ByteArray(65536)
            body.byteStream().use { input ->
                java.io.FileOutputStream(file, append).use { out ->
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        downloaded += count
                        if (downloaded > (total ?: MAX_APK)) throw UpdateFailure("下载大小异常")
                        out.write(buffer, 0, count)
                        progress(downloaded, total)
                    }
                }
            }
            if (downloaded == 0L || (total != null && downloaded != total)) throw IOException("incomplete")
        }
    }

    private fun rangeSize(header: String?, offset: Long, body: ResponseBody): Long {
        val range = Regex("""bytes (\d+)-(\d+)/(\d+)""").matchEntire(header.orEmpty())?.groupValues
        val total = range?.get(3)?.toLongOrNull()
        if (range == null || total == null || range[1].toLongOrNull() != offset ||
            range[2].toLongOrNull() != total - 1 || offset >= total ||
            (body.contentLength() >= 0L && body.contentLength() != total - offset)
        ) throw UpdateFailure("服务器返回的续传位置异常")
        return total
    }
}
