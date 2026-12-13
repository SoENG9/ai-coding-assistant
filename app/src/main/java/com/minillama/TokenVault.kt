package com.minillama

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * [v13.5.0] Token 管家：多平台云端 API Key 本机管理 + 余额查询 + 额度耗尽自动轮换。
 *
 * 功能对齐参考「Token 管家 [1.0.0]」（tokenvault）：
 * - 多平台 Key 各自持久化（DeepSeek / 通义 / 智谱 / Kimi / MiniMax / OpenAI / … 全部预设），
 *   复用 [obfuscateKey] 可逆混淆落 SharedPreferences —— 密钥只存本机，绝不上传任何第三方；
 * - 余额查询（DeepSeek / Kimi 官方接口；其余平台无公开余额接口，如实标注不支持）；
 * - 额度耗尽自动轮换：当前云端模型返回 402 / 429 / 欠费类错误时，自动按
 *   「当前服务商其它模型 → 其它已填 Key 的服务商」顺序切换并重发同一请求。
 *
 * 纯逻辑（[QuotaRotator] / 余额 JSON 解析）写成纯函数便于 JVM 单测。
 */

// ==================== 额度耗尽判定（纯函数） ====================

object QuotaRotator {

    /** 一个可切换的云端候选：完整发起请求所需的全部信息 */
    data class CloudCandidate(
        val providerId: String,
        val providerName: String,
        val model: String,
        val endpoint: String,
        val apiKey: String,
        val extraHeaders: Map<String, String> = emptyMap()
    ) {
        fun toCloudConfig(rotationEnabled: Boolean = true): CloudConfig = CloudConfig(
            enabled = true,
            providerId = providerId,
            apiKey = apiKey,
            model = model,
            rotationEnabled = rotationEnabled
        )
    }

    /** 配额类错误判定：HTTP 402（欠费）/ 429（限频耗尽），或错误文案命中额度类关键词 */
    fun isQuotaError(code: Int, message: String): Boolean {
        if (code == 402 || code == 429) return true
        val m = message.lowercase()
        return listOf("余额不足", "额度", "欠费", "配额", "quota", "insufficient", "arrears", "balance")
            .any { m.contains(it) }
    }

    /** 轮换标记键：providerId|model */
    fun markKey(providerId: String, model: String): String = "$providerId|$model"

    /**
     * [buildPool] 的可测实现：keyedKeys 为 pid→Key，keyedModels 为 pid→模型列表。
     * Key 为空的预设服务商不参与轮换（没有密钥的模型必然 401）。
     */
    fun buildPoolEx(
        currentProviderId: String,
        currentModel: String,
        keyedKeys: Map<String, String>,
        keyedModels: Map<String, List<String>>,
        exclude: Set<String>
    ): List<CloudCandidate> {
        val out = mutableListOf<CloudCandidate>()
        val ordered = listOf(currentProviderId) + CloudProviders.ALL.map { it.id }.filter { it != currentProviderId }
        ordered.distinct().forEach { pid ->
            val p = CloudProviders.byId(pid) ?: return@forEach
            val key = keyedKeys[pid]?.trim().orEmpty()
            if (key.isEmpty()) return@forEach
            val models = keyedModels[pid].orEmpty().ifEmpty { p.defaultModels }
            models.forEach { m ->
                val mk = markKey(pid, m)
                if (mk !in exclude && !(pid == currentProviderId && m == currentModel)) {
                    out.add(
                        CloudCandidate(
                            providerId = pid, providerName = p.name, model = m,
                            endpoint = p.endpoint, apiKey = key, extraHeaders = p.extraHeaders
                        )
                    )
                }
            }
        }
        return out
    }

    /** 取池中第一个候选；空池返回 null（调用方保留原错误） */
    fun nextCandidate(pool: List<CloudCandidate>): CloudCandidate? = pool.firstOrNull()
}

// ==================== 多平台 Key 本机存储 ====================

/**
 * 各服务商 API Key 的本机持久化（providerId → Key）。
 * 复用 [obfuscateKey] 混淆落 SharedPreferences，仅存本机不上传。
 */
class TokenKeyStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("token_vault", Context.MODE_PRIVATE)

    // [v15.0.24] Keystore 优先，旧 XOR 数据无缝兼容（SecureKeyStore.decrypt 内部回退）
    fun get(providerId: String): String =
        SecureKeyStore.decrypt(prefs.getString(k(providerId), "") ?: "")

    fun put(providerId: String, key: String) {
        // [v15.0.24] Keystore 加密落盘；失败降级旧混淆，保证不丢 Key
        val stored = SecureKeyStore.encrypt(key.trim()).ifEmpty { obfuscateKey(key.trim()) }
        prefs.edit().putString(k(providerId), stored).apply()
    }

    /** 全部已存 Key（pid → 明文 Key），供轮换池构建 */
    fun all(): Map<String, String> =
        prefs.all.keys.filter { it.startsWith(PREFIX) }
            .associate { it.removePrefix(PREFIX) to get(it.removePrefix(PREFIX)) }

    private fun k(pid: String) = "$PREFIX$pid"

    companion object { private const val PREFIX = "key_" }
}

// ==================== 耗尽标记（持久化，24h 自动失效） ====================

/** 「providerId|model 已耗尽」标记。默认 24 小时后自动失效（充值后可重试）。 */
class ExhaustedStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("token_exhausted", Context.MODE_PRIVATE)

    fun mark(providerId: String, model: String) {
        prefs.edit().putLong(QuotaRotator.markKey(providerId, model), System.currentTimeMillis()).apply()
    }

    fun isExhausted(providerId: String, model: String): Boolean {
        val ts = prefs.getLong(QuotaRotator.markKey(providerId, model), 0L)
        if (ts == 0L) return false
        if (System.currentTimeMillis() - ts > TTL_MS) {
            prefs.edit().remove(QuotaRotator.markKey(providerId, model)).apply()
            return false
        }
        return true
    }

    /** 排除集合：已标记耗尽的全部 "providerId|model"（供 buildPoolEx 的 exclude） */
    fun excluded(): Set<String> =
        prefs.all.keys.filter { System.currentTimeMillis() - (prefs.getLong(it, 0L)) <= TTL_MS }.toSet()

    fun clear() = prefs.edit().clear().apply()

    companion object { private const val TTL_MS = 24L * 60 * 60 * 1000 }
}

// ==================== 余额查询 ====================

/** 一行余额总览：服务商名 + 可读余额文案 */
data class BalanceRow(
    val providerId: String,
    val providerName: String,
    val balanceText: String,
    val ok: Boolean
)

object BalanceQuerier {

    /**
     * 查询一个服务商的余额（阻塞 IO，调用方须在 Dispatchers.IO）。
     * 仅 DeepSeek / Kimi 有公开余额接口；其余返回「不支持查询」。
     */
    fun query(providerId: String, key: String): BalanceRow {
        val p = CloudProviders.byId(providerId)
        val name = p?.name ?: providerId
        if (key.isBlank()) return BalanceRow(providerId, name, "未填 Key", false)
        val (url, parser) = when (providerId) {
            "deepseek" -> "https://api.deepseek.com/user/balance" to ::parseDeepSeekBalance
            "kimi" -> "https://api.moonshot.cn/v1/users/me/balance" to ::parseMoonshotBalance
            else -> return BalanceRow(providerId, name, "不支持余额查询", false)
        }
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.requestMethod = "GET"
            conn.setRequestProperty("Authorization", "Bearer ${key.trim()}")
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            val body = conn.inputStream?.use { s ->
                BufferedReader(InputStreamReader(s, StandardCharsets.UTF_8)).use { r -> r.readText() }
            } ?: ""
            if (code in 200..299) parser(body) else BalanceRow(providerId, name, "查询失败 (HTTP $code)", false)
        } catch (e: Exception) {
            BalanceRow(providerId, name, "网络异常：${e.message?.take(40) ?: e.javaClass.simpleName}", false)
        } finally {
            // [v15.0.24] 无论成功/异常都释放连接，避免底层 socket 与连接池资源泄漏
            conn?.disconnect()
        }
    }

    /** 批量查询：只查已填 Key 的服务商，保持 CloudProviders.ALL 展示顺序 */
    fun queryAll(keys: Map<String, String>): List<BalanceRow> =
        CloudProviders.ALL.filter { keys[it.id]?.isNotBlank() == true }
            .map { query(it.id, keys[it.id].orEmpty()) }

    /**
     * 纯字符串 JSON 取值（不依赖 org.json：本机 JVM 单测里 org.json 是 stub）。
     * 精确匹配 "key"（含引号），跳过空白与冒号后读取双引号字符串值，处理常规转义。
     */
    fun jsonStringValue(body: String, key: String): String? {
        val needle = "\"$key\""
        var i = body.indexOf(needle)
        while (i >= 0) {
            var j = i + needle.length
            while (j < body.length && (body[j].isWhitespace() || body[j] == ':')) j++
            if (j < body.length && body[j] == '"') {
                j++
                val sb = StringBuilder()
                while (j < body.length) {
                    val c = body[j++]
                    when {
                        c == '"' -> return sb.toString()
                        c == '\\' && j < body.length -> {
                            when (val e = body[j++]) {
                                'n' -> sb.append('\n'); 't' -> sb.append('\t')
                                '"' -> sb.append('"'); '\\' -> sb.append('\\')
                                else -> sb.append(e)
                            }
                        }
                        else -> sb.append(c)
                    }
                }
            }
            i = body.indexOf(needle, i + needle.length)
        }
        return null
    }

    /** DeepSeek：{"balance_infos":[{"total_balance":"12.34","currency":"CNY"}]} */
    fun parseDeepSeekBalance(body: String): BalanceRow {
        val amount = jsonStringValue(body, "total_balance").orEmpty()
        val currency = jsonStringValue(body, "currency").orEmpty()
        return if (amount.isNotBlank())
            BalanceRow("deepseek", "DeepSeek 深度求索", "余额 ¥$amount $currency", true)
        else BalanceRow("deepseek", "DeepSeek 深度求索", "未返回余额", false)
    }

    /** Kimi(Moonshot)：{"data":{"available_balance":"96.00","total_balance":"100.00","currency":"CNY"}} */
    fun parseMoonshotBalance(body: String): BalanceRow {
        val amount = jsonStringValue(body, "available_balance").orEmpty()
        val currency = jsonStringValue(body, "currency").orEmpty()
        return if (amount.isNotBlank())
            BalanceRow("kimi", "Kimi（月之暗面）", "可用 ¥$amount $currency", true)
        else BalanceRow("kimi", "Kimi（月之暗面）", "未返回余额", false)
    }
}
