package com.minillama

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

/**
 * 联网搜索助手。
 * 抓取两个对国内网络友好的来源：
 *  1) 必应国内版 (cn.bing.com) 结果页 —— 通用资料
 *  2) StackOverflow API —— 编程问答（带正文）
 * 结果被压缩成简短文本，作为上下文喂给本地模型。
 */
object SearchHelper {

    /** [v13.0] url 供 Perplexity 答案引用跳转原文；可选，空串表示无链接 */
    data class SearchResult(
        val source: String,
        val title: String,
        val snippet: String,
        val url: String = ""
    )

    private const val TIMEOUT = 8000

    // [v15.0.24] 搜索结果解析/去标签正则提取为单例常量，避免每次调用重复构造（Regex 线程安全）
    private val BING_ALGO_RE = Regex("<li class=\"b_algo\".*?</li>", RegexOption.DOT_MATCHES_ALL)
    private val BING_TITLE_RE = Regex("<h2[^>]*>(.*?)</h2>", RegexOption.DOT_MATCHES_ALL)
    private val BING_SNIPPET_RE = Regex("<p[^>]*>(.*?)</p>", RegexOption.DOT_MATCHES_ALL)
    private val BING_HREF_RE = Regex("href=\"(https?://[^\"]+)\"")
    private val HTML_TAG_RE = Regex("<[^>]+>")
    private val WHITESPACE_RE = Regex("\\s+")

    /**
     * 判断是否需要联网搜索：
     * 含明确「最新/文档/报错/怎么用/版本/API」等词，或看起来像在问事实性资料时触发。
     */
    fun shouldSearch(query: String): Boolean {
        val q = query.lowercase(Locale.ROOT)
        val keywords = listOf(
            "最新", "文档", "怎么用", "如何使用", "报错", "错误", "异常", "为什么",
            "版本", "更新", "api", "sdk", "gradle", "android", "kotlin", "java",
            "flutter", "python", "官方文档", "example", "怎么用", "how to", "what is",
            "exception", "error", "latest", "2024", "2025", "2026", "新版", "废弃"
        )
        return keywords.any { q.contains(it) }
    }

    suspend fun search(query: String, maxItems: Int = 4): List<SearchResult> =
        withContext(Dispatchers.IO) {
            val results = mutableListOf<SearchResult>()
            // 两个来源并行度不高，顺序执行即可，各自吞掉异常避免整体失败
            try { results += searchStackOverflow(query, 2) } catch (_: Exception) {}
            try { results += searchBing(query, 2) } catch (_: Exception) {}
            results.take(maxItems)
        }

    /** [v6.7] 通用对话只查网页，不需要 StackOverflow */
    suspend fun searchWeb(query: String, maxItems: Int = 3): List<SearchResult> =
        withContext(Dispatchers.IO) {
            try { searchBing(query, maxItems) } catch (_: Exception) { emptyList() }
        }

    /**
     * [v6.7] 纯时间类问题：设备时钟就能答，联网反而慢且检索不到。
     * 命中的问题直接交给注入了当前时间的 System Prompt。
     */
    fun isTimeQuery(query: String): Boolean {
        val q = query.replace(" ", "")
        return listOf(
            "几点", "什么时间", "现在时间", "当前时间", "时刻", "几号", "今天日期",
            "星期几", "周几", "哪一年", "今年是哪年"
        ).any { q.contains(it) }
    }

    /**
     * [v6.7] 聊天模式是否需要联网：只对"实时信息"开放，避免每句话都联网。
     */
    fun shouldSearchChat(query: String): Boolean {
        val q = query.lowercase(Locale.ROOT)
        val keywords = listOf(
            "联网", "搜索", "查一下", "帮我查", "网上", "实时", "最新", "今天", "明天", "昨天",
            "天气", "气温", "下雨", "台风", "新闻", "股价", "股票", "基金", "汇率", "比分",
            "赛况", "油价", "金价", "房价", "航班", "高铁", "上映", "票房", "发布会", "疫情",
            "现任", "谁是", "多少钱", "价格", "什么时候发布"
        )
        return keywords.any { q.contains(it) }
    }

    /**
     * [v6.7] 把"请联网确认""帮我搜一下"这类指令剥掉，留下真正的检索词。
     * 剥完不足 2 个字就返回 null——说明用户只是要求核对上一轮内容，不该拿
     * "请联网确认"去搜一堆无关网页。
     */
    fun searchableQuery(query: String): String? {
        var q = query
        listOf(
            "请联网确认", "联网确认", "请联网", "联网", "帮我搜索", "帮我查一下", "帮我查",
            "搜索一下", "搜一下", "查一下", "网上查", "确认一下", "确认"
        ).forEach { q = q.replace(it, " ") }
        q = q.replace(Regex("""[，。！？、,.!?\s]+"""), " ").trim()
        return q.takeIf { it.length >= 2 }
    }

    /** [v6.7] 聊天模式的检索结果：给出更强的"优先采用+注明来源"指令 */
    fun formatChatContext(results: List<SearchResult>): String {
        if (results.isEmpty()) return ""
        val sb = StringBuilder()
        sb.append("【联网搜索结果】以下为刚刚检索到的网页摘要，回答时优先采用；")
        sb.append("引用具体数据请注明来源名称，检索不到的内容不要编造。\n")
        var budget = MAX_CONTEXT_CHARS
        for ((idx, r) in results.withIndex()) {
            if (budget <= 0) break
            val piece = buildString {
                append("${idx + 1}. [${r.source}] ${r.title}\n")
                if (r.snippet.isNotBlank()) append("   ${r.snippet.take(MAX_SNIPPET_CHARS)}\n")
            }
            sb.append(piece.take(budget))
            budget -= piece.length
        }
        sb.append("【搜索结果结束】\n\n")
        return sb.toString()
    }

    /** StackOverflow 官方 API，返回结构化问答，对编程最有用 */
    private fun searchStackOverflow(query: String, count: Int): List<SearchResult> {
        val url = "https://api.stackexchange.com/2.3/search/advanced" +
            "?order=desc&sort=relevance&site=stackoverflow&pagesize=$count" +
            "&filter=withbody&q=${URLEncoder.encode(query, "UTF-8")}"
        val text = fetch(url) ?: return emptyList()
        val root = JSONObject(text)
        val items = root.optJSONArray("items") ?: return emptyList()
        val out = mutableListOf<SearchResult>()
        for (i in 0 until items.length()) {
            val it = items.getJSONObject(i)
            val title = decode(it.optString("title", ""))
            val body = it.optString("body", "")
            val snippet = htmlToText(body).take(300)
            val link = it.optString("link", "")
            out += SearchResult("StackOverflow", title, snippet, link)
        }
        return out
    }

    /** 必应国内版 HTML 结果页，用正则抽取标题与摘要 */
    private fun searchBing(query: String, count: Int): List<SearchResult> {
        val url = "https://cn.bing.com/search?q=${URLEncoder.encode(query, "UTF-8")}"
        val html = fetch(url) ?: return emptyList()
        val out = mutableListOf<SearchResult>()
        // 必应每条结果通常在 <li class="b_algo"> ... <h2><a>标题</a></h2> ... <p>摘要</p>
        // [v6.7] 实测 cn.bing.com 现在常直接输出 <h2>标题文本</h2>（不带 <a>），
        // 旧正则只认 <h2><a>，导致标题全空、只剩摘要。改为取整个 h2 再去标签。
        // [v15.0.24] 复用文件级预编译正则，匹配行为与原局部 Regex 完全一致
        for (block in BING_ALGO_RE.findAll(html).take(count)) {
            val raw = block.value
            val title = BING_TITLE_RE.find(raw)?.groupValues?.get(1)
                ?.let { htmlToText(it) } ?: continue
            val snippet = BING_SNIPPET_RE.find(raw)?.groupValues?.get(1)
                ?.let { htmlToText(it) }?.take(300) ?: ""
            val url = BING_HREF_RE.find(raw)?.groupValues?.get(1)?.replace("&amp;", "&") ?: ""
            out += SearchResult("Bing", title, snippet, url)
        }
        return out
    }

    /** 统一的 HTTP GET，带超时与 UA */
    private fun fetch(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(urlStr).openConnection() as HttpURLConnection
            if (conn is HttpsURLConnection) {
                // 使用默认信任管理器，信任系统 CA
                conn.sslSocketFactory = javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
            }
            conn.requestMethod = "GET"
            conn.connectTimeout = TIMEOUT
            conn.readTimeout = TIMEOUT
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36")
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            val code = conn.responseCode
            if (code !in 200..299) return null
            val stream = conn.inputStream ?: return null
            return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn?.disconnect()
        }
    }

    /** 把搜索结果拼成给模型的上下文 */
    fun formatContext(results: List<SearchResult>): String {
        if (results.isEmpty()) return ""
        // v3.9 加固：搜索片段必须限长。1.5B 对超长噪声极敏感——把一整页含大量数字的
        // 网页摘要灌进 prompt，模型会顺着数字复读（"3 3 3 3…"）。这里每条摘要截断到
        // 140 字符、整段上限 900 字符，宁可少给信息也不喂噪声。
        val sb = StringBuilder()
        sb.append("【联网搜索到的参考资料，仅供参考，可选择性采用】\n")
        var budget = MAX_CONTEXT_CHARS
        for ((idx, r) in results.withIndex()) {
            if (budget <= 0) break
            val line = "${idx + 1}. [${r.source}] ${r.title}\n"
            val snippet = if (r.snippet.isNotBlank())
                "   " + r.snippet.take(MAX_SNIPPET_CHARS) + "\n" else ""
            val piece = line + snippet
            sb.append(piece.take(budget))
            budget -= piece.length
        }
        sb.append("【参考资料结束】\n\n")
        return sb.toString()
    }

    private const val MAX_SNIPPET_CHARS = 140
    private const val MAX_CONTEXT_CHARS = 900

    private fun htmlToText(html: String): String {
        // [v15.0.24] 去标签/压空白正则复用文件级常量，行为不变
        return html
            .replace(HTML_TAG_RE, " ")   // 去标签
            .replace("&nbsp;", " ").replace("&amp;", "&")
            .replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'")
            .replace(WHITESPACE_RE, " ").trim()
    }

    private fun decode(s: String): String = htmlToText(s)
}
