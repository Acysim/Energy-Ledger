package com.energy.ledger.data

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException

/** Only app-authored diagnostics may be recorded with a local fallback. */
internal class InvalidAiResult(val reason: String) : IllegalArgumentException(reason)

internal fun <T> decodeAiContent(content: String, schemaError: String, parse: (String) -> T): T {
    val value = try {
        extractJson(content)
    } catch (_: IllegalArgumentException) {
        throw InvalidAiResult("模型回复中未找到完整有效的 JSON")
    }
    return try {
        parse(value)
    } catch (e: InvalidAiResult) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        throw InvalidAiResult(schemaError)
    }
}

internal enum class RequestPhase { CONNECT, WRITE, READ }

internal fun IOException.networkReason(phase: RequestPhase? = null, offline: Boolean = false): String = when {
    this is InterruptedIOException || cause is InterruptedIOException -> when {
        phase == RequestPhase.CONNECT || (phase == null && message.orEmpty().contains("connect", true)) ->
            "连接超时，请核对接口地址或稍后重试"
        phase == RequestPhase.WRITE -> "写入超时，请检查网络后重试"
        else -> "读取超时，模型响应较慢，请切换更快的模型或重试"
    }
    this is SSLException -> "TLS 安全连接失败，请检查服务端证书与设备时间"
    this is ProtocolException -> "服务端响应不符合 HTTP 协议"
    offline -> "当前无网络，请联网后重试"
    this is UnknownHostException -> "DNS 域名解析失败，请核对 Base URL 或切换网络"
    this is NoRouteToHostException -> "无法到达目标网络，请检查网络路由"
    this is ConnectException -> "连接被拒绝或目标不可达，请核对接口地址和端口"
    this is EOFException || "unexpected end of stream" in message.orEmpty() -> "服务端提前结束响应，请重试"
    this is SocketException -> "连接已中断，请稍后重试"
    else -> "请求传输异常（" + javaClass.simpleName + "），请稍后重试"
}

internal fun Throwable.fallbackReason(): String = when (this) {
    is ApiException -> displayMessage.substringBefore('\n') // Omit URL and server-provided details.
    is InvalidAiResult -> reason
    is IOException -> networkReason()
    is IllegalArgumentException -> "接口地址、密钥或模型名无效，请检查 API 设置"
    else -> "无法处理服务商返回的内容"
}

private val secrets = Regex("""(?i)(?:bearer\s+|(?:api[_ -]?key|authorization|access_token)["']?\s*[:=]\s*["']?(?:bearer\s+)?|sk-)[^\s,;"'<>]+""")
private val whitespace = Regex("""[\s\p{Cc}\p{Cf}]+""")

internal fun redact(text: String, key: String): String {
    val secret = key.trim()
    val safe = if (secret.isEmpty()) text else text.replace(secret, "•••")
    return safe.replace(secrets, "•••")
}

internal fun diagnosticExcerpt(content: String, key: String): String? {
    val excerpt = redact(stripThinking(content), key).replace(whitespace, " ").trim()
    return when {
        excerpt.isBlank() -> null
        excerpt.length <= 160 -> excerpt
        else -> excerpt.take(159) + "…"
    }
}

/** Details belong to in-memory UI state only. Use fallbackReason() for persisted reports. */
internal fun Throwable.aiDetails(config: ApiConfig, content: String? = null): String {
    if (this is ApiException) return displayMessage
    val endpoint = runCatching { redact(config.endpoint(), config.key) }.getOrNull()
    val snippet = if (this is InvalidAiResult && content != null) {
        diagnosticExcerpt(content, config.key)?.let { "模型输出片段 · $it" }
            ?: "模型未返回可显示的正文"
    } else null
    return listOfNotNull(fallbackReason(), endpoint, snippet).joinToString("\n")
}
