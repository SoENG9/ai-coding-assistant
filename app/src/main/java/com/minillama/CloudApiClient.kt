package com.minillama

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

/**
 * [v12.35.0] 云端大模型流式客户端：OpenAI 兼容 /chat/completions SSE。
 *
 * 只负责「发请求 → 把 delta.content 变成 token Flow」，不碰 UI、不碰本地引擎。
 * 调用方须在 Dispatchers.IO 上 collect（本类阻塞读 socket）。
 * 支持 [cancel]：断开当前连接，让读取端抛异常退出，collect 会收到异常由调用方兜底。
 */
object CloudApiClient {

    /** [v14.3.0] 一条对话历史（不带 system）：云端多轮上下文用 */
    data class Turn(val fromUser: Boolean, val text: String)

    private const val CONNECT_TIMEOUT = 12_000
    private const val READ_TIMEOUT = 60_000

    @Volatile
    private var currentConn: HttpURLConnection? = null

    /**
     * [v15.0.20] 本轮流式响应里服务端回报的真实 completion token 数。
     * 每次 streamChat 开始前重置；流式中若出现 usage 帧（OpenAI 兼容服务在最后一帧带
     * `"usage":{"completion_tokens":N}`）则记录。调用方 collect 结束后读取，作为准确
     * token 数覆盖「按 SSE chunk 计数」的严重低估。
     * 注意：这是单会话 App，同一时刻只有一条云端生成（generationJob 串行），Volatile 足够。
     */
    @Volatile
    var lastCompletionTokens: Int = 0
        private set

    /** 中止在途云端请求（用户点停止 / 新一轮发送前调用） */
    fun cancel() {
        currentConn?.disconnect()
        currentConn = null
    }

    /**
     * 流式对话。返回每个 SSE chunk 里的 content 增量（已跳过 reasoning_content，
     * 思考型模型只把最终正文喂给上屏，与本地 ThinkStripper 行为一致）。
     */
    fun streamChat(
        endpoint: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = 2048,
        temperature: Float = 0.7f,
        /** 服务商特定请求头（如 Claude 的 anthropic-version）；自定义自建服务可为空 */
        extraHeaders: Map<String, String> = emptyMap(),
        /**
         * [v14.3.0] 多轮历史：system 之后、本轮 user 之前依次插入。
         * 旧实现只发单轮，导致闲聊第二句完全接不上上文。
         */
        history: List<Turn> = emptyList()
    ): Flow<String> = flow {
        lastCompletionTokens = 0   // [v15.0.20] 每轮开始清零，避免上一轮的 usage 串到本轮
        val url = URL(endpoint)
        val conn = url.openConnection() as HttpURLConnection
        currentConn = conn
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = CONNECT_TIMEOUT
            conn.readTimeout = READ_TIMEOUT
            conn.doInput = true
            conn.doOutput = true
            // [v12.36.0] 自建/本地服务可免 Key：空 Key 时不发 Authorization，避免服务端拒绝。
            if (apiKey.isNotBlank()) {
                conn.setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            }
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("Accept", "text/event-stream")
            conn.setRequestProperty("User-Agent", "LocalAIProgrammer/12.36")
            // 服务商特定头（如 Claude 需要 anthropic-version）
            extraHeaders.forEach { (k, v) -> conn.setRequestProperty(k, v) }

            val body = JSONObject()
                .put("model", model)
                .put("stream", true)
                .put("max_tokens", maxTokens)
                .put("temperature", temperature.toDouble())
                .put("messages", org.json.JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    history.forEach { t ->
                        put(
                            JSONObject()
                                .put("role", if (t.fromUser) "user" else "assistant")
                                .put("content", t.text)
                        )
                    }
                    put(JSONObject().put("role", "user").put("content", userPrompt))
                })
                .toString()
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { w ->
                w.write(body)
                w.flush()
            }

            val code = conn.responseCode
            if (code !in 200..299) {
                val err = readErrorBody(conn)
                throw CloudApiException(friendlyError(code, err), code)
            }

            BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use { reader ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = reader.readLine() ?: break
                    if (!line.startsWith("data:", ignoreCase = false)) continue
                    val payload = line.substringAfter("data:").trim()
                    if (payload.isEmpty() || payload == "[DONE]") {
                        if (payload == "[DONE]") break else continue
                    }
                    // [v15.0.20] 捕获服务端真实 token 计数（usage 帧无 choices、只有 usage）。
                    val usage = extractCompletionTokens(payload)
                    if (usage > 0) lastCompletionTokens = usage
                    val delta = extractDelta(payload)
                    if (delta.isNotEmpty()) emit(delta)
                }
            }
        } finally {
            if (currentConn === conn) currentConn = null
            try { conn.disconnect() } catch (_: Exception) {}
        }
    }

    /** 读错误响应体（限长），用于友好文案。纯 IO，异常吞掉。 */
    private fun readErrorBody(conn: HttpURLConnection): String = try {
        conn.errorStream?.use { s ->
            BufferedReader(InputStreamReader(s, StandardCharsets.UTF_8)).use { r ->
                val sb = StringBuilder()
                var line: String?
                while (r.readLine().also { line = it } != null && sb.length < 300) sb.append(line)
                sb.toString()
            }
        }.orEmpty()
    } catch (_: Exception) { "" }

    /** HTTP 状态码 → 用户能看懂的中文提示。纯函数，便于单测。
     *  [v15.0.24] 错误体不再上屏：服务商原始响应可能含内部路径/密钥片段，仅记日志，
     *  上屏统一用固定文案（body 参数保留只为兼容既有调用与日志用途）。 */
    fun friendlyError(code: Int, body: String): String = when (code) {
        401, 403 -> "API Key 无效或已过期，请到「设置 → 云端大模型」检查密钥"
        402 -> "账户余额不足，请充值后重试"
        404 -> "接口地址或模型名不正确（404），请检查服务商配置"
        429 -> "请求过于频繁，请稍后再试"
        in 500..599 -> "服务商暂时不可用（HTTP $code），请稍后重试"
        // [v15.0.24] 不再拼接 body.take(80)，避免服务商原始错误体（含敏感信息）上屏
        else -> "云端请求失败（HTTP $code），请检查服务商配置或稍后重试"
    }

    /**
     * [v15.0.20] 从 SSE 帧里抽取服务端回报的真实 completion token 数，
     * 形如 `"usage":{"completion_tokens":1234,"prompt_tokens":...}`。
     * 用纯字符串扫描，避免高频 chunk 下 new JSONObject 的开销与单测 stub 问题。
     * 没有 usage 或解析失败时返回 0。
     */
    fun extractCompletionTokens(payload: String): Int {
        val uk = payload.indexOf("\"usage\"")
        if (uk < 0) return 0
        val ck = payload.indexOf("\"completion_tokens\"", uk)
        if (ck < 0) return 0
        var i = ck + "\"completion_tokens\"".length
        while (i < payload.length && (payload[i].isWhitespace() || payload[i] == ':')) i++
        if (i >= payload.length || payload[i] != '"' && !payload[i].isDigit()) return 0
        // 正常是数字；兼容个别服务返回字符串 "1234"
        if (payload[i] == '"') i++
        val start = i
        while (i < payload.length && payload[i].isDigit()) i++
        if (i == start) return 0
        return payload.substring(start, i).toIntOrNull() ?: 0
    }

    /**
     * [v15.0.20] 按文本字符数估算 token 数（服务端未给 usage 时的兜底）。
     *
     * 背景：旧实现按「SSE chunk 数」计数，qwen-plus 等每个 chunk 含多个字符，
     * 289 行代码只显示 410 tokens、速度 9.1 token/s，严重失真。
     * 经验近似：CJK 字符 ≈ 1.5 token，ASCII 约 4 字符 ≈ 1 token，空白/标点并入 ASCII。
     * 真实值仍以 [extractCompletionTokens]（服务端 usage）优先。
     */
    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        var cjk = 0
        var ascii = 0
        for (ch in text) {
            if (isCjkChar(ch)) cjk++ else ascii++
        }
        return estimateTokensFromCounts(cjk, ascii)
    }

    /** [v15.0.24] 单个字符是否为 CJK/全角（与 estimateTokens 原判据完全一致，供增量复用） */
    fun isCjkChar(ch: Char): Boolean =
        ch.code in 0x4E00..0x9FFF || ch.code in 0x3400..0x4DBF ||
            ch.code in 0x3000..0x303F || ch.code in 0xFF00..0xFFEF

    /** [v15.0.24] 由累计的 CJK/ASCII 字符数估算 token（公式与原 estimateTokens 一致）。
     *  配合流式增量累加使用，避免每个 chunk 对全文重扫的 O(n²)。 */
    fun estimateTokensFromCounts(cjk: Int, ascii: Int): Int {
        if (cjk == 0 && ascii == 0) return 0   // 与 estimateTokens("") 一致：空文本返回 0
        val est = (cjk * 1.5).toInt() + (ascii + 3) / 4
        return est.coerceAtLeast(1)
    }

    /**
     * 从一条 SSE data 载荷里抽出增量正文。
     * 纯字符串解析（不 new JSONObject）：① 避免本机 JVM 单测里 org.json 是 stub；
     * ② SSE 高频 chunk 下每次构造 JSON 对象有开销，纯扫描更轻。
     * 兼容 choices[0].delta.content 与 choices[0].message.content；
     * 忽略 reasoning_content（思考型模型的思维链不上屏，且其键名含 content 子串，
     * 但精确匹配 `"content"` 不会误命中 `"reasoning_content"`）。
     */
    fun extractDelta(payload: String): String {
        val key = "\"content\""
        val ki = payload.indexOf(key)
        if (ki < 0) return ""
        var i = ki + key.length
        while (i < payload.length && (payload[i].isWhitespace() || payload[i] == ':')) i++
        if (i >= payload.length || payload[i] != '"') return ""  // null 或非字符串
        i++ // 跳过起始引号
        val sb = StringBuilder()
        while (i < payload.length) {
            val c = payload[i++]
            if (c == '"') break
            if (c == '\\' && i < payload.length) {
                when (val e = payload[i++]) {
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'u' -> {
                        if (i + 4 <= payload.length) {
                            val hex = payload.substring(i, i + 4)
                            i += 4
                            val cp = try { hex.toInt(16) } catch (_: Exception) { 0 }
                            sb.append(cp.toChar())
                        }
                    }
                    else -> sb.append(e)
                }
            } else {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    class CloudApiException(message: String, val code: Int) : Exception(message)
}
