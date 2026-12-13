package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [v14.3.0] 云端多轮上下文装配的单测 */
class CloudHistoryTest {

    private fun msg(text: String, user: Boolean, mode: DevMode = DevMode.CHAT, error: Boolean = false) =
        Message(id = text.take(4), content = text, isUser = user, isError = error, mode = mode)

    @Test
    fun keepsPriorTurnsExcludingCurrentUser() {
        val list = listOf(
            msg("第一句", true),
            msg("第一答", false),
            msg("第二句", true)
        )
        val h = CloudHistory.build(list, DevMode.CHAT)
        assertEquals(2, h.size)
        assertTrue(h[0].fromUser)
        assertEquals("第一句", h[0].text)
        assertEquals("第一答", h[1].text)
        assertTrue(!h.any { it.text == "第二句" })
    }

    @Test
    fun skipsErrorBubbles() {
        val list = listOf(
            msg("问", true),
            msg("☁️ 请求失败", false, error = true),
            msg("再问", true)
        )
        val h = CloudHistory.build(list, DevMode.CHAT)
        assertEquals(1, h.size)
        assertEquals("问", h[0].text)
    }

    @Test
    fun onlySameModePage() {
        val list = listOf(
            msg("Kotlin页", true, DevMode.KOTLIN),
            msg("Kotlin答", false, DevMode.KOTLIN),
            msg("闲聊问", true, DevMode.CHAT)
        )
        val h = CloudHistory.build(list, DevMode.CHAT)
        assertTrue(h.isEmpty())
    }

    @Test
    fun respectsMaxTurns() {
        val list = mutableListOf<Message>()
        repeat(10) {
            list += msg("q$it", true)
            list += msg("a$it", false)
        }
        list += msg("current", true)
        val h = CloudHistory.build(list, DevMode.CHAT, maxTurns = 4)
        assertEquals(4, h.size)
        // 最近的在前（尾部）：a9 是最后一条历史
        assertEquals("a9", h.last().text)
    }

    @Test
    fun clipsLongText() {
        val big = "头".repeat(4000) + "尾".repeat(4000)
        val clipped = CloudHistory.clip(big, 1000)
        assertTrue(clipped.length < 1100)
        assertTrue(clipped.contains("…（略）…"))
        assertTrue(clipped.startsWith("头"))
        assertTrue(clipped.endsWith("尾"))
    }
}
