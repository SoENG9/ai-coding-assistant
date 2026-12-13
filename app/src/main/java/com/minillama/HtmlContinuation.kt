package com.minillama

import java.util.Locale

/**
 * [v15.0.30] Web 模式输出截断治本。
 *
 * 背景：用户让 AI 做带完整交互的 HTML（如计算器），输出被 maxTokens 腰斩，
 * 事件绑定 / 结束标签全丢 —— 页面能显示但按键按不下去。用户反复点「修复」时，
 * 每次重新生成又撞同一个上限，于是永远修不好。
 *
 * 本模块提供三个纯函数：
 *  1. [isComplete] —— 判断 HTML 是否完整闭合（用于触发续写）；
 *  2. [buildContinuationPrompt] —— 生成「接着写剩余部分」的续写 prompt；
 *  3. [merge] —— 把续写片段拼回已截断的正文（去重模型自作主张的围栏/整篇重写）。
 * 另含 [maxTokensFor] 统一按模式给出生成预算，便于单测与调用方共用。
 */
object HtmlContinuation {

    /** Web 模式给足预算（完整 HTML+JS 常需 4~6k），其它模式维持 2048。 */
    fun maxTokensFor(web: Boolean): Int = if (web) 8192 else 2048

    /**
     * HTML 是否完整闭合：
     * - 必须有 `</html>`；
     * - `<script>` 开标签数不能超过 `</script>` 闭标签数（JS 未闭合 = 事件绑定可能缺失）。
     * 只做结构完整性判断，不解析 DOM，纯字符串扫描，O(n)。
     */
    fun isComplete(text: String): Boolean {
        val s = text.trim()
        if (s.isEmpty()) return false
        val lower = s.lowercase(Locale.ROOT)
        if (!lower.contains("</html>")) return false
        val openScript = countOccurrences(lower, "<script")
        val closeScript = countOccurrences(lower, "</script>")
        return closeScript >= openScript
    }

    /** 续写 prompt：带尾部锚点，明确只输出断点之后的剩余内容。 */
    fun buildContinuationPrompt(base: String): String {
        val tail = if (base.length > 1200) base.takeLast(1200) else base
        val lastLine = base.trimEnd().lines().lastOrNull()?.trim().orEmpty()
        return "你正在写一个单文件 HTML 页面，刚才输出到下面这里被截断了：\n\n" +
            tail + "\n\n" +
            "请紧接着最后一行「$lastLine」继续把页面写完：务必补齐所有未闭合的 <script> 里的" +
            "JavaScript 函数与事件绑定，并以 </script></body></html> 结束。\n" +
            "只输出断点之后的剩余内容：不要重复已经写过的 HTML 头部、样式和函数，" +
            "不要重新输出整份文件，也不要写 ``` 围栏，直接输出剩余代码。"
    }

    /**
     * 把续写片段拼回截断正文。
     * - 续写为空 → 原样返回；
     * - 模型自作主张重写整份文件（含 <!DOCTYPE/<html）→ 直接用新的；
     * - 否则去掉可能的 ``` 围栏后接到正文尾部。
     */
    fun merge(base: String, cont: String): String {
        var c = cont.trim()
        c = c.replace(Regex("^\\s*```[\\w+#.-]*\\s*"), "")
            .replace(Regex("```\\s*$"), "").trim()
        if (c.isEmpty()) return base.trimEnd()
        val lower = c.lowercase(Locale.ROOT)
        if (lower.contains("<!doctype") || lower.contains("<html")) return c
        return base.trimEnd() + "\n" + c
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var idx = haystack.indexOf(needle)
        while (idx >= 0) {
            count++
            idx = haystack.indexOf(needle, idx + needle.length)
        }
        return count
    }
}
