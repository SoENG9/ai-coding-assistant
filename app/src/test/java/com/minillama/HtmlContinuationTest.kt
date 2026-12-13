package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [v15.0.30] Web 输出截断治本的契约测试。
 * 用户那份计算器 HTML 截断在 `// 输入`，事件绑定全丢 —— 这里锁定：
 * 截断能被识别、续写 prompt 带尾部锚点、续写片段能拼回、Web 模式给出更高预算。
 */
class HtmlContinuationTest {

    private val truncatedCalculator = """
        <!DOCTYPE html>
        <html lang="zh-CN">
        <head><meta charset="UTF-8"><title>计算器</title>
        <style>.btn{padding:18px}</style></head>
        <body>
        <div class="display" id="input">0</div>
        <button data-digit="7">7</button>
        <script>
        const state = { currentInput: '0' };
        function updateDisplay() { document.getElementById('input').textContent = state.currentInput; }
        // 输入
    """.trimIndent()

    private val completeCalculator = truncatedCalculator + """
        function inputDigit(d) { state.currentInput = d; updateDisplay(); }
        document.querySelectorAll('button').forEach(function(b){
            b.addEventListener('click', function(){ inputDigit(b.dataset.digit); });
        });
        </script>
        </body></html>
    """.trimIndent()

    @Test
    fun webModeGetsHigherTokenBudget() {
        assertEquals(8192, HtmlContinuation.maxTokensFor(true))
        assertEquals(2048, HtmlContinuation.maxTokensFor(false))
    }

    @Test
    fun truncatedHtmlDetected() {
        assertFalse("缺 </html> 的半截稿必须判为未完成", HtmlContinuation.isComplete(truncatedCalculator))
    }

    @Test
    fun completeHtmlRecognized() {
        assertTrue("含成对 script 与 </html> 的稿子应判为完整", HtmlContinuation.isComplete(completeCalculator))
    }

    @Test
    fun unclosedScriptDetectedEvenWithHtmlTag() {
        val broken = "<html><body><script>var a=1;\n</body></html>"
        assertFalse("script 没闭合，即便有 </html> 也判为未完成", HtmlContinuation.isComplete(broken))
    }

    @Test
    fun continuationPromptCarriesTailAnchor() {
        val prompt = HtmlContinuation.buildContinuationPrompt(truncatedCalculator)
        assertTrue(prompt.contains("// 输入"))
        assertTrue(prompt.contains("</script>"))
        assertTrue(prompt.contains("事件绑定"))
        assertTrue(prompt.contains("只输出断点之后的剩余内容"))
    }

    @Test
    fun mergeAppendsContinuation() {
        val cont = "function inputDigit(d){state.currentInput=d;updateDisplay();}\n</script></body></html>"
        val merged = HtmlContinuation.merge(truncatedCalculator, cont)
        assertTrue(merged.contains("// 输入"))
        assertTrue(merged.contains("inputDigit"))
        assertTrue(merged.trimEnd().endsWith("</html>"))
    }

    @Test
    fun mergeStripsFenceAndPrefersFullRewrite() {
        val withFence = "```html\n<inputDigit>OK</inputDigit>\n</html>\n```"
        val merged = HtmlContinuation.merge(truncatedCalculator, withFence)
        assertTrue(merged.contains("<inputDigit>OK</inputDigit>"))
        assertFalse(merged.contains("```"))

        val fullRewrite = "<!DOCTYPE html><html><body>重写的完整页面</body></html>"
        assertEquals(fullRewrite, HtmlContinuation.merge(truncatedCalculator, fullRewrite))
    }

    @Test
    fun emptyContinuationKeepsBase() {
        assertEquals(truncatedCalculator.trimEnd(), HtmlContinuation.merge(truncatedCalculator, "  "))
    }
}
