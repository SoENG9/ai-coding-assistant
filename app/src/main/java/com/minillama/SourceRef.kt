package com.minillama

/**
 * [v13.0] Perplexity 答案引用来源。一次联网搜索命中后，把结构化结果挂到助手消息上，
 * UI 在 Answer Card 里渲染编号上标 ¹²³ 与可展开的「来源 N」列表。
 *
 * @param ordinal 展示序号（从 1 开始）
 * @param source  来源站点名，如 Bing / StackOverflow / 自定义服务商
 * @param title   结果标题
 * @param snippet 摘要（展示时截断，避免增加文本布局压力）
 * @param url     原文链接（可为空，本地生成/无链接时为空串）
 */
data class SourceRef(
    val ordinal: Int = 0,
    val source: String = "",
    val title: String = "",
    val snippet: String = "",
    val url: String = ""
)

/** 把联网搜索结果转成带序号的引用来源列表 */
fun List<SearchHelper.SearchResult>.toSourceRefs(): List<SourceRef> =
    mapIndexed { idx, r ->
        SourceRef(
            ordinal = idx + 1,
            source = r.source,
            title = r.title,
            snippet = r.snippet,
            url = r.url
        )
    }
