package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [v12.35.0] 云端大模型：配置解析 / 密钥混淆 / SSE 载荷解析的纯函数回归。 */
class CloudModelTest {

    @Test
    fun providersArePresetAndOpenAICompatible() {
        // 预设（国内+国外）端点必须是 https 的 /chat/completions；自定义项端点是空的，单独校验
        val presets = CloudProviders.ALL.filter { it.id != CUSTOM_PROVIDER_ID }
        assertTrue(presets.size >= 10)
        assertTrue(presets.all { it.endpoint.startsWith("https://") })
        assertTrue(presets.all { it.endpoint.contains("/chat/completions") })
        assertTrue(presets.all { it.defaultModels.isNotEmpty() })
        // 国内主流
        assertTrue(CloudProviders.ALL.any { it.id == "deepseek" })
        assertTrue(CloudProviders.ALL.any { it.id == "qwen" })
        assertTrue(CloudProviders.ALL.any { it.id == "glm" })
        // 国外主流
        assertTrue(CloudProviders.ALL.any { it.id == "openai" })
        assertTrue(CloudProviders.ALL.any { it.id == "claude" })
        assertTrue(CloudProviders.ALL.any { it.id == "gemini" })
        assertTrue(CloudProviders.ALL.any { it.id == "groq" })
        assertTrue(CloudProviders.ALL.any { it.id == "openrouter" })
        assertTrue(CloudProviders.ALL.any { it.id == "mistral" })
    }

    @Test
    fun providerGroupsAreComplete() {
        assertEquals(5, CloudProviders.byGroup(ProviderGroup.DOMESTIC).size)
        assertEquals(6, CloudProviders.byGroup(ProviderGroup.OVERSEAS).size)
        assertEquals(1, CloudProviders.byGroup(ProviderGroup.CUSTOM).size)
        assertEquals(CUSTOM_PROVIDER_ID, CloudProviders.byGroup(ProviderGroup.CUSTOM).first().id)
        // Claude 需附带 anthropic-version 头
        assertTrue(CloudProviders.byId("claude")!!.extraHeaders["anthropic-version"] == "2023-06-01")
    }

    @Test
    fun customEndpointNormalization() {
        // 只填域名 → 补 https + /v1/chat/completions
        assertEquals("https://api.example.com/v1/chat/completions",
            CloudProviders.parseEndpoint("api.example.com"))
        // 填到 /v1 → 补 /chat/completions
        assertEquals("https://api.example.com/v1/chat/completions",
            CloudProviders.parseEndpoint("https://api.example.com/v1/"))
        // 完整地址 → 原样（去尾斜杠）
        assertEquals("https://my.server/openai/v1/chat/completions",
            CloudProviders.parseEndpoint("https://my.server/openai/v1/chat/completions/"))
        // 本地服务 http 地址保留 http
        assertEquals("http://127.0.0.1:8080/v1/chat/completions",
            CloudProviders.parseEndpoint("http://127.0.0.1:8080"))
        // 无协议的本地/私网地址默认补 http（而非 https）——对应 Magpie 4A 网关
        assertEquals("http://127.0.0.1:3425/v1/chat/completions",
            CloudProviders.parseEndpoint("127.0.0.1:3425"))
        assertEquals("http://localhost:3425/v1/chat/completions",
            CloudProviders.parseEndpoint("localhost:3425"))
        assertEquals("http://192.168.1.9:3425/v1/chat/completions",
            CloudProviders.parseEndpoint("192.168.1.9:3425"))
        assertEquals("", CloudProviders.parseEndpoint("  "))
    }

    @Test
    fun customProviderAllowsNoKeyAndCustomModel() {
        val ep = "http://127.0.0.1:8080/v1"
        val cfg = CloudConfig(
            enabled = true,
            providerId = CUSTOM_PROVIDER_ID,
            model = "local-model",
            customEndpoint = ep
        )
        assertTrue(cfg.keyOptional)
        assertTrue(cfg.isReady)
        assertEquals("http://127.0.0.1:8080/v1/chat/completions", cfg.effectiveEndpoint)
        // 预设服务商仍需 Key
        val preset = CloudConfig(enabled = true, providerId = "deepseek", model = "deepseek-chat")
        assertFalse(preset.keyOptional)
        assertFalse(preset.isReady)
        // 自定义但没填端点 → 未就绪
        assertFalse(CloudConfig(enabled = true, providerId = CUSTOM_PROVIDER_ID, model = "m").isReady)
        // 自定义模型名在无预设候选时保留（不回退为空）
        val customProvider = CloudProviders.byId(CUSTOM_PROVIDER_ID)!!
        assertEquals("my-own-model", CloudProviders.resolveModel(customProvider, "my-own-model"))
    }

    @Test
    fun resolveModelFallsBackToDefault() {
        val deepseek = CloudProviders.byId("deepseek")!!
        assertEquals("deepseek-chat", CloudProviders.resolveModel(deepseek, null))
        assertEquals("deepseek-chat", CloudProviders.resolveModel(deepseek, ""))
        // 非法模型名回退到默认首选
        assertEquals("deepseek-chat", CloudProviders.resolveModel(deepseek, "not-a-model"))
        // 合法候选保留
        assertEquals("deepseek-reasoner", CloudProviders.resolveModel(deepseek, "deepseek-reasoner"))
    }

    @Test
    fun cloudConfigReadiness() {
        assertFalse(CloudConfig().isReady)
        assertFalse(CloudConfig(enabled = true, apiKey = "sk-x").isReady) // 无模型名
        assertFalse(CloudConfig(enabled = true, model = "m").isReady)     // 无 Key
        assertTrue(CloudConfig(enabled = true, apiKey = "sk-x", model = "deepseek-chat").isReady)
        // 关闭后即使填全也不算就绪
        assertFalse(CloudConfig(enabled = false, apiKey = "sk-x", model = "m").isReady)
        // Key 首尾空格被去掉
        assertEquals("sk-x", CloudConfig(apiKey = "  sk-x\n").trimmedKey)
    }

    @Test
    fun keyObfuscationIsReversibleAndNotPlaintext() {
        val plain = "sk-1234567890abcdef"
        val cipher = obfuscateKey(plain)
        assertFalse(cipher == plain)          // 不是明文
        assertFalse(cipher.contains("sk-"))   // 不含可读前缀
        assertEquals(plain, deobfuscateKey(cipher))
        assertEquals("", obfuscateKey(""))
        assertEquals("", deobfuscateKey(""))
        // 损坏的密文安全降级为空，不抛异常
        assertEquals("", deobfuscateKey("not-base64!!!"))
    }

    @Test
    fun extractDeltaFromOpenAIChunk() {
        val chunk = """{"choices":[{"delta":{"content":"你好"}}]}"""
        assertEquals("你好", CloudApiClient.extractDelta(chunk))
    }

    @Test
    fun extractDeltaIgnoresReasoningAndHandlesDone() {
        // 思考型模型的 reasoning_content 不上屏，只取 content
        val reasoning = """{"choices":[{"delta":{"reasoning_content":"让我想想","content":"答案"}}]}"""
        assertEquals("答案", CloudApiClient.extractDelta(reasoning))
        // 只有思考没有正文时返回空
        val onlyThink = """{"choices":[{"delta":{"reasoning_content":"思考中"}}]}"""
        assertEquals("", CloudApiClient.extractDelta(onlyThink))
        // 非标准/损坏载荷安全返回空
        assertEquals("", CloudApiClient.extractDelta("[DONE]"))
        assertEquals("", CloudApiClient.extractDelta("{bad json"))
        assertEquals("", CloudApiClient.extractDelta("""{"choices":[]}"""))
    }

    @Test
    fun extractCompletionTokensFromUsageFrame() {
        // [v15.0.20] 服务端 usage 帧里的真实 completion token 数
        val usage = """{"id":"x","choices":[],"usage":{"prompt_tokens":1200,"completion_tokens":3821,"total_tokens":5021}}"""
        assertEquals(3821, CloudApiClient.extractCompletionTokens(usage))
        // 无 usage / 无 completion_tokens 时返回 0
        assertEquals(0, CloudApiClient.extractCompletionTokens("""{"choices":[{"delta":{"content":"hi"}}]}"""))
        assertEquals(0, CloudApiClient.extractCompletionTokens("""{"usage":{"prompt_tokens":10}}"""))
        assertEquals(0, CloudApiClient.extractCompletionTokens("[DONE]"))
    }

    @Test
    fun estimateTokensCountsCjkAndAsciiDifferently() {
        // [v15.0.20] 289 行代码不可能只有 410 token——旧实现按 chunk 计数严重低估。
        assertTrue("中文按约 1.5 token/字", CloudApiClient.estimateTokens("你好世界") >= 6)
        assertEquals(0, CloudApiClient.estimateTokens(""))
        assertEquals(1, CloudApiClient.estimateTokens("a"))
        // 一段典型 Kotlin 代码（ASCII 为主）估算应远大于其行数
        val snippet = "class MainActivity : AppCompatActivity() {\n    override fun onCreate(savedInstanceState: Bundle?) {\n        super.onCreate(savedInstanceState)\n        setContentView(R.layout.activity_main)\n    }\n}"
        assertTrue("ASCII 代码约 4 字符 1 token", CloudApiClient.estimateTokens(snippet) > 30)
        // 单调递增：文本越长 token 越多
        assertTrue(CloudApiClient.estimateTokens(snippet + "\n// more") > CloudApiClient.estimateTokens(snippet))
    }

    @Test
    fun friendlyErrorMapping() {
        assertTrue(CloudApiClient.friendlyError(401, "").contains("Key"))
        assertTrue(CloudApiClient.friendlyError(402, "").contains("余额"))
        assertTrue(CloudApiClient.friendlyError(429, "").contains("频繁"))
        assertTrue(CloudApiClient.friendlyError(503, "").contains("服务商"))
        assertTrue(CloudApiClient.friendlyError(500, "").contains("500"))
        // [v15.0.24] 错误体不再上屏（防敏感信息泄露），未知错误码只返回固定文案
        val unknown = CloudApiClient.friendlyError(418, "teapot")
        assertFalse("错误体不得上屏", unknown.contains("teapot"))
        assertTrue(unknown.contains("418"))
    }
}
