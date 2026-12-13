package com.minillama

import android.content.Context
import java.util.Base64

/**
 * [v12.36.0] 云端大模型（预设服务商 + 自定义服务商）数据模型与配置存储。
 *
 * 设计原则：
 * - 只做「服务商 + 密钥/模型/端点选择」的纯数据与持久化，不碰本地引擎、不碰主线程。
 * - 全部走 OpenAI 兼容 /chat/completions 协议：国内（DeepSeek/通义/智谱/Kimi/MiniMax）
 *   与国外（OpenAI/Claude/Gemini/Groq/OpenRouter/Mistral/…）差异收敛到 [CloudProvider] 表；
 *   另提供 [CUSTOM_PROVIDER_ID] 让用户填任意兼容端点（自建 vLLM / 代理 / 其他厂商）。
 * - 自定义服务商可免 Key：本地自建服务常无需鉴权，故 [CloudConfig.isReady] 对它放宽。
 * - API Key 以可逆混淆（XOR + Base64）落 SharedPreferences，避免明文；非强加密。
 * - 所有解析函数写成纯函数（[parseEndpoint]/[resolveModel]/[obfuscate]/[deobfuscate]）便于 JVM 单测。
 */

/** 自定义服务商的固定 id（不在预设表里，但 byId 可解析） */
const val CUSTOM_PROVIDER_ID = "custom"

/** 服务商分组：配置页按「国内 / 国外 / 自定义」三段展示 */
enum class ProviderGroup(val label: String) {
    DOMESTIC("国内服务商"),
    OVERSEAS("国外服务商（需可访问外网）"),
    CUSTOM("自定义")
}

/** 一家云端服务商：展示名 + OpenAI 兼容端点 + 默认模型候选 + 额外请求头 */
data class CloudProvider(
    val id: String,
    val name: String,
    val endpoint: String,
    val defaultModels: List<String>,
    /** 申请 Key 的页面，配置页里给出跳转提示；自定义可为空 */
    val keyUrl: String = "",
    val group: ProviderGroup = ProviderGroup.DOMESTIC,
    /** 生成时附加的 HTTP 头（如 Claude 的 anthropic-version） */
    val extraHeaders: Map<String, String> = emptyMap(),
    /** 是否允许免 Key（自建服务常无需鉴权） */
    val keyOptional: Boolean = false
)

object CloudProviders {
    /**
     * 顺序即配置页展示顺序。全部走 OpenAI 兼容协议，便于统一客户端。
     * 国外服务需设备能访问外网；模型候选仅为快捷选项，均可「自定义模型名」覆盖。
     */
    val ALL = listOf(
        // ===== 国内 =====
        CloudProvider(
            id = "deepseek",
            name = "DeepSeek 深度求索",
            endpoint = "https://api.deepseek.com/v1/chat/completions",
            defaultModels = listOf("deepseek-chat", "deepseek-reasoner"),
            keyUrl = "https://platform.deepseek.com/api_keys"
        ),
        CloudProvider(
            id = "qwen",
            name = "通义千问（阿里云百炼）",
            endpoint = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
            defaultModels = listOf("qwen-plus", "qwen-turbo", "qwen3-coder-plus", "qwen-max"),
            keyUrl = "https://bailian.console.aliyun.com/"
        ),
        CloudProvider(
            id = "glm",
            name = "智谱 GLM",
            endpoint = "https://open.bigmodel.cn/api/paas/v4/chat/completions",
            defaultModels = listOf("glm-4-flash", "glm-4-air", "glm-4-plus", "glm-4.6"),
            keyUrl = "https://open.bigmodel.cn/usercenter/apikeys"
        ),
        CloudProvider(
            id = "kimi",
            name = "Kimi（月之暗面）",
            endpoint = "https://api.moonshot.cn/v1/chat/completions",
            defaultModels = listOf("moonshot-v1-8k", "moonshot-v1-32k", "kimi-k2-0711-preview"),
            keyUrl = "https://platform.moonshot.cn/console/api-keys"
        ),
        CloudProvider(
            id = "minimax",
            name = "MiniMax 稀宇",
            endpoint = "https://api.minimax.chat/v1/chat/completions",
            defaultModels = listOf("MiniMax-Text-01", "abab6.5s-chat"),
            keyUrl = "https://platform.minimaxi.com/user-center/basic-information/interface-key"
        ),
        // ===== 国外（OpenAI 兼容端点）=====
        CloudProvider(
            id = "openai",
            name = "OpenAI",
            endpoint = "https://api.openai.com/v1/chat/completions",
            defaultModels = listOf("gpt-4o-mini", "gpt-4o", "gpt-4.1-mini", "o3-mini"),
            keyUrl = "https://platform.openai.com/api-keys",
            group = ProviderGroup.OVERSEAS
        ),
        CloudProvider(
            id = "claude",
            name = "Anthropic Claude",
            endpoint = "https://api.anthropic.com/v1/chat/completions",
            defaultModels = listOf("claude-3-5-sonnet-latest", "claude-3-7-sonnet-latest", "claude-sonnet-4-20250514"),
            keyUrl = "https://console.anthropic.com/settings/keys",
            group = ProviderGroup.OVERSEAS,
            extraHeaders = mapOf("anthropic-version" to "2023-06-01")
        ),
        CloudProvider(
            id = "gemini",
            name = "Google Gemini",
            endpoint = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            defaultModels = listOf("gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash"),
            keyUrl = "https://aistudio.google.com/app/apikey",
            group = ProviderGroup.OVERSEAS
        ),
        CloudProvider(
            id = "groq",
            name = "Groq（极速推理）",
            endpoint = "https://api.groq.com/openai/v1/chat/completions",
            defaultModels = listOf("llama-3.3-70b-versatile", "openai/gpt-oss-120b", "moonshotai/kimi-k2-instruct"),
            keyUrl = "https://console.groq.com/keys",
            group = ProviderGroup.OVERSEAS
        ),
        CloudProvider(
            id = "openrouter",
            name = "OpenRouter（聚合）",
            endpoint = "https://openrouter.ai/api/v1/chat/completions",
            defaultModels = listOf("openai/gpt-4o-mini", "anthropic/claude-3.7-sonnet", "google/gemini-2.5-flash-preview-04-17"),
            keyUrl = "https://openrouter.ai/keys",
            group = ProviderGroup.OVERSEAS
        ),
        CloudProvider(
            id = "mistral",
            name = "Mistral AI",
            endpoint = "https://api.mistral.ai/v1/chat/completions",
            defaultModels = listOf("mistral-small-latest", "mistral-large-latest", "codestral-latest"),
            keyUrl = "https://console.mistral.ai/api-keys",
            group = ProviderGroup.OVERSEAS
        ),
        // ===== 自定义（虚拟项，端点由用户输入）=====
        CloudProvider(
            id = CUSTOM_PROVIDER_ID,
            name = "自定义服务商（OpenAI 兼容）",
            endpoint = "",
            defaultModels = emptyList(),
            keyUrl = "",
            group = ProviderGroup.CUSTOM,
            keyOptional = true
        )
    )

    /** 预设服务商（不含自定义） */
    val PRESETS = ALL

    fun byId(id: String?): CloudProvider? = ALL.firstOrNull { it.id == id }

    /** 给定服务商，返回当前选中的模型名：合法则用之，否则回退到该家默认首选 */
    fun resolveModel(provider: CloudProvider, model: String?): String =
        if (!model.isNullOrBlank() && (provider.defaultModels.isEmpty() || model in provider.defaultModels)) model
        else provider.defaultModels.firstOrNull().orEmpty()

    /**
     * 规范化用户填写的自定义端点：
     * - 补全 https:// 前缀；
     * - 若用户填的是 base URL（不含 /chat/completions），自动补上；
     * - 去掉结尾斜杠。
     * 纯字符串处理，主线程安全。
     */
    fun parseEndpoint(raw: String?): String {
        var s = raw?.trim().orEmpty()
        if (s.isEmpty()) return ""
        if (!s.contains("://")) {
            // [v12.36.1] 本地/私网自建服务（127.0.0.1、localhost、10./192.168./172.16-31.）
            // 默认走 http；公网域名才补 https。否则用户填「127.0.0.1:3425」会被误加成 https 而连不上。
            val host = s.substringBefore('/').substringBefore(':')
            val local = host.equals("localhost", true) || host == "127.0.0.1" ||
                host.startsWith("10.") || host.startsWith("192.168.") ||
                (host.startsWith("172.") && host.substringAfter("172.")
                    .substringBefore('.').toIntOrNull()?.let { it in 16..31 } == true)
            s = (if (local) "http://" else "https://") + s
        }
        s = s.trimEnd('/')
        if (!s.contains("/chat/completions")) {
            s = if (s.endsWith("/v1")) "$s/chat/completions" else "$s/v1/chat/completions"
        }
        return s
    }

    /** 配置页按分组取服务商列表 */
    fun byGroup(group: ProviderGroup): List<CloudProvider> = ALL.filter { it.group == group }
}

/** 持久化的云端配置快照。enabled=true 时发送走云端而非本地引擎。 */
data class CloudConfig(
    val enabled: Boolean = false,
    val providerId: String = "deepseek",
    val apiKey: String = "",
    val model: String = "",
    /** 自定义服务商的完整端点（用户填写，持久化） */
    val customEndpoint: String = "",
    /** [v13.5.0] Token 轮换：额度耗尽（402/429/欠费）时自动切换到其它已填 Key 的云端模型 */
    val rotationEnabled: Boolean = true
) {
    val provider: CloudProvider? get() = CloudProviders.byId(providerId)

    /** 实际请求端点：自定义走 customEndpoint，预设走表里固化地址 */
    val effectiveEndpoint: String
        get() = if (providerId == CUSTOM_PROVIDER_ID) CloudProviders.parseEndpoint(customEndpoint)
        else provider?.endpoint.orEmpty()

    /** 该服务商是否允许免 Key（自建服务常见） */
    val keyOptional: Boolean get() = provider?.keyOptional == true

    /** 就绪 = 已启用 + 服务商有效 + 有模型名 + 有端点 +（有 Key 或该服务允许免 Key） */
    val isReady: Boolean
        get() = enabled && provider != null && model.isNotBlank() &&
            effectiveEndpoint.isNotBlank() && (apiKey.isNotBlank() || keyOptional)

    /** 去掉首尾空格的 Key（用户粘贴常带换行） */
    val trimmedKey: String get() = apiKey.trim()
}

/** API Key 可逆混淆：固定盐逐字节 XOR 后 Base64。非强加密，仅避免明文落盘。 */
private const val SALT = 0x5A

fun obfuscateKey(plain: String): String {
    if (plain.isEmpty()) return ""
    val bytes = plain.toByteArray(Charsets.UTF_8).map { (it.toInt() xor SALT).toByte() }.toByteArray()
    return Base64.getEncoder().encodeToString(bytes)
}

fun deobfuscateKey(cipher: String): String {
    if (cipher.isEmpty()) return ""
    return try {
        val bytes = Base64.getDecoder().decode(cipher).map { (it.toInt() xor SALT).toByte() }.toByteArray()
        String(bytes, Charsets.UTF_8)
    } catch (_: Exception) { "" }
}

/**
 * 云端配置的 SharedPreferences 存取。密钥以 [obfuscateKey] 后落盘。
 * 全部方法同步、极轻量，可在主线程调用（仅一次小文件读）。
 */
class CloudConfigStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("cloud_model", Context.MODE_PRIVATE)

    fun load(): CloudConfig {
        val providerId = prefs.getString(P_PROVIDER, "deepseek") ?: "deepseek"
        val provider = CloudProviders.byId(providerId)
        val savedModel = prefs.getString(P_MODEL, null)
        val storedKey = prefs.getString(P_KEY, "") ?: ""
        // [v15.0.24] Keystore 优先，旧 XOR 数据无缝兼容（SecureKeyStore.decrypt 内部回退）
        val apiKey = SecureKeyStore.decrypt(storedKey)
        return CloudConfig(
            enabled = prefs.getBoolean(P_ENABLED, false),
            providerId = provider?.id ?: "deepseek",
            apiKey = apiKey,
            model = provider?.let { CloudProviders.resolveModel(it, savedModel) }.orEmpty(),
            customEndpoint = prefs.getString(P_CUSTOM_ENDPOINT, "") ?: "",
            rotationEnabled = prefs.getBoolean(P_ROTATION, true)
        )
    }

    fun save(cfg: CloudConfig) {
        // [v15.0.24] Keystore 加密落盘；加密失败降级到旧 XOR 混淆（保证功能不丢 Key）
        val keyToStore = SecureKeyStore.encrypt(cfg.trimmedKey).ifEmpty { obfuscateKey(cfg.trimmedKey) }
        prefs.edit()
            .putBoolean(P_ENABLED, cfg.enabled)
            .putString(P_PROVIDER, cfg.providerId)
            .putString(P_KEY, keyToStore)
            .putString(P_MODEL, cfg.model.trim())
            .putString(P_CUSTOM_ENDPOINT, cfg.customEndpoint.trim())
            .putBoolean(P_ROTATION, cfg.rotationEnabled)
            .apply()
    }

    /** 切换服务商时清掉 Key 与模型，避免串到别家的 Key/模型上 */
    fun saveProvider(providerId: String) {
        prefs.edit()
            .putString(P_PROVIDER, providerId)
            .putString(P_KEY, "")
            .putString(P_MODEL, "")
            .apply()
    }

    companion object {
        const val P_ENABLED = "enabled"
        const val P_PROVIDER = "provider"
        const val P_KEY = "key"
        const val P_MODEL = "model"
        const val P_CUSTOM_ENDPOINT = "custom_endpoint"
        const val P_ROTATION = "rotation_enabled"
    }
}
