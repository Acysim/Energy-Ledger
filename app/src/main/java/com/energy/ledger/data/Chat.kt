package com.energy.ledger.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class ApiConfig(
    val baseUrl: String = "https://api.openai.com/v1",
    val key: String = "",
    val model: String = "gpt-4o-mini",
    val unavailableReason: String? = null,
    val revision: Long = 0L,
    val preferNoThinking: Boolean = true,
    internal val networkUnavailable: () -> Boolean = { false },
    internal val callLimitSeconds: Long = 0
) {
    fun endpoint(): String {
        require(model.isNotBlank()) { "请填写模型名称" }
        return resolveChatCompletionsUrl(baseUrl)
    }
}

class ApiException(val displayMessage: String) : Exception(displayMessage)
data class ChatReply(val content: String, val model: String, val usage: String?)

typealias Chat = OpenAiCompatibleClient

// OkHttp uses SocketTimeoutException for both connect and read timeouts. Track actual
// per-call progress instead of inferring the phase from device-specific exception text.
private class Exchange : EventListener() {
    var phase = RequestPhase.CONNECT
        private set
    override fun requestHeadersStart(call: Call) { phase = RequestPhase.WRITE }
    override fun requestHeadersEnd(call: Call, request: Request) {
        if (request.body == null) phase = RequestPhase.READ
    }
    override fun requestBodyEnd(call: Call, byteCount: Long) { phase = RequestPhase.READ }
}

object OpenAiCompatibleClient {
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .eventListenerFactory { it.request().tag(Exchange::class.java) ?: EventListener.NONE }
            .followRedirects(false).retryOnConnectionFailure(false)
            // OkHttp can retry a 503 with Retry-After: 0 even with connection retries off.
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build()
                else response
            }
            .build()
    }

    /** Connection tests and short messages share the active thinking preference. */
    suspend fun complete(config: ApiConfig, system: String, user: String): ChatReply =
        chat(config, system, user, jsonMode = false)

    suspend fun completeJson(config: ApiConfig, system: String, user: String): ChatReply =
        chat(config, system, user, jsonMode = true)

    suspend fun completeJson(config: ApiConfig, system: String, user: String, maxTokens: Int): ChatReply =
        chat(config, system, user, jsonMode = true, maxTokens = maxTokens)

    private suspend fun chat(config: ApiConfig, system: String, user: String, jsonMode: Boolean, maxTokens: Int? = null): ChatReply =
        withContext(Dispatchers.IO) {
            val url = config.endpoint()
            var payload = buildJsonObject {
                put("model", config.model.trim())
                if (config.preferNoThinking) put("enable_thinking", false)
                if (jsonMode) putJsonObject("response_format") { put("type", "json_object") }
                if (maxTokens != null) put("max_tokens", maxTokens)
                putJsonArray("messages") {
                    if (system.isNotBlank()) addJsonObject { put("role", "system"); put("content", system) }
                    addJsonObject { put("role", "user"); put("content", user) }
                }
            }
            var result = send(config, url, payload)
            // Every retry removes at least one option still present in the previous request.
            while (result.code == 400 || result.code == 422) {
                val rejected = buildSet {
                    if (result.code == 400 && "enable_thinking" in payload && result.rejects(thinkingField))
                        add("enable_thinking")
                    if ("response_format" in payload && result.rejects(formatField))
                        add("response_format")
                }
                if (rejected.isEmpty()) break
                ensureActive()
                payload = JsonObject(payload - rejected)
                result = send(config, url, payload)
            }
            val obj = result.checked(config, url) as? JsonObject
            val choice = (obj?.get("choices") as? JsonArray)?.firstOrNull() as? JsonObject
            val message = choice?.get("message") as? JsonObject
            val content = when (val value = message?.get("content")) {
                is JsonArray -> value.joinToString("") { part ->
                    val item = part as? JsonObject
                    if (item?.get("type").text() in listOf(null, "text", "output_text"))
                        (item?.get("text") ?: part).text().orEmpty() else ""
                }
                else -> value.text()
            }?.trim()
            if (obj == null || content.isNullOrEmpty()) result.invalid(config, url, "接口没有返回有效的消息内容")
            ChatReply(content, obj["model"].text()?.takeIf { it.isNotBlank() } ?: config.model.trim(),
                obj["usage"]?.takeIf { it is JsonObject }?.toString())
        }

    suspend fun models(config: ApiConfig): List<String> = withContext(Dispatchers.IO) {
        val url = resolveModelsUrl(config.baseUrl)
        val result = send(config, url)
        val root = result.checked(config, url)
        val entries = if (root is JsonObject) root["data"] ?: root["models"] else root
        val names = (entries as? JsonArray).orEmpty().mapNotNull { row ->
            val value = if (row is JsonObject) row["id"] ?: row["name"] else row
            value.text()?.trim()?.takeIf { it.isNotBlank() }
        }.distinct()
        if (names.isEmpty()) result.invalid(config, url, "未获取到模型列表，可手动填写模型名")
        names
    }

    private fun JsonElement?.text() = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun send(config: ApiConfig, url: String, payload: JsonObject? = null): Reply {
        val key = config.key.trim()
        require(key.isNotEmpty()) { "请先填写 API Key" }
        require(key.all { it.code in 33..126 }) { "API Key 含空格或无效字符，请重新填写" }
        val exchange = Exchange()
        val request = Request.Builder().url(url).tag(Exchange::class.java, exchange)
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
            .apply {
                if (payload != null) post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            }.build()
        try {
            val call = client.newCall(request)
            if (config.callLimitSeconds > 0) call.timeout().timeout(config.callLimitSeconds, TimeUnit.SECONDS)
            return call.execute().use { response ->
                val raw = if (response.isSuccessful) response.body?.string().orEmpty()
                    else response.peekBody(8192).string()
                val root = runCatching { Json.parseToJsonElement(raw) }.getOrNull()
                Reply(response.code, root, raw)
            }
        } catch (e: IOException) {
            val offline = runCatching { config.networkUnavailable() }.getOrDefault(false)
            fail(config, url, e.networkReason(exchange.phase, offline))
        }
    }

    private class Reply(val code: Int, val root: JsonElement?, val raw: String) {
        fun rejects(field: Regex): Boolean {
            // Some relays echo the request in "input". Inspect only error fields, including
            // FastAPI's 422 detail[].loc, and never combine two unrelated validation errors.
            val error = (root as? JsonObject)?.get("error") ?: root
            fun rejected(value: JsonElement?): Boolean {
                if (value is JsonArray) return value.any(::rejected)
                val reason = when (value) {
                    is JsonObject -> {
                        val detail = value["detail"]
                        if ((detail is JsonArray || detail is JsonObject) && rejected(detail)) return true
                        listOf("message", "code", "param", "type", "detail", "msg", "loc")
                            .mapNotNull { key -> value[key]?.takeIf { it is JsonPrimitive || key == "loc" } }
                            .joinToString(" ")
                    }
                    null -> raw.takeUnless { it.trimStart().startsWith("{") || '<' in it } ?: return false
                    else -> value.toString()
                }
                return field.containsMatchIn(reason) && unsupported.containsMatchIn(reason)
            }
            return rejected(error)
        }

        fun checked(config: ApiConfig, url: String): JsonElement {
            val error = (root as? JsonObject)?.get("error")
            if (code in 200..299 && root !is JsonObject && root !is JsonArray) {
                // A malformed envelope may contain an unclosed reasoning field. Do not copy it.
                val sample = raw.takeUnless { "reasoning" in it || it.trimStart().startsWith("<html", true) }
                fail(config, url, "HTTP $code · JSON 解析失败，接口未返回有效的对象或数组", sample)
            }
            if (code in 200..299 && root != null && (error == null || error == JsonNull)) return root
            val hint = when (code) {
                in 300..399 -> "接口要求重定向，请填写最终地址"
                400, 422 -> "请求参数不兼容，请检查模型和接口"
                401 -> "认证失败，请检查 API Key"
                402 -> "余额不足，请检查账户额度"
                403 -> "访问被拒绝，请检查模型权限"
                404 -> if (url.endsWith("/models")) "未找到模型列表接口，可手动填写模型名"
                    else "未找到接口或模型，请核对 Base URL 和模型名"
                405 -> "请求方式不受支持，请核对接口地址"
                429 -> "请求过于频繁或额度不足，请稍后重试"
                in 500..599 -> "服务商暂时不可用，请稍后重试"
                else -> "接口未返回有效结果，请检查服务配置"
            }
            invalid(config, url, hint)
        }

        fun invalid(config: ApiConfig, url: String, hint: String): Nothing {
            // Never display a full payload, including proxy HTML or echoed request fields.
            val summary = detail(root as? JsonObject) ?: raw.trim().takeIf {
                code !in 200..299 && (root == null || root is JsonPrimitive) &&
                    !it.startsWith("{") && !it.startsWith("[")
            }
            fail(config, url, "HTTP $code · $hint", summary)
        }

        private fun detail(value: JsonElement?): String? = when (value) {
            is JsonObject -> listOf("error", "message", "detail", "msg", "code").firstNotNullOfOrNull { detail(value[it]) }
            is JsonArray -> value.firstNotNullOfOrNull { detail(it) }
            else -> value.text()?.takeIf { it.isNotBlank() }
        }
    }

    private val formatField = Regex("""response[_ -]?format|json[_ -]?(object|mode)|JSON\s*模式""", RegexOption.IGNORE_CASE)
    private val thinkingField = Regex("""\benable[_ -]?thinking\b""", RegexOption.IGNORE_CASE)
    private val unsupported = Regex(
        """unsupported|not[_ -]?(support|allow|permit|available|implemented)|doesn't support|""" +
        """unrecognized|unknown|unexpected|invalid[_ -]?(parameter|value|argument|field|response[_ -]?format)|""" +
        """extra_forbidden|not[_ -]?permitted|extra inputs|incompatible|not[_ -]?valid|""" +
        """不支持|不允许|不兼容|无法使用|未知参数|不识别|无法识别|未识别|参数无效""", RegexOption.IGNORE_CASE)

    private fun fail(config: ApiConfig, url: String, hint: String, detail: String? = null): Nothing {
        val summary = detail?.let { diagnosticExcerpt(it, config.key) }
            ?.takeUnless { '<' in it || '>' in it }
        throw ApiException(listOfNotNull(hint, redact(url, config.key), summary).joinToString("\n"))
    }
}
