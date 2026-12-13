package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.ZipInputStream
import java.io.ByteArrayInputStream

/** [v14.7] 极简 WebView 套壳工程测试：纯原生、assets、INTERNET、无 Node/npm */
class WebViewShellProjectTest {

    private val html = "<!DOCTYPE html><html><head><title>T</title></head><body>hi</body></html>"

    @Test
    fun manifestHasInternetPermission() {
        val files = WebViewShellProject.buildFiles(html, "测试")
        val m = files["app/src/main/AndroidManifest.xml"]!!
        assertTrue(m.contains("android.permission.INTERNET"))
        assertTrue(m.contains("android.intent.category.LAUNCHER"))
    }

    @Test
    fun mainActivityIsPureNativeFullscreenWebView() {
        val files = WebViewShellProject.buildFiles(html, "测试")
        val kt = files["app/src/main/java/com/example/webapp/MainActivity.kt"]!!
        assertTrue(kt.contains("import android.app.Activity"))
        assertTrue(kt.contains("WebView(this)"))
        assertTrue(kt.contains("file:///android_asset/index.html"))
        assertTrue(kt.contains("allowFileAccess = true"))
        assertTrue(kt.contains("setWebViewClient"))
        assertTrue(!kt.contains("androidx."))
    }

    @Test
    fun htmlStoredInAssetsVerbatim() {
        val files = WebViewShellProject.buildFiles(html, "测试")
        assertTrue(files["app/src/main/assets/index.html"]!!.contains(html))
    }

    @Test
    fun noNodeNoNpmNoThirdPartyDeps() {
        val files = WebViewShellProject.buildFiles(html, "测试")
        val all = files.values.joinToString("\n")
        assertTrue(!all.contains("node_modules", ignoreCase = true))
        assertTrue(!all.contains("package.json", ignoreCase = true))
        assertTrue(!all.contains("androidx."))
        val appGradle = files["app/build.gradle"]!!
        assertTrue(appGradle.contains("id 'com.android.application'"))
        assertTrue(!appGradle.contains("implementation '"))
    }

    @Test
    fun buildProducesZipWithAssets() {
        val r = WebViewShellProject.build(html, "测试")
        assertTrue(r.fileName.endsWith(".zip"))
        val zis = ZipInputStream(ByteArrayInputStream(r.bytes))
        val names = mutableListOf<String>()
        var e = zis.nextEntry
        while (e != null) { names += e.name; zis.closeEntry(); e = zis.nextEntry }
        assertTrue(names.any { it.endsWith("/app/src/main/assets/index.html") })
        assertTrue(names.any { it.endsWith("/app/src/main/AndroidManifest.xml") })
        assertTrue(names.any { it.endsWith("/MainActivity.kt") })
        assertTrue(names.any { it.endsWith("/build.gradle") })
    }
}
