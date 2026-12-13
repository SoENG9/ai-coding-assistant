package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** [v13.1] Java / HTML 打包增强的单测（纯函数，不依赖 Android / dex） */
class PackagingEnhanceTest {

    // ---------- JavaSourceGuard ----------

    @Test
    fun javaStripFence() {
        val raw = "```java\npublic class MainActivity {}\n```"
        val out = JavaSourceGuard.stripFence(raw)
        assertTrue(out.startsWith("public class MainActivity"))
        assertTrue(!out.contains("```"))
    }

    @Test
    fun javaNormalizePackage_addsWhenMissing() {
        val src = "public class MainActivity {}"
        val out = JavaSourceGuard.normalizePackage(src)
        assertTrue(out.startsWith("package com.example.webapp"))
    }

    @Test
    fun javaNormalizePackage_replacesExisting() {
        val src = "package foo.bar;\npublic class MainActivity {}"
        val out = JavaSourceGuard.normalizePackage(src)
        assertTrue(out.startsWith("package com.example.webapp"))
        assertTrue(!out.contains("foo.bar"))
    }

    @Test
    fun javaPrepare_ok() {
        val src = "import android.app.Activity;\npublic class MainActivity extends Activity {}"
        val out = JavaSourceGuard.prepare(src)
        assertTrue(out.contains("package com.example.webapp"))
        assertTrue(out.contains("public class MainActivity"))
    }

    @Test
    fun javaPrepare_rejectsMissingMainActivity() {
        try {
            JavaSourceGuard.prepare("public class Foo {}")
            fail("应抛契约异常")
        } catch (e: JavaSourceGuard.JavaContractException) {
            assertTrue(e.message!!.contains("MainActivity"))
        }
    }

    @Test
    fun javaPrepare_rejectsRLayout() {
        val src = "public class MainActivity { void f(){ setContentView(R.layout.activity_main); } }"
        try {
            JavaSourceGuard.prepare(src)
            fail("应抛契约异常")
        } catch (e: JavaSourceGuard.JavaContractException) {
            assertTrue(e.message!!.contains("R 资源"))
        }
    }

    // ---------- HtmlPayload ----------

    @Test
    fun htmlExtract_fromFenceWithSurroundingText() {
        val raw = "这是代码：\n```html\n<html><body>hi</body></html>\n```\n希望有帮助"
        val out = HtmlPayload.extract(raw)
        assertTrue(out.startsWith("<html"))
        assertTrue(out.endsWith("</html>"))
        assertTrue(!out.contains("这是代码"))
        assertTrue(!out.contains("```"))
    }

    @Test
    fun htmlExtract_fromDoctype() {
        val raw = "<!DOCTYPE html><html><body>x</body></html> 多余文字"
        val out = HtmlPayload.extract(raw)
        assertTrue(out.startsWith("<!DOCTYPE"))
        assertTrue(out.endsWith("</html>"))
    }

    @Test
    fun htmlExtract_rejectsNonHtml() {
        try {
            HtmlPayload.extract("public class MainActivity {}")
            fail("应抛契约异常")
        } catch (e: HtmlPayload.HtmlContractException) {
            assertTrue(e.message!!.contains("HTML"))
        }
    }

    // ---------- Html2ApkExporter.extractHtml（v14.1 云端截断容错） ----------

    @Test
    fun html2apkExtract_unclosedFence() {
        // 云端输出被 maxTokens 截断、漏写结尾围栏：旧 CodeBlockParser 解析为空，新容错提取仍可拿到 HTML
        val raw = "下面是完整页面：\n```html\n<!DOCTYPE html>\n<html><head><title>T</title></head>\n<body><h1>Hi</h1>"
        val out = Html2ApkExporter.extractHtml(listOf(raw))
        assertTrue(out.startsWith("<!DOCTYPE"))
        assertTrue(out.contains("<h1>Hi</h1>"))
        assertTrue(!out.contains("下面是完整页面"))
        assertTrue(!out.contains("```"))
    }

    @Test
    fun html2apkExtract_plainHtmlNoFence() {
        val raw = "<!DOCTYPE html>\n<html lang=\"zh\"><body><p>" + "x".repeat(50) + "</p></body></html>\n说明：直接保存"
        val out = Html2ApkExporter.extractHtml(listOf(raw))
        assertTrue(out.startsWith("<!DOCTYPE"))
        assertTrue(out.endsWith("</html>"))
        assertTrue(!out.contains("说明"))
    }

    @Test
    fun html2apkExtract_picksLastMessageWithHtml() {
        val texts = listOf("上一条是 Kotlin 代码", "无效回复", "<html><body>" + "y".repeat(50) + "</body></html>")
        val out = Html2ApkExporter.extractHtml(texts)
        assertTrue(out.startsWith("<html"))
        assertTrue(out.contains("y".repeat(50)))
    }

    @Test
    fun html2apkExtract_rejectsNoHtml() {
        try {
            Html2ApkExporter.extractHtml(listOf("```css\n.notebook-title { color: red; }\n```", "一段说明文字"))
            fail("应抛契约异常")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("HTML"))
        }
    }
}
