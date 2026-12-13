package com.minillama

import java.util.Locale

/**
 * [v13.1] HTML 套壳打包的输入规范化（纯函数，可单测）。
 *
 * 用户从对话/网页复制 HTML 时常带：外层 ```html 围栏、开头一句「这是代码：」、
 * 结尾的说明文字。OnDeviceApkBuilder.build() 要求正文以 <!DOCTYPE 或 <html 开头，
 * 否则拒绝打包。这里把真正的 HTML 片段提取出来，提升贴码套壳成功率。
 */
object HtmlPayload {

    class HtmlContractException(message: String) : Exception(message)

    /** 提取完整 HTML 片段：剥离围栏 → 截取从 <!DOCTYPE/<html 起 → 去掉尾部围栏/解释 */
    fun extract(raw: String): String {
        var s = raw.trim()
        // 剥离 ```html ... ``` 围栏（含前后文字）
        val fence = Regex("""```[a-zA-Z]*\s*\n?([\s\S]*?)\n?```""").find(s)
        if (fence != null) s = fence.groupValues[1].trim()

        // 找 HTML 起点：优先 <!DOCTYPE，其次 <html（忽略大小写）
        val lower = s.lowercase()
        val doctype = lower.indexOf("<!doctype")
        val htmlStart = lower.indexOf("<html")
        val start = when {
            doctype >= 0 -> doctype
            htmlStart >= 0 -> htmlStart
            else -> throw HtmlContractException("内容里找不到 <!DOCTYPE 或 <html>，不是完整 HTML")
        }
        s = s.substring(start).trim()

        // 截到 </html> 结束（去掉后面可能的解释文字）
        val endIdx = s.lowercase().lastIndexOf("</html>")
        if (endIdx >= 0) s = s.substring(0, endIdx + "</html>".length)
        return s.trim()
    }

    /**
     * [v15.0.31] 从对话消息里精确提取「最后一段 HTML 代码块的正文」。
     *
     * 背景：左下角「打包为 APK」走的是无参 buildAndInstallApk()，旧逻辑把所有 AI
     * 消息拼成一整段再按首尾 HTML 标签截取，一旦中间夹了排错说明文字、折叠提示或
     * 上一轮被截断的旧稿，截出来的就是含大量杂质的片段，HtmlPayload.extract 直接
     * 报「内容里找不到 <!DOCTYPE 或 <html>」——而右上角代码块按钮因为直接传正文，
     * 一直是正常的。这里改成逐条消息用宽松解析取最后一个 HTML 代码块，从根上避开
     * 说明文字污染，让两个入口取到同一份源码。
     *
     * 判定：语言标签为 html，或正文以 <!doctype / <html 开头；长度 >= 40 防止把
     * 零星片段当成完整稿。宽松解析兼容 token 截断导致的结束围栏缺失。
     */
    fun latestHtmlBlock(texts: List<String>): String? {
        for (text in texts.asReversed()) {
            for (b in CodeBlockParser.parseLenient(text).asReversed()) {
                val code = b.code.trim()
                val lang = b.language.lowercase(Locale.ROOT)
                val looksHtml = lang == "html" ||
                    code.startsWith("<!doctype", ignoreCase = true) ||
                    code.startsWith("<html", ignoreCase = true)
                if (looksHtml && code.length >= 40) return code
            }
        }
        return null
    }
}
