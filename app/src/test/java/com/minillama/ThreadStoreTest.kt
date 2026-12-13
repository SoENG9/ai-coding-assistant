package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/** [v13.0] 资料库线程编解码单测：纯 Kotlin 编解码，无 org.json 依赖 */
class ThreadStoreTest {

    private fun sampleThreads() = listOf(
        ChatThread(
            id = "t1", title = "写一个记账本", mode = DevMode.WEB,
            messages = listOf(
                Message("m1", "帮我写个记账本", true, mode = DevMode.WEB),
                Message(
                    "m2", "已完成 ```html\n<html>body</html>\n```", false,
                    status = "完成", mode = DevMode.WEB,
                    sources = listOf(
                        SourceRef(1, "Bing", "HTML 入门", "摘要\n第二行", "https://example.com/a"),
                        SourceRef(2, "StackOverflow", "localStorage", "snippet", "")
                    )
                )
            ),
            updatedAt = 1700000000000L, starred = true, collection = "Web 项目"
        ),
        ChatThread(
            id = "t2", title = "Kotlin 报错排查", mode = DevMode.KOTLIN,
            messages = listOf(Message("m3", "空指针异常", true, mode = DevMode.KOTLIN)),
            updatedAt = 1699999999000L
        )
    )

    @Test
    fun encodeDecode_roundTrip_preservesAllFields() {
        val original = sampleThreads()
        val raw = ThreadStore.encode(original)
        val decoded = ThreadStore.decode(raw)
        assertEquals(2, decoded.size)
        val t1 = decoded.first { it.id == "t1" }
        assertEquals("写一个记账本", t1.title)
        assertEquals(DevMode.WEB, t1.mode)
        assertTrue(t1.starred)
        assertEquals("Web 项目", t1.collection)
        assertEquals(1700000000000L, t1.updatedAt)
        assertEquals(2, t1.messages.size)
        val answer = t1.messages[1]
        assertTrue(answer.content.contains("```html"))
        assertEquals("完成", answer.status)
        assertEquals(2, answer.sources.size)
        assertEquals("Bing", answer.sources[0].source)
        assertEquals("摘要\n第二行", answer.sources[0].snippet)
        assertEquals("https://example.com/a", answer.sources[0].url)
    }

    @Test
    fun encodeDecode_emptyAndSpecialChars() {
        val threads = listOf(
            ChatThread(
                id = "x", title = "特殊字符 \u0001 \u0002 分隔", mode = DevMode.CHAT,
                messages = listOf(
                    Message("a", "第一行\n第二行 \u0003 tab\t\"引号\"", true, mode = DevMode.CHAT)
                )
            )
        )
        val decoded = ThreadStore.decode(ThreadStore.encode(threads))
        assertEquals(1, decoded.size)
        assertEquals("特殊字符 \u0001 \u0002 分隔", decoded[0].title)
        assertEquals("第一行\n第二行 \u0003 tab\t\"引号\"", decoded[0].messages[0].content)
    }

    @Test
    fun decode_corruptedRecord_isSkipped() {
        val raw = ThreadStore.encode(sampleThreads()) + "\u0002garbage\u0001broken"
        val decoded = ThreadStore.decode(raw)
        // 损坏记录被跳过，完好的两条仍在
        assertTrue(decoded.size >= 2)
    }

    @Test
    fun upsert_and_sort() {
        val threads = sampleThreads()
        val updated = ThreadStore.upsert(threads, threads[1].copy(title = "改标题", updatedAt = 1800000000000L))
        assertEquals(2, updated.size)
        val sorted = ThreadStore.sorted(updated)
        assertEquals("改标题", sorted[0].title) // 更新时间最新在前
        val added = ThreadStore.upsert(threads, ChatThread("t3", "新", DevMode.CHAT, emptyList(), 1900000000000L))
        assertEquals(3, added.size)
    }

    @Test
    fun titleFrom_truncatesAndFallsBack() {
        assertEquals("短问题", ChatThread.titleFrom("短问题"))
        val long = "一".repeat(40)
        assertTrue(ChatThread.titleFrom(long).endsWith("…"))
        assertEquals("新对话", ChatThread.titleFrom("  \n "))
    }

    // [v15.0.22] 历史对话按首条提问关键词命名：多行/前后空白压成单行标题
    @Test
    fun titleFrom_flattensMultilineIntoKeyword() {
        val titled = ChatThread.titleFrom("  帮我写一个\n记账本 App  \n带图表 ")
        assertTrue("标题应含关键词", titled.contains("记账本") && titled.contains("带图表"))
        assertFalse("标题不应含换行", titled.contains("\n"))
        assertTrue("标题不应有首尾空白", titled == titled.trim())
        // 超长仍截断到 24 字符 + 省略号
        val longOneLine = "写一个功能完整的记账本应用并且要有统计图表".repeat(3)
        val short = ChatThread.titleFrom(longOneLine)
        assertTrue(short.endsWith("…"))
        assertTrue(short.length <= 25)
    }

    // [v15.0.22] 新建对话前必须先保存当前对话，保证「新增后原对话保留」
    @Test
    fun newThreadPersistsCurrentBeforeClearing() {
        val src = java.io.File("src/main/java/com/minillama/MainActivity.kt").readText()
        val start = src.indexOf("private fun newThread()")
        assertTrue("应能定位 newThread", start >= 0)
        val nextFun = src.indexOf("private fun ", start + 12)
        val body = src.substring(start, if (nextFun > start) nextFun else src.length)
        val persistAt = body.indexOf("persistCurrentThread()")
        val clearAt = body.indexOf("messages.clear()")
        assertTrue("newThread 必须调用 persistCurrentThread", persistAt >= 0)
        assertTrue("保存必须发生在清空之前", persistAt >= 0 && clearAt >= 0 && persistAt < clearAt)
    }

    @Test
    fun searchResult_toSourceRefs_startsAtOne() {
        val hits = listOf(
            SearchHelper.SearchResult("Bing", "t1", "s1", "u1"),
            SearchHelper.SearchResult("SO", "t2", "s2", "u2")
        )
        val refs = hits.toSourceRefs()
        assertEquals(1, refs[0].ordinal)
        assertEquals(2, refs[1].ordinal)
        assertEquals("u1", refs[0].url)
    }
}
