package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [v12.31.0] 三个模式页分屏：同一份底层列表按发送时的模式投影 */
class MessageModeTest {

    private fun msg(text: String, mode: DevMode) = Message("id_$text", text, true, mode = mode)

    @Test
    fun forMode_showsOnlyThatPage() {
        val all = listOf(
            msg("kotlin-1", DevMode.KOTLIN),
            msg("chat-1", DevMode.CHAT),
            msg("web-1", DevMode.WEB),
            msg("kotlin-2", DevMode.KOTLIN)
        )
        assertEquals(listOf("kotlin-1", "kotlin-2"), all.forMode(DevMode.KOTLIN).map { it.content })
        assertEquals(listOf("web-1"), all.forMode(DevMode.WEB).map { it.content })
        assertEquals(listOf("chat-1"), all.forMode(DevMode.CHAT).map { it.content })
        assertEquals(4, all.size) // 过滤不删数据，切回去还在
    }

    @Test
    fun forMode_emptyPageIsEmpty() {
        val all = listOf(msg("k", DevMode.KOTLIN))
        assertTrue(all.forMode(DevMode.WEB).isEmpty())
    }

    @Test
    fun modeIsSnapshotAtSendTime_notCurrentUiMode() {
        // 发送时打标为 KOTLIN；之后 UI 切到 CHAT，消息仍属于 Kotlin 页
        val sent = msg("代码", DevMode.KOTLIN)
        assertEquals(DevMode.KOTLIN, sent.mode)
        assertEquals(1, listOf(sent).forMode(DevMode.KOTLIN).size)
        assertTrue(listOf(sent).forMode(DevMode.CHAT).isEmpty())
    }
}
