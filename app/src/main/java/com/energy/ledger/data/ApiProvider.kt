package com.energy.ledger.data

/** Stable storage IDs are independent of translated labels and menu order. */
enum class ApiProvider(val id: String, val label: String, val baseUrl: String, val models: List<String>) {
    DEEPSEEK("deepseek", "DeepSeek 官方", "https://api.deepseek.com",
        listOf("deepseek-flash", "deepseek-v4-pro")),
    SILICONFLOW("siliconflow", "硅基流动 (SiliconFlow)", "https://api.siliconflow.cn/v1",
        listOf("deepseek-ai/DeepSeek-V3", "Pro/deepseek-ai/DeepSeek-V3", "Qwen/Qwen3-32B", "deepseek-ai/DeepSeek-R1")),
    QWEN("qwen", "阿里云百炼 (Qwen)", "https://dashscope.aliyuncs.com/compatible-mode/v1",
        listOf("qwen3.7-plus")),
    ZHIPU("zhipu", "智谱 BigModel", "https://open.bigmodel.cn/api/paas/v4", listOf("glm-5")),
    KIMI("kimi", "月之暗面 (Kimi)", "https://api.moonshot.cn/v1", listOf("kimi-k3.1-pro")),
    CUSTOM("custom", "自定义中转站 (OpenAI 兼容)", ApiConfig().baseUrl, listOf(ApiConfig().model))
}

data class ApiProfile(
    val provider: ApiProvider,
    val baseUrl: String = provider.baseUrl,
    val model: String = provider.models.first(),
    val hasKey: Boolean = false
) {
    fun canReuseKey(input: String): Boolean = hasKey && runCatching {
        resolveChatCompletionsUrl(baseUrl) == resolveChatCompletionsUrl(input)
    }.getOrDefault(false)
}

data class Settings(
    val provider: ApiProvider = ApiProvider.DEEPSEEK,
    val profiles: Map<ApiProvider, ApiProfile> = ApiProvider.entries.associateWith { ApiProfile(it) },
    val bubble: Boolean = true,
    /** Changes when the active provider, endpoint, model, credential or thinking preference changes. */
    val revision: Long = 0L,
    val preferNoThinking: Boolean = true
) {
    val current get() = profiles.getValue(provider)
    val hasKey get() = current.hasKey
}
