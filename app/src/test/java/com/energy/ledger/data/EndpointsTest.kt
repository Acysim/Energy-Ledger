package com.energy.ledger.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class EndpointsTest {
    private fun checkPair(input: String, prefix: String) {
        val chat = "$prefix/chat/completions"
        val models = "$prefix/models"
        assertEquals(chat, resolveChatCompletionsUrl(input))
        assertEquals(models, resolveModelsUrl(input))
        assertEquals(chat, resolveChatCompletionsUrl("$chat///"))
        assertEquals(models, resolveModelsUrl("$models/"))
        assertEquals(chat, resolveChatCompletionsUrl(models))
        assertEquals(models, resolveModelsUrl(chat))
    }

    @Test fun providerBaseUrlsResolveBothResources() {
        checkPair("https://api.deepseek.com", "https://api.deepseek.com/v1")
        checkPair("https://api.siliconflow.cn/v1/", "https://api.siliconflow.cn/v1")
        checkPair("https://dashscope.aliyuncs.com/compatible-mode/v1", "https://dashscope.aliyuncs.com/compatible-mode/v1")
        checkPair("https://open.bigmodel.cn/api/paas/v4", "https://open.bigmodel.cn/api/paas/v4")
        checkPair("https://api.moonshot.cn/v1", "https://api.moonshot.cn/v1")
    }

    @Test fun onlyBareOriginsReceiveTheDefaultVersion() {
        val root = "https://relay.example.com"
        checkPair("  $root///  ", "$root/v1")
        checkPair("$root/chat/completions", root)
        checkPair("$root/models", root)
        for (version in 1..4) checkPair(" $root/v$version/// ", "$root/v$version")
    }

    @Test fun relayRoutingAndEncodingSurviveEndpointSwitches() {
        val root = "https://relay.example.com:8443"
        checkPair("$root/a%2Fb/openai/", "$root/a%2Fb/openai")
        checkPair("  $root/vendor/v3/chat/completions/ ", "$root/vendor/v3")
        checkPair("$root/custom/models/", "$root/custom")
        checkPair("$root/v2/tenant", "$root/v2/tenant")
        checkPair("$root/models-preview", "$root/models-preview")
    }

    @Test fun localDevelopmentHostsAllowHttp() {
        for (host in listOf("localhost", "127.0.0.1", "[::1]", "10.0.2.2")) {
            checkPair("http://$host:8080", "http://$host:8080/v1")
        }
    }

    @Test fun invalidInputsAreRejectedWithSafeMessages() {
        val invalid = listOf(
            "", "relay.example.com", "https:///missing-host", "https://relay.example.com:65536",
            "https://relay.example.com/invalid%path", "https://relay.example.com/v\n1",
            "ftp://relay.example.com", "http://relay.example.com", "http://localhost.example.com",
            "https://name:private-value@relay.example.com", "https://@relay.example.com",
            "https://relay.example.com/v1?key=private-value", "https://relay.example.com/#private-value"
        )
        for (input in invalid) {
            for (resolve in listOf(::resolveChatCompletionsUrl, ::resolveModelsUrl)) {
                val failure = assertThrows(IllegalArgumentException::class.java) { resolve(input) }
                assertFalse(failure.message.orEmpty().contains("private-value"))
            }
        }
    }
}
