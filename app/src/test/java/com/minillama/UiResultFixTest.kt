package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [v15.0.31] 三项修复的回归测试：
 *  1. 发送后收起软键盘；
 *  2. 后台编译提示条白色不透明背景；
 *  3. Web 左下角打包精确取最后一段 HTML 代码块（不再被排错说明文字污染）。
 */
class UiResultFixTest {

    private fun chatSrc(): String {
        val f = java.io.File("src/main/java/com/minillama/ui/ChatScreen.kt")
        assertTrue("ChatScreen.kt 应存在", f.isFile)
        return f.readText()
    }

    // ---------- 1. 发送收键盘 ----------

    @Test
    fun sendButtonHidesKeyboard() {
        val s = chatSrc()
        assertTrue("须有统一的发送包装函数", s.contains("fun submitInput()"))
        assertTrue("发送包装里必须 clearFocus 收键盘", s.contains("focusManager.clearFocus()"))
        // 两个发送按钮（普通 + 排错）都改走包装，避免漏掉某个入口
        val occurrences = Regex("submitInput\\(\\)").findAll(s).count()
        assertTrue("普通发送与排错发送都应调用 submitInput，实际 $occurrences 处", occurrences >= 3)
    }

    // ---------- 2. 编译提示条白底 ----------

    @Test
    fun buildBannerUsesOpaqueWhiteBackground() {
        val s = chatSrc()
        val start = s.indexOf("private fun BuildInProgressBanner(")
        assertTrue("应能定位 BuildInProgressBanner", start >= 0)
        val next = s.indexOf("@Composable", start + 10)
        val body = s.substring(start, if (next > start) next else s.length)
        assertTrue("提示条背景必须是白色不透明", body.contains(".background(Color.White)"))
        assertTrue("不得再用半透明主色背景", !body.contains("AppColors.Primary.copy(alpha = 0.16f"))
        assertTrue("文字须用深色保证可读", body.contains("color = AppColors.Text,"))
    }

    // ---------- 3. Web 左下角打包取码 ----------

    @Test
    fun latestHtmlBlockSkipsDebugProse() {
        val debugMsg = """
            求助排错
            逻辑错误：按下数字再按运算符时符号跑到了数字前面。
            （说明文字已折叠，只保留代码）
        """.trimIndent()
        val oldDraft = "```html\n<!DOCTYPE html>\n<html><body>OLD</body></html>\n```"
        val freshDraft = "```html\n<!DOCTYPE html>\n<html><body>NEW 计算器</body></html>\n```"
        val out = HtmlPayload.latestHtmlBlock(listOf(debugMsg, oldDraft, freshDraft))
        assertNotNull("应能提取到 HTML", out)
        assertTrue("必须取最后一段（排错后）的稿", out!!.contains("NEW"))
        assertTrue("不得混入排错说明文字", !out.contains("求助排错"))
        assertTrue("不得混入旧稿", !out.contains("OLD"))
    }

    @Test
    fun latestHtmlBlockHandlesUnclosedFence() {
        // token 截断导致结束围栏缺失：宽松解析仍要取到这段 HTML
        val truncated = "```html\n<!DOCTYPE html>\n<html><body>半截但可提取</body>"
        val out = HtmlPayload.latestHtmlBlock(listOf(truncated))
        assertNotNull("未闭合围栏也应提取到 HTML", out)
        assertTrue(out!!.contains("半截但可提取"))
    }

    @Test
    fun latestHtmlBlockReturnsNullForProseOnly() {
        val out = HtmlPayload.latestHtmlBlock(listOf("一段纯文字说明", "```kotlin\nfun main() {}\n```"))
        assertEquals(null, out)
    }

    @Test
    fun webNoArgBuildPrefersPreciseHtmlBlock() {
        val f = java.io.File("src/main/java/com/minillama/MainActivity.kt")
        assertTrue("MainActivity.kt 应存在", f.isFile)
        val s = f.readText()
        assertTrue("无参打包须先精确取 HTML 代码块", s.contains("HtmlPayload.latestHtmlBlock(scopedTexts)"))
        val iPrecise = s.indexOf("HtmlPayload.latestHtmlBlock(scopedTexts)")
        val iFallback = s.indexOf("Html2ApkExporter.extractHtml(scopedTexts)")
        assertTrue("精确提取须在拼接提取回退之前", iPrecise >= 0 && iFallback > iPrecise)
        // 右上角代码块链路不受影响
        assertTrue("右上角仍直接传代码块正文", s.contains("buildAndInstallApk(pastedHtml = src)"))
    }
}
