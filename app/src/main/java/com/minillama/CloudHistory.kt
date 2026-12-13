package com.minillama

/**
 * [v14.3.0] 云端多轮上下文装配。
 *
 * 旧现象：云端每次请求只发 system + 本轮 user，**历史一条都不带**，所以
 * 「闲聊」里第二句「那它呢」模型完全接不上；代码模式里「把标题改成红色」也会从零重写。
 *
 * 这里按当前页（mode）取历史，只保留助手/用户的正文，跳过错误气泡；
 * 单条裁剪 + 总预算封顶，避免把上一轮几千行代码整段塞回去烧 token。
 */
object CloudHistory {

    /** 单轮总预算（字符数，约 3~4k token，配合本轮 prompt 不会顶爆上下文） */
    const val DEFAULT_MAX_CHARS = 6000

    /** 最多带几轮（user/assistant 各算一条） */
    const val DEFAULT_MAX_TURNS = 10

    fun build(
        all: List<Message>,
        page: DevMode,
        maxChars: Int = DEFAULT_MAX_CHARS,
        maxTurns: Int = DEFAULT_MAX_TURNS
    ): List<CloudApiClient.Turn> {
        val scoped = all.forMode(page)
        // 本轮 user 已经进列表了：它的前一条才是历史
        val lastUser = scoped.indexOfLast { it.isUser }
        if (lastUser <= 0) return emptyList()

        var budget = maxChars
        val out = ArrayDeque<CloudApiClient.Turn>()
        for (i in lastUser - 1 downTo 0) {
            val m = scoped[i]
            if (m.isError || m.content.isBlank()) continue
            val limit = if (m.isUser) maxChars / 4 else maxChars / 2
            val clipped = clip(m.content, limit)
            if (budget - clipped.length < 0) break
            budget -= clipped.length
            out.addFirst(CloudApiClient.Turn(fromUser = m.isUser, text = clipped))
            if (out.size >= maxTurns) break
        }
        return out.toList()
    }

    /** 超长消息保留头尾：代码的关键（package/import/结尾括号）都在两端，砍中间最不伤信息 */
    fun clip(text: String, limit: Int): String {
        val t = text.trim()
        if (limit <= 32 || t.length <= limit) return t
        val head = limit * 7 / 10
        val tail = limit - head - 6
        return t.take(head) + "\n…（略）…\n" + t.takeLast(tail.coerceAtLeast(0))
    }
}
