package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [v14.8] 闲聊记录文本化测试：模式过滤、顺序、错误跳过、空态 */
class ChatTranscriptTest {

    private fun user(id: String, text: String) = Message(id, text, true, mode = DevMode.CHAT)
    private fun ai(id: String, text: String) = Message(id, text, false, mode = DevMode.CHAT)

    @Test
    fun keepsChatOnlyInOrderWithTurnNumbers() {
        val msgs = listOf(
            user("1", "问题一"), ai("2", "回答一"),
            user("3", "问题二"), ai("4", "回答二")
        )
        val t = ChatTranscript.build(msgs, "我的助手", "2026-12-07 18:30")
        assertTrue(t.contains("【我的助手 · 闲聊记录】"))
        assertTrue(t.contains("导出时间：2026-12-07 18:30"))
        assertTrue(t.contains("共 4 条消息"))
        assertTrue(t.indexOf("问题一") < t.indexOf("回答一"))
        assertTrue(t.indexOf("回答一") < t.indexOf("问题二"))
        assertTrue(t.contains("[1] 我："))
        assertTrue(t.contains("[2] 我："))
        assertTrue(t.contains("    助手："))
    }

    @Test
    fun filtersOtherModesAndErrorsAndBlank() {
        val msgs = listOf(
            user("1", "闲聊问题"),
            Message("2", "Kotlin 代码块", true, mode = DevMode.KOTLIN),
            Message("3", "Web 代码块", false, mode = DevMode.WEB),
            Message("4", "硬拦截提示", false, isError = true, mode = DevMode.CHAT),
            ai("5", "  "),
            ai("6", "有效回答")
        )
        val t = ChatTranscript.build(msgs)
        assertTrue(t.contains("共 2 条消息"))
        assertTrue(t.contains("闲聊问题"))
        assertTrue(t.contains("有效回答"))
        assertFalse(t.contains("Kotlin 代码块"))
        assertFalse(t.contains("硬拦截提示"))
    }

    @Test
    fun emptyStateHasPlaceholder() {
        val t = ChatTranscript.build(emptyList())
        assertTrue(t.contains("当前没有闲聊记录"))
        assertFalse(ChatTranscript.hasContent(emptyList()))
    }

    @Test
    fun hasContentOnlyCountsChatMessages() {
        assertFalse(ChatTranscript.hasContent(listOf(
            Message("1", "代码", false, mode = DevMode.KOTLIN),
            Message("2", "错误", false, isError = true, mode = DevMode.CHAT)
        )))
        assertTrue(ChatTranscript.hasContent(listOf(ai("3", "回答"))))
    }
}
