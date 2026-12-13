package com.minillama

/**
 * [v12.11] 思考型模型（如 Nanbeige/Qwen3 的 <think> 输出）适配。
 *
 * 这类模型会先输出一段 <think>...</think> 推理过程再给正式答案，带来三个问题：
 *  ① <think> 内出现代码特征（import/fun/```）会误触发语言硬隔离；
 *  ② 思考阶段没有 ``` 围栏，会被「无代码块 watchdog」在 200 token 时整稿掐断；
 *  ③ <think> 内容混进代码审查，审查器把推理文字当"无代码块/废话"打回。
 *
 * 统一策略：**内容保留展示（UI 折叠），一切判定（守卫/watchdog/审查/清洗）都用剥离版**。
 */
object ThinkStripper {

    /** 已闭合思考块：<think>xxx</think>（含前后空白） */
    private val RE_THINK_CLOSED = Regex("""(?s)<think>.*?</think>\s*""")

    /** 孤立的闭合标签（流式刚开始时 <think> 还没出现，先来了半个标签等碎片） */
    private val RE_THINK_TAG = Regex("""(?s)^\s*</?think>\s*""")

    /** 未闭合思考块（生成中或被截断）：<think>xxx... 到底 */
    private val RE_THINK_OPEN = Regex("""(?s)<think>.*$""")

    /** [v12.22.9] thinkOf 的正则提为单例：原实现每次调用 new Regex，
     *  而 thinkOf 在 parseMessageSegments（Compose 渲染/主线程）里逐消息调用，
     *  内存紧张时 Regex 构造的 native 分配会阻塞主线程。 */
    private val RE_THINK_CAPTURE = Regex("""(?s)<think>(.*?)(?:</think>|$)""")

    /** 剥离思考内容，只留正式输出。未闭合的思考段（生成中）也一并剥离。 */
    fun strip(text: String): String {
        var out = RE_THINK_CLOSED.replace(text, "")
        if (RE_THINK_OPEN.containsMatchIn(out)) out = RE_THINK_OPEN.replace(out, "")
        out = RE_THINK_TAG.replace(out, "")
        return out
    }

    /** 是否正处于思考段内（已出现 <think> 且尚未闭合）——watchdog 应暂停计数 */
    fun insideThink(text: String): Boolean =
        text.contains("<think>") && !text.contains("</think>")

    /** 提取思考内容（供 UI 折叠展示）；无思考段返回 null */
    fun thinkOf(text: String): String? {
        val m = RE_THINK_CAPTURE.find(text) ?: return null
        return m.groupValues[1].trim().takeIf { it.isNotEmpty() }
    }
}
