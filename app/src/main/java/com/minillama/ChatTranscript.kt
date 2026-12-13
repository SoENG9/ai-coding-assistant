package com.minillama

/**
 * [v14.8] 闲聊记录文本化：把当前「闲聊模式」的消息拼成一份可直接复制 / 导出 TXT / 分享的纯文本。
 *
 * 之所以独立成纯函数对象：
 * - 复制 / 导出 / 分享三处必须拿到完全一致的文本，不能有各自的实现偏差；
 * - 便于单测覆盖「跳过错误提示、过滤空消息、超长回答不截断」等规则。
 */
object ChatTranscript {

    /** 构建完整对话文本。timestamp 由调用方注入，方便测试与展示一致。 */
    fun build(
        messages: List<Message>,
        appName: String = "",
        timestamp: String = ""
    ): String {
        // 只取闲聊页、非错误、非空的消息；保留用户与助手的先后顺序
        val chat = messages.filter { it.mode == DevMode.CHAT && !it.isError && it.content.isNotBlank() }
        val sb = StringBuilder()
        sb.append("【${appName.ifBlank { "AI 编程助手" }} · 闲聊记录】\n")
        if (timestamp.isNotBlank()) sb.append("导出时间：$timestamp\n")
        sb.append("共 ${chat.size} 条消息\n")
        sb.append("=".repeat(32)).append("\n\n")

        if (chat.isEmpty()) {
            sb.append("（当前没有闲聊记录）\n")
            return sb.toString()
        }

        var turn = 0
        chat.forEachIndexed { index, msg ->
            if (msg.isUser) {
                turn++
                if (turn > 1) sb.append("\n")
                sb.append("[$turn] 我：\n")
            } else {
                sb.append("    助手：\n")
            }
            sb.append(msg.content.trim()).append("\n")
            // 末尾保留一个空行分隔，视觉上不粘连
            if (index != chat.lastIndex) sb.append("\n")
        }
        return sb.toString()
    }

    /** 是否值得导出（没有任何可导出消息时 UI 给出提示，不生成空文件） */
    fun hasContent(messages: List<Message>): Boolean =
        messages.any { it.mode == DevMode.CHAT && !it.isError && it.content.isNotBlank() }
}
