package com.energy.ledger.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.net.URISyntaxException

private const val CHAT_PATH = "/chat/completions"
private const val MODELS_PATH = "/models"
private val localHosts = setOf("localhost", "127.0.0.1", "::1", "10.0.2.2")

fun resolveChatCompletionsUrl(baseUrl: String): String = resolveEndpoint(baseUrl, CHAT_PATH)

fun resolveModelsUrl(baseUrl: String): String = resolveEndpoint(baseUrl, MODELS_PATH)

private fun resolveEndpoint(baseUrl: String, resource: String): String {
    val input = baseUrl.trim()
    // Reject ambiguous authorities before OkHttp can repair malformed URLs. Never echo input.
    val uri = try {
        URI(input)
    } catch (_: URISyntaxException) {
        throw IllegalArgumentException("请检查 Base URL 的格式")
    }
    val authority = uri.rawAuthority
    require(!authority.isNullOrEmpty()) { "请填写含协议和域名的 Base URL" }
    require('@' !in authority && uri.rawQuery == null && uri.rawFragment == null) {
        "Base URL 不能包含账号、密码、查询参数或片段"
    }
    val url = requireNotNull(input.toHttpUrlOrNull()) { "请检查 Base URL 的协议、域名和端口" }
    require(url.isHttps || url.host in localHosts) { "远程接口请使用 HTTPS" }

    // Only a bare origin implies v1. Preserve explicit versions and custom relay prefixes.
    val path = url.encodedPath.trimEnd('/')
    val prefix = when {
        path.isEmpty() -> "/v1"
        path.endsWith(CHAT_PATH) -> path.removeSuffix(CHAT_PATH)
        path.endsWith(MODELS_PATH) -> path.removeSuffix(MODELS_PATH)
        else -> path
    }
    return url.newBuilder().encodedPath(prefix + resource).build().toString()
}
