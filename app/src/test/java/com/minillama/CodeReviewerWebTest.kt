package com.minillama

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [v12.21.0] CodeReviewer WEB 模式回归（此前 6 个契约测试全部只跑 KOTLIN）：
 * webChecks 的三条规则（Android 语法串台 / Page-setData 小程序写法 / 结构缺失）此前零覆盖。
 */
class CodeReviewerWebTest {

    /** 与用户实测的记事本产物同构的最小单文件 HTML */
    private val goodHtml = """
        <!DOCTYPE html>
        <html>
        <head><style>body{background:#0d0d1a}</style></head>
        <body>
        <script>
        class Note { constructor(t, c) { this.title = t; this.content = c; } }
        function save() { localStorage.setItem('note', JSON.stringify(new Note('a','b'))); }
        </script>
        </body>
        </html>
    """.trimIndent()

    @Test
    fun validSingleFileHtml_passesHard() {
        val r = CodeReviewer.review("文件：index.html\n```html\n$goodHtml\n```", DevMode.WEB)
        assertTrue("意外 blocker：${r.hardIssues}", r.passedHard)
        assertTrue("合法单文件 HTML 不应报结构缺失", r.issues.none { it.rule == "结构缺失" })
        assertTrue("合法 HTML 不应报语法串台", r.issues.none { it.rule == "语法串台" })
    }

    @Test
    fun htmlWithoutSkeleton_flagsMissingStructure() {
        val r = CodeReviewer.review("```html\nconst x = 1;\nconsole.log(x);\n```", DevMode.WEB)
        assertTrue(r.issues.any { it.rule == "结构缺失" })
    }

    @Test
    fun androidLeakInsideHtmlBlock_flagged() {
        val leaked = """
            ```html
            <html><script>
            import android.content.Context
            </script></html>
            ```
        """.trimIndent()
        val r = CodeReviewer.review(leaked, DevMode.WEB)
        assertTrue(
            "HTML 块里的 Android 代码必须被抓（代码块标记错或语法串台）",
            r.issues.any { it.rule == "代码块标记错" || it.rule == "语法串台" }
        )
    }

    @Test
    fun kotlinBlockInWebMode_flaggedWrongTag() {
        val wrong = """
            ```kotlin
            fun main() { println("hi") }
            ```
        """.trimIndent()
        val r = CodeReviewer.review(wrong, DevMode.WEB)
        assertTrue(r.issues.any { it.rule == "代码块标记错" })
    }

    @Test
    fun truncatedWebOutput_stillBlocks() {
        // 未闭合围栏残段被并入审查（v6.4 修复）；且残段含未闭合花括号 → 结构不完整 → blocker
        val r = CodeReviewer.review("```html\n<html><body><script>function save() { loca", DevMode.WEB, truncated = true)
        assertFalse("截断且结构不完整的输出必须 blocker", r.passedHard)
    }
}
