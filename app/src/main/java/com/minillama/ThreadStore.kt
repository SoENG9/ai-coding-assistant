package com.minillama

import android.content.Context
import java.util.Base64

/**
 * [v13.0] Perplexity 资料库会话线程持久化。
 *
 * 设计要点：
 * - 线程 = 一次完整对话（标题 + 模式 + 消息 + 更新时间 + 收藏 + 集合名）。
 * - 落盘用 SharedPreferences 存一个紧凑文本快照。编解码刻意 **不依赖 org.json**：
 *   JVM 单测环境里 org.json 是 stub（此前 CloudApiClient 已踩坑），纯 Kotlin 字符串
 *   方案让 ThreadStore 可直接单测，也避免大消息体 JSON 解析占主线程。
 * - 分隔符选择控制字符（\u0001 字段 / \u0002 记录 / \u0003 引用）+ 每段 Base64，
 *   这样正文里的换行、代码、分隔符都不会破坏结构。
 * - 读写方法本身是纯函数（除 Context 读写），IO 由调用方放 Dispatchers.IO。
 */

data class ChatThread(
    val id: String,
    val title: String,
    val mode: DevMode,
    val messages: List<Message>,
    val updatedAt: Long = System.currentTimeMillis(),
    val starred: Boolean = false,
    val collection: String = ""
) {
    /** 首条用户问题作为标题,过长截断 */
    companion object {
        fun titleFrom(firstUserText: String): String {
            val oneLine = firstUserText.replace('\n', ' ').trim()
            return if (oneLine.length > 24) oneLine.take(24) + "…" else oneLine.ifBlank { "新对话" }
        }
    }
}

object ThreadStore {
    private const val PREF = "perplexity_threads"
    private const val KEY = "threads_v1"

    private const val F = '\u0001' // 字段分隔
    private const val R = '\u0002' // 线程记录分隔
    private const val T = '\u0003' // 引用分隔
    private const val M = '\u0004' // 消息分隔

    // [v15.0.24] 保存前裁剪上限：历史无限增长会让整表 Base64 编码变慢甚至卡主线程。
    // 仅裁剪待写入的数据；decode/load 解析逻辑保持不变，旧快照仍可正常读回。
    private const val MAX_THREADS_ON_SAVE = 100
    private const val MAX_MESSAGE_CHARS_ON_SAVE = 20_000

    // ---------- 编解码（纯 Kotlin，可单测） ----------

    private fun enc(s: String): String =
        Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))

    private fun dec(s: String): String = try {
        String(Base64.getDecoder().decode(s), Charsets.UTF_8)
    } catch (_: Exception) { "" }

    // 引用区整体 Base64 编码成单一字段，避免其内部 F/T 分隔符污染消息字段切分
    private fun encodeSources(srcs: List<SourceRef>): String = enc(buildString {
        for (s in srcs) {
            append(s.ordinal).append(F)
            append(enc(s.source)).append(F)
            append(enc(s.title)).append(F)
            append(enc(s.snippet)).append(F)
            append(enc(s.url)).append(T)
        }
    })

    private fun decodeSources(blob: String): List<SourceRef> {
        val raw = dec(blob)
        if (raw.isEmpty()) return emptyList()
        val out = mutableListOf<SourceRef>()
        for (chunk in raw.split(T)) {
            if (chunk.isEmpty()) continue
            try {
                val sp = chunk.split(F)
                if (sp.size < 5) continue
                out += SourceRef(
                    ordinal = sp[0].toIntOrNull() ?: (out.size + 1),
                    source = dec(sp[1]), title = dec(sp[2]),
                    snippet = dec(sp[3]), url = dec(sp[4])
                )
            } catch (_: Exception) { }
        }
        return out
    }

    // 消息区整体再做一层 Base64，使内部嵌套的 F/M 控制字符不污染外层字段切分
    private fun encodeMessages(msgs: List<Message>): String = enc(buildString {
        for (m in msgs) {
            append(enc(m.id)).append(F)
            append(enc(m.content)).append(F)
            append(if (m.isUser) 1 else 0).append(F)
            append(enc(m.status)).append(F)
            append(if (m.isError) 1 else 0).append(F)
            append(if (m.draft) 1 else 0).append(F)
            append(enc(m.mode.name)).append(F)
            append(encodeSources(m.sources))  // 单字段，内部已 Base64
            append(M)
        }
    })

    private fun decodeMessages(blob: String): List<Message> {
        val raw = dec(blob)
        if (raw.isEmpty()) return emptyList()
        val out = mutableListOf<Message>()
        for (chunk in raw.split(M)) {
            if (chunk.isEmpty()) continue
            try {
                val mp = chunk.split(F)
                if (mp.size < 8) continue
                out += Message(
                    id = dec(mp[0]), content = dec(mp[1]), isUser = mp[2] == "1",
                    status = dec(mp[3]), isError = mp[4] == "1", draft = mp[5] == "1",
                    mode = DevMode.fromName(dec(mp[6])), sources = decodeSources(mp[7])
                )
            } catch (_: Exception) { }
        }
        return out
    }

    fun encode(threads: List<ChatThread>): String = buildString {
        for (t in threads) {
            append(enc(t.id)).append(F)
            append(enc(t.title)).append(F)
            append(enc(t.mode.name)).append(F)
            append(t.updatedAt).append(F)
            append(if (t.starred) 1 else 0).append(F)
            append(enc(t.collection)).append(F)
            append(encodeMessages(t.messages)).append(R)
        }
    }

    fun decode(raw: String): List<ChatThread> {
        if (raw.isEmpty()) return emptyList()
        val out = mutableListOf<ChatThread>()
        for (rec in raw.split(R)) {
            if (rec.isEmpty()) continue
            try {
                val p = rec.split(F)
                if (p.size < 7) continue
                out += ChatThread(
                    id = dec(p[0]), title = dec(p[1]),
                    mode = DevMode.fromName(dec(p[2])),
                    updatedAt = p[3].toLongOrNull() ?: 0L,
                    starred = p[4] == "1",
                    collection = dec(p[5]),
                    messages = decodeMessages(p[6])
                )
            } catch (_: Exception) {
                // 单条损坏跳过，不影响其余线程
            }
        }
        return out
    }

    // ---------- Context 读写 ----------

    fun load(context: Context): List<ChatThread> = try {
        decode(context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY, "") ?: "")
    } catch (_: Exception) { emptyList() }

    fun save(context: Context, threads: List<ChatThread>) {
        try {
            // [v15.0.24] 按更新时间保留最近 100 个线程，单条消息正文截断到 20000 字符后再编码
            val trimmed = threads
                .sortedByDescending { it.updatedAt }
                .take(MAX_THREADS_ON_SAVE)
                .map { t ->
                    t.copy(messages = t.messages.map { m ->
                        if (m.content.length > MAX_MESSAGE_CHARS_ON_SAVE)
                            m.copy(content = m.content.take(MAX_MESSAGE_CHARS_ON_SAVE))
                        else m
                    })
                }
            context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit().putString(KEY, encode(trimmed)).apply()
        } catch (_: Exception) { }
    }

    /** -upsert：同 id 覆盖，否则插到最前。返回新列表 */
    fun upsert(threads: List<ChatThread>, thread: ChatThread): List<ChatThread> {
        val idx = threads.indexOfFirst { it.id == thread.id }
        return if (idx >= 0) threads.toMutableList().also { it[idx] = thread }
        else listOf(thread) + threads
    }

    /** 按更新时间降序（最近在前） */
    fun sorted(threads: List<ChatThread>): List<ChatThread> =
        threads.sortedByDescending { it.updatedAt }
}
