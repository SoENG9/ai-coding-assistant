package com.minillama

import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * [v11.0] html2apk —— 把 AI 生成的 HTML 打包成「可用手机 IDE 编译成 APK」的 WebView 套壳项目。
 *
 * 为什么不是端侧直接签名出 APK：
 * AXML 二进制包名 patch + APK Signature Scheme v2 + PackageInstaller 这条链在真机上坑极多
 * （签名算法兼容、Android 14 targetSdk 限制、未知来源安装授权），且沙箱无法验证，
 * 硬做只会交付一个装不上/签不过的东西。改为生成一个标准 Android 项目 ZIP，
 * 交给手机上已安装的 CodeAssist / AIDE / Termux 编译 —— 复用它们成熟的端侧编译链。
 *
 * 套壳项目内含 iappyxOS 兼容桥接：生成的 HTML 无需改动即可在真 APK 里访问
 * 存储/剪贴板/通知/设备等能力（通过 window.iappyx），与 App 内预览行为一致。
 */
object Html2ApkExporter {

    private const val PACKAGE = "com.example.webapp"
    private const val APP_NAME = "Generated App"

    data class ApkProjectResult(val bytes: ByteArray, val fileName: String, val htmlFound: Boolean)

    /**
     * [v14.1] 从对话文本中提取完整 HTML（纯函数、可单测）。
     *
     * 旧实现依赖 CodeBlockParser 的「成对围栏 ```」，云端输出被 maxTokens 截断、
     * 或模型漏写结束围栏时解析为空 → 用户点「另存为源码」直接报「没有找到可打包的 HTML」。
     * 新实现不依赖围栏：直接从全文找 <!DOCTYPE / <html 起点，截到 </html>（缺失则取到文末），
     * 围栏标记与前后解释文字天然被排除在起点之前 / 终点之后。
     */
    fun extractHtml(texts: List<String>): String {
        val joined = texts.joinToString("\n")
        val lower = joined.lowercase(Locale.ROOT)
        val start = lower.indexOf("<!doctype").takeIf { it >= 0 }
            ?: lower.indexOf("<html").takeIf { it >= 0 }
            ?: throw IllegalArgumentException("没有找到可打包的 HTML 代码块")
        val endTag = "</html>"
        val endIdx = lower.lastIndexOf(endTag)
        val end = if (endIdx > start) endIdx + endTag.length else joined.length
        val html = joined.substring(start, end).trim()
        if (html.length < 40) throw IllegalArgumentException("没有找到可打包的 HTML 代码块")
        return html
    }

    /** 从对话里提取最后一个 HTML 代码块，构建套壳项目 ZIP */
    fun export(messages: List<Message>): ApkProjectResult {
        // [v14.1] 首选容错提取（抗围栏截断），失败再退回成对围栏解析（兼容旧格式）
        val texts = messages.filter { !it.isUser && !it.isError }.map { it.content }
        val html = try {
            extractHtml(texts)
        } catch (_: IllegalArgumentException) {
            messages.filter { !it.isUser && !it.isError }
                .flatMap { CodeBlockParser.parse(it.content) }
                .filter { b ->
                    val lang = b.language.lowercase(Locale.ROOT)
                    lang == "html" || b.code.contains("<!DOCTYPE", ignoreCase = true) || b.code.contains("<html", ignoreCase = true)
                }
                .lastOrNull()?.code?.trim()
                ?: throw IllegalArgumentException("没有找到可打包的 HTML 代码块")
        }
        val entries = buildShellProject(html)
        val bytes = zip(entries)
        val ts = java.text.SimpleDateFormat("MMdd_HHmmss", Locale.getDefault()).format(java.util.Date())
        return ApkProjectResult(bytes, "Html2Apk_$ts.zip", true)
    }

    private fun buildShellProject(html: String): LinkedHashMap<String, String> {
        val files = linkedMapOf<String, String>()
        val srcDir = "app/src/main/java/${PACKAGE.replace('.', '/')}/"
        files[srcDir + "MainActivity.kt"] = mainActivityKt()
        files[srcDir + "IappyxBridge.kt"] = bridgeKt()
        files["app/src/main/assets/index.html"] = html + "\n"

        files["settings.gradle.kts"] = SETTINGS_GRADLE
        files["build.gradle.kts"] = ROOT_GRADLE
        files["gradle.properties"] = GRADLE_PROPERTIES
        files["gradle/wrapper/gradle-wrapper.properties"] = GRADLE_WRAPPER
        files["app/build.gradle.kts"] = APP_GRADLE
        files["app/src/main/AndroidManifest.xml"] = MANIFEST
        files["app/src/main/res/values/strings.xml"] = STRINGS
        files["build.sh"] = BUILD_SH
        files["README-如何编译成APK.md"] = README
        return files
    }

    /** 把 JS shim 转成 Kotlin 原始字符串字面量（JS 里不含 """ ，安全） */
    private fun shimLiteral(): String = "\"\"\"\n" + IappyxSpec.BRIDGE_SHIM + "\n\"\"\""

    private fun mainActivityKt(): String = """
package $PACKAGE

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import android.webkit.ValueCallback
import android.webkit.WebView
import android.webkit.WebViewClient

class MainActivity : Activity() {
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // [v12.17.5] 手机适配：允许绘制系统栏背景，状态栏颜色改为跟随页面主题（meta theme-color）
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        val web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = true
        // [v15.0.24] 安全：对齐 WebViewShellProject，保留 allowFileAccess 仅用于加载本 assets 页面，
        // 禁止 JS 跨源读取其它 file:// 文件，避免桥接被借用来越权访问私有目录。
        web.settings.allowFileAccessFromFileURLs = false
        web.settings.allowUniversalAccessFromFileURLs = false
        web.settings.javaScriptCanOpenWindowsAutomatically = true
        web.addJavascriptInterface(IappyxBridge(this, web), "AndroidBridge")
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                view?.evaluateJavascript(SHIM, null)
                // [v12.17.5] 状态栏颜色与页面主题一致：读取 meta[name=theme-color]，合法色值才应用
                val themeColorJs = "(function(){var m=document.querySelector('meta[name=theme-color]');return m?m.content:'';})()"
                val cb = ValueCallback<String> { v ->
                    val c = v?.trim()?.trim('"')
                    if (c != null && Regex("^#[0-9a-fA-F]{6,8}${'$'}").matches(c)) {
                        runOnUiThread { window.statusBarColor = Color.parseColor(c) }
                    }
                }
                view?.evaluateJavascript(themeColorJs, cb)
            }
        }
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
    }

    companion object {
        const val SHIM = ${shimLiteral()}
    }
}
""".trimIndent()

    private fun bridgeKt(): String = """
package $PACKAGE

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.widget.Toast
import org.json.JSONObject
import java.io.File

/** iappyxOS 兼容原生桥接：与预览器 window.iappyx 契约一致 */
class IappyxBridge(private val activity: Activity, private val web: android.webkit.WebView) {

    private val prefs by lazy { activity.getSharedPreferences("iappyx", Context.MODE_PRIVATE) }
    private val filesDir by lazy { File(activity.filesDir, "iappyx_files").apply { mkdirs() } }

    @android.webkit.JavascriptInterface
    fun save(k: String, v: String) { prefs.edit().putString(k, v).apply() }

    @android.webkit.JavascriptInterface
    fun load(k: String): String = prefs.getString(k, null) ?: "null"

    @android.webkit.JavascriptInterface
    fun remove(k: String) { prefs.edit().remove(k).apply() }

    @android.webkit.JavascriptInterface
    fun toast(t: String) { activity.runOnUiThread { Toast.makeText(activity, t, Toast.LENGTH_SHORT).show() } }

    @android.webkit.JavascriptInterface
    fun vibrate(ms: Int) {
        val v = activity.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(ms.toLong(), VibrationEffect.DEFAULT_AMPLITUDE))
        else @Suppress("DEPRECATION") v.vibrate(ms.toLong())
    }

    @android.webkit.JavascriptInterface
    fun share(t: String) {
        val i = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, t) }
        activity.startActivity(Intent.createChooser(i, "分享"))
    }

    @android.webkit.JavascriptInterface
    fun clipboardWrite(t: String) {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("iappyx", t))
    }

    @android.webkit.JavascriptInterface
    fun clipboardRead(): String {
        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        return cm.primaryClip?.getItemAt(0)?.text?.toString() ?: "null"
    }

    @android.webkit.JavascriptInterface
    fun saveFile(n: String, c: String): String = try {
        File(filesDir, n).writeText(c); "true"
    } catch (e: Exception) { "false" }

    @android.webkit.JavascriptInterface
    fun loadFile(n: String): String = try {
        File(filesDir, n).readText()
    } catch (e: Exception) { "null" }

    @android.webkit.JavascriptInterface
    fun deleteFile(n: String): String = try { File(filesDir, n).delete().toString() } catch (e: Exception) { "false" }

    @android.webkit.JavascriptInterface
    fun listFiles(): String {
        val arr = org.json.JSONArray()
        filesDir.listFiles()?.forEach { arr.put(it.name) }
        return arr.toString()
    }

    @android.webkit.JavascriptInterface
    fun clearFiles() { filesDir.listFiles()?.forEach { it.delete() } }

    @android.webkit.JavascriptInterface
    fun deviceInfo(): String {
        val o = JSONObject()
        o.put("platform", "Android")
        o.put("model", Build.MODEL)
        o.put("version", Build.VERSION.RELEASE)
        o.put("sdk", Build.VERSION.SDK_INT)
        return o.toString()
    }

    @android.webkit.JavascriptInterface
    fun notify(title: String, body: String) {
        toast(title + ": " + body)
    }

    @android.webkit.JavascriptInterface
    fun cameraTakePhoto(id: String) {
        fireCb(id, JSONObject().put("ok", false).put("error", "camera_not_implemented_in_shell").toString())
    }

    @android.webkit.JavascriptInterface
    fun locationGetPosition(id: String) {
        fireCb(id, JSONObject().put("ok", false).put("error", "location_not_implemented_in_shell").toString())
    }

    @android.webkit.JavascriptInterface
    fun httpRequest(js: String, id: String) {
        fireCb(id, JSONObject().put("ok", false).put("error", "http_use_native_http_in_shell").toString())
    }

    private fun fireCb(id: String, json: String) {
        // [v12.17.7] JSONObject.quote 输出完整转义的 JS 字符串字面量（含 \r \t 控制符），不再手工拼接
        val literal = org.json.JSONObject.quote(json)
        activity.runOnUiThread {
            web.evaluateJavascript("window.__iappyxFireCb&&window.__iappyxFireCb('" + id + "'," + literal + ")", null)
        }
    }
}
""".trimIndent()

    private fun zip(entries: Map<String, String>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            entries.forEach { (path, content) ->
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private val SETTINGS_GRADLE = """
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "HtmlApp"
include(":app")
""".trimIndent()

    private val ROOT_GRADLE = """
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
}
""".trimIndent()

    private val APP_GRADLE = """
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "$PACKAGE"
    compileSdk = 34
    defaultConfig {
        applicationId = "$PACKAGE"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
""".trimIndent()

    private val GRADLE_PROPERTIES = """
org.gradle.jvmargs=-Xmx1536m -Dfile.encoding=UTF-8
android.useAndroidX=true
kotlin.code.style=official
android.nonTransitiveRClass=true
""".trimIndent()

    private val GRADLE_WRAPPER = """
distributionBase=GRADLE_USER_HOME
distributionPath=wrapper/dists
distributionUrl=https://services.gradle.org/distributions/gradle-8.7-bin.zip
zipStoreBase=GRADLE_USER_HOME
zipStorePath=wrapper/dists
""".trimIndent()

    private val MANIFEST = """
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.VIBRATE" />
    <application
        android:allowBackup="true"
        android:label="@string/app_name"
        android:theme="@android:style/Theme.Material.Light.NoActionBar"
        android:usesCleartextTraffic="true">
        <activity android:name=".MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
""".trimIndent()

    private val STRINGS = """
<?xml version="1.0" encoding="utf-8"?>
<resources><string name="app_name">$APP_NAME</string></resources>
""".trimIndent()

    private val BUILD_SH = """
#!/data/data/com.termux/files/usr/bin/bash
# Termux 一键编译：把本 ZIP 里的项目解压后用 gradlew 编译出 APK
# 用法：把本 ZIP 放到 ~/llama-build/ 下，执行：bash build.sh <zip文件名>
set -e
ZIP="${'$'}{1:-$(ls -t *.zip | head -1)}"
NAME="${'$'}{ZIP%.zip}"
mkdir -p "${'$'}NAME"
unzip -o "${'$'}ZIP" -d "${'$'}NAME"
cd "${'$'}NAME"
if [ ! -f gradlew ]; then
  echo "未找到 gradlew，请在 Android Studio / CodeAssist / AIDE 中打开本项目编译"
  exit 1
fi
chmod +x gradlew
./gradlew assembleDebug
echo "APK 已生成：${'$'}(pwd)/app/build/outputs/apk/debug/app-debug.apk"
""".trimIndent()

    private val README = """
# HTML → APK（WebView 套壳项目）

本 ZIP 由「AI 编程助手」从对话里的 HTML 代码块自动生成，是一个完整 Android 项目，
内含 window.iappyx 兼容桥接，生成的 HTML 无需改动即可作为真 App 运行。

## 编译成 APK（三选一）
1. **CodeAssist / PocketCode**：解压本 ZIP，在 App 里「打开项目」选解压后的目录，点 Build。
2. **AIDE**：解压到手机存储，AIDE → 打开项目 → 选该目录，编译运行。
3. **Termux**（需自行装好 jdk/kotlin/android-sdk）：把 ZIP 放到 ~/llama-build，执行 `bash build.sh 本文件.zip`。

## 说明
- package 固定为 com.example.webapp，如需改包名请同步改 AndroidManifest / build.gradle.kts。
- 摄像头/定位/联网等能力在套壳里是占位实现；需要完整原生能力请用 iappyxOS 容器。
""".trimIndent()
}
