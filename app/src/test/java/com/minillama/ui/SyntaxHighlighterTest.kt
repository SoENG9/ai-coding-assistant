package com.minillama.ui

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [v12.30.0] ANR 回归：语法高亮必须限制 span 数量与代码长度。
 *
 * 背景：真机 ANR trace 主线程停在
 * StaticLayoutFactory.build → TextLayout → AndroidParagraph，
 * 根因是旧 tokenizer 给每个标点单独建 span，长代码产生数千个 span，
 * Compose 排版时每个 span 都要分配 native TextPaint，主线程一次布局 >5 秒。
 */
class SyntaxHighlighterTest {

    @Test
    fun shortCode_boundSpanCount() {
        val out = SyntaxHighlighter.highlight("package com.demo\nclass A {\n  fun f() = 1\n}")
        // 合并相邻同类 token 后，十几行代码不应该出现几十个 span
        assertTrue(out.spanStyles.size <= 40)
        assertTrue(out.text.contains("class A"))
    }

    @Test
    fun longCode_fallsBackToPlainText() {
        val code = buildString {
            append("package com.demo\n")
            repeat(500) { append("val x$it = $it + 1 // comment here\n") }
        }
        val out = SyntaxHighlighter.highlight(code)
        assertTrue(out.text == code)
        assertTrue(out.spanStyles.isEmpty())
    }

    @Test
    fun manyTokensUnderCharLimit_stillFallsBack() {
        // 长度 < 5000 但 token 数远超 600：同样必须退回纯文本
        val code = buildString { repeat(150) { append("a.b.c.d.e(); val x = 1 + 2;\n") } }
        assertTrue(code.length < 5000)
        val out = SyntaxHighlighter.highlight(code)
        assertTrue(out.spanStyles.isEmpty())
    }
}
