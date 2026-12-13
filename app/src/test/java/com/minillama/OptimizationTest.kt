package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [v15.0.24] 全量代码审查优化项的回归契约测试。
 * 纯函数部分直接跑逻辑；平台相关部分（Keystore/WebView/后台线程）用源码契约锁定，
 * 防止后续改动误回退这些安全/性能优化。
 */
class OptimizationTest {

    private fun src(rel: String): String =
        File("src/main/java/com/minillama/$rel").readText()

    // ---------- 纯函数：token 增量估算与原全量估算公式一致 ----------
    @Test
    fun incrementalTokenEstimateMatchesFullEstimate() {
        val samples = listOf(
            "",
            "hello world",
            "你好世界",
            "class MainActivity : AppCompatActivity() {",
            "fun main() { println(\"hello\") } // 注释中文",
            "一".repeat(100),
            "a".repeat(337)
        )
        for (s in samples) {
            var cjk = 0
            var ascii = 0
            for (ch in s) {
                if (CloudApiClient.isCjkChar(ch)) cjk++ else ascii++
            }
            assertEquals("增量估算应与全量一致: $s", CloudApiClient.estimateTokens(s),
                CloudApiClient.estimateTokensFromCounts(cjk, ascii))
        }
    }

    @Test
    fun friendlyErrorNeverLeaksBody() {
        val msg = CloudApiClient.friendlyError(418, "SECRET_BODY_SHOULD_NOT_APPEAR")
        assertFalse(msg.contains("SECRET_BODY_SHOULD_NOT_APPEAR"))
        assertTrue(msg.contains("418"))
    }

    // ---------- 源码契约：安全/性能改动不得回退 ----------
    @Test
    fun keystoreGuardsApiKeys() {
        val cloud = src("CloudModels.kt")
        assertTrue("云端 Key 必须走 Keystore 解密", cloud.contains("SecureKeyStore.decrypt"))
        assertTrue("云端 Key 必须走 Keystore 加密", cloud.contains("SecureKeyStore.encrypt"))
        assertTrue("必须保留旧数据降级", cloud.contains("ifEmpty { obfuscateKey"))
        val vault = src("TokenVault.kt")
        assertTrue("TokenVault 必须走 Keystore 解密", vault.contains("SecureKeyStore.decrypt"))
        assertTrue("TokenVault 必须走 Keystore 加密", vault.contains("SecureKeyStore.encrypt"))
        val secure = src("SecureKeyStore.kt")
        assertTrue("必须用 Android Keystore", secure.contains("AndroidKeyStore"))
        assertTrue("必须用 AES/GCM", secure.contains("AES/GCM/NoPadding"))
    }

    @Test
    fun webViewBridgeHardened() {
        val html = src("Html2ApkExporter.kt")
        assertTrue("必须关闭 file-from-URL 跨源", html.contains("allowFileAccessFromFileURLs = false"))
        assertTrue("必须关闭 universal access", html.contains("allowUniversalAccessFromFileURLs = false"))
        val bridge = src("IappyxJsBridge.kt")
        assertTrue("文件名必须净化", bridge.contains("private fun safeFile("))
        assertTrue("必须拒绝 .. 穿越", bridge.contains("name.contains(\"..\")"))
        assertTrue("宿主必须弱引用", bridge.contains("WeakReference"))
    }

    @Test
    fun streamHotPathOptimized() {
        val main = src("MainActivity.kt")
        // 云端 token 增量（不得再每 chunk 对全文 estimateTokens）
        assertTrue("云端 token 必须增量估算", main.contains("estimateTokensFromCounts(cjkCount, asciiCount)"))
        assertFalse("不得每 chunk 全量重扫", main.contains("estimateTokens(buf.toString())"))
        // 本地 guard 节流
        assertTrue("本地守卫必须节流扫描", main.contains("guardTick % 4 == 0"))
        // CrashReporter 后台采集
        val crash = src("CrashReporter.kt")
        assertTrue("logcat 必须后台采集", crash.contains("kt-syslog-capture"))
    }

    @Test
    fun logsReadOncePerPoll() {
        val ctrl = src("TermuxBuildController.kt")
        assertTrue("轮询须一次读全文复用", ctrl.contains("val fullLog ="))
        assertTrue("日志派生的错误行必须复用全文", ctrl.contains("uiErrorLines(fullLog)"))
    }
}
