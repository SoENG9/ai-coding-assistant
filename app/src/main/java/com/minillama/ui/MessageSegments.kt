package com.minillama.ui

import com.minillama.ThinkStripper

/**
 * [v10.0] 消息按 ``` 围栏拆段（Compose 版，逻辑与旧 MessageAdapter 一致）。
 * 未闭合围栏（模型截断）也作为代码段处理。
 * [v12.11] 新增思考段：思考型模型的 <think>...</think> 拆成 isThink 段，UI 折叠展示。
 */
data class MsgSegment(
    val isCode: Boolean,
    val text: String,
    val lang: String,
    val isThink: Boolean = false
)

fun parseMessageSegments(raw: String): List<MsgSegment> {
    val segs = mutableListOf<MsgSegment>()
    // [v12.11] 思考段优先拆出：<think>xxx</think>（或未闭合）作为首段折叠显示，
    // 其余正文照常按围栏拆段——思考里的 ``` 不会干扰代码分段。
    val think = ThinkStripper.thinkOf(raw)
    if (think != null) segs += MsgSegment(false, think, "", isThink = true)
    val body = ThinkStripper.strip(raw)
    val buf = StringBuilder()
    var inCode = false
    var lang = ""
    for (line in body.lines()) {
        val t = line.trim()
        if (t.startsWith("```")) {
            if (inCode) {
                segs += MsgSegment(true, buf.toString().trimEnd('\n'), lang)
                buf.clear(); inCode = false
            } else {
                if (buf.isNotBlank()) { segs += MsgSegment(false, buf.toString().trimEnd('\n'), ""); buf.clear() }
                lang = t.removePrefix("```").trim()
                inCode = true
            }
        } else {
            buf.append(line).append('\n')
        }
    }
    if (buf.isNotBlank()) segs += MsgSegment(inCode, buf.toString().trimEnd('\n'), lang)
    return segs
}
