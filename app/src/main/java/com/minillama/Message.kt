package com.minillama

/**
 * [v12.21.0] 会话消息模型。原与已废弃的 RecyclerView MessageAdapter 同文件，
 * Compose 接管渲染后适配器整体删除，仅保留本数据类（ChatViewModel/MainActivity 在用）。
 */
data class Message(
    val id: String,
    val content: String,
    val isUser: Boolean,
    val status: String = "",
    val isError: Boolean = false,   // 硬拦截提示：红字显示
    /**
     * [v12.29.0] 审查未通过的「草稿」：代码照常留在气泡里（可复制/可打包/可排错），
     * 但顶部带问题清单，代码块下方多一条「带着问题清单排错」的入口。
     * 之所以不把废稿直接吞掉，是因为被拦下的稿子恰恰是用户最想拿去排错的那一份。
     */
    val draft: Boolean = false,
    /**
     * [v12.31.0] 消息归属的模式页（发送时快照）。
     * 全局仍只存一份消息列表（打包/导出/保存按语言取码），但 UI 按此字段分屏展示：
     * Kotlin 页只看 Kotlin 的代码，Web 页只看 HTML，闲聊页只看对话。
     * 生成中途切模式也不会把这条消息挪到别的页。
     */
    val mode: DevMode = DevMode.KOTLIN,
    /**
     * [v13.0] Perplexity 答案引用来源。仅联网搜索命中的助手消息携带；
     * 本地生成 / 无搜索结果时为空，UI 不渲染引用区。
     */
    val sources: List<SourceRef> = emptyList()
)

/** [v12.31.0] 取某个模式页的消息（ChatScreen 分屏 + Activity 取码范围共用） */
fun List<Message>.forMode(mode: DevMode): List<Message> = filter { it.mode == mode }
