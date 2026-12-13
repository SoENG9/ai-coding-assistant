package com.minillama

import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * [v14.7.0] Web 模式「极简 WebView 套壳工程」生成器。
 *
 * 设计目标（用户明确要求）：
 *   - 工程只有纯原生 MainActivity（无 androidx、无第三方库），里面只有一个全屏 WebView；
 *   - WebView 允许加载 file:///android_asset/index.html（setWebViewClient + 允许 file 访问）；
 *   - AI 生成的 HTML/CSS/JS 合并写入 app/src/main/assets/index.html；
 *   - AndroidManifest.xml 声明 INTERNET 权限；
 *   - 绝不引入 Node.js / npm —— 没有任何 JS 构建步骤，HTML 原样塞进 assets。
 *
 * 用途：
 *   1) 端侧 OnDeviceApkBuilder 打包失败时 → 生成此极简工程，交给 Termux 编译（备用路线）；
 *   2) 【导出 ZIP】时可导出此工程，用户导入 AIDE / Android Studio / Termux 编译。
 *
 * 纯 JVM 字符串生成，便于单测。
 */
object WebViewShellProject {

    const val APK_RELATIVE = "app/build/outputs/apk/debug/app-debug.apk"

    private val PACKAGE_RE = Regex("""(?m)^\s*package\s+([\w.]+)""")

    data class Result(
        val files: Map<String, String>,
        val packageName: String,
        val mainClass: String,
        val bytes: ByteArray,
        val fileName: String
    )

    /**
     * 生成完整极简 WebView 工程文件表。
     * @param html 完整 HTML（已由 HtmlPayload.extract 规范化）
     * @param appName 应用名，用于 label / 工程目录
     * @param packageHint 包名（默认 com.example.webapp）
     */
    fun buildFiles(html: String, appName: String, packageHint: String = "com.example.webapp"): Map<String, String> {
        val pkg = packageHint
        val mainClass = "MainActivity"
        val label = appName.trim().ifBlank { "Generated App" }
        val files = linkedMapOf<String, String>()

        // ---- Gradle 工程骨架（Groovy，Termux/AIDE 都能编，无 Node/npm）----
        files["settings.gradle"] = settings(label)
        files["build.gradle"] = rootGradle()
        files["gradle.properties"] = gradleProperties()
        files["app/build.gradle"] = appGradle(pkg)
        files["app/proguard-rules.pro"] = "# 极简 WebView 套壳，不混淆\n"
        // gradlew 转发脚本：Termux 用 pkg 装的 gradle，绕开外部存储可执行位失效
        files["gradlew"] = TermuxScripts.gradlewShim()

        // ---- Manifest：INTERNET 权限 + 入口 Activity ----
        files["app/src/main/AndroidManifest.xml"] = manifest(pkg, mainClass)
        files["app/src/main/res/values/strings.xml"] = strings(label)

        // ---- 纯原生 MainActivity：一个全屏 WebView，允许 file:///android_asset/ ----
        files["app/src/main/java/${pkg.replace('.', '/')}/$mainClass.kt"] = mainActivity(pkg)
        // [v15.0] 原生超能力：AndroidBridge（showToast/saveToLocal/vibrate）
        files["app/src/main/java/${pkg.replace('.', '/')}/AndroidBridge.kt"] = androidBridge(pkg)

        // ---- HTML 原样写入 assets（无 npm / 无打包器）----
        files["app/src/main/assets/index.html"] = if (html.endsWith("\n")) html else html + "\n"

        files["README.txt"] = readme(pkg, mainClass, label)
        return files
    }

    /** 生成工程并打包成 ZIP（顶层套一层安全目录名） */
    fun build(html: String, appName: String, packageHint: String = "com.example.webapp"): Result {
        val files = buildFiles(html, appName, packageHint)
        val safeName = appName.trim().ifBlank { "WebViewApp" }
            .replace(Regex("""[^\w\u4e00-\u9fa5-]"""), "_").take(24)
        val zipped = linkedMapOf<String, String>()
        files.forEach { (path, content) -> zipped["$safeName/$path"] = content }
        val bytes = zip(zipped)
        val ts = java.text.SimpleDateFormat("MMdd_HHmmss", Locale.getDefault()).format(java.util.Date())
        return Result(files, packageHint, "MainActivity", bytes, "WebViewApp_${safeName}_$ts.zip")
    }

    /** 纯原生 WebView Activity：只一个全屏 WebView，允许 file 访问 */
    fun mainActivity(pkg: String): String = """
        package $pkg

        import android.annotation.SuppressLint
        import android.app.Activity
        import android.os.Bundle
        import android.view.WindowManager
        import android.webkit.WebSettings
        import android.webkit.WebView
        import android.webkit.WebViewClient

        /**
         * 极简 WebView 套壳：整个界面只有一个全屏 WebView，
         * 加载 file:///android_asset/index.html（AI 生成的 HTML 原样放在 assets）。
         * 纯原生实现，不依赖 androidx / 任何第三方库。
         */
        class MainActivity : Activity() {
            private var webView: WebView? = null

            @SuppressLint("SetJavaScriptEnabled")
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)

                val web = WebView(this)
                webView = web
                web.settings.javaScriptEnabled = true
                web.settings.domStorageEnabled = true
                // 允许加载 file:///android_asset/ 下的网页
                web.settings.allowFileAccess = true
                web.settings.allowContentAccess = true
                web.settings.cacheMode = WebSettings.LOAD_NO_CACHE
                // [v15.0 安全策略] 禁止 JS 读取其它 file:// 文件，只允许本 assets 页；
                // 关闭自动弹窗，降低恶意脚本借桥接越权的面。
                web.settings.allowFileAccessFromFileURLs = false
                web.settings.allowUniversalAccessFromFileURLs = false
                web.settings.javaScriptCanOpenWindowsAutomatically = false
                // [v15.0] 注入原生桥接：window.AndroidBridge.showToast/saveToLocal/vibrate。
                // 只暴露这一个受控对象，@JavascriptInterface 注解的方法才可被调用（Android 4.2+）。
                web.addJavascriptInterface(AndroidBridge(this), "AndroidBridge")
                web.setWebViewClient(object : WebViewClient() {
                    // 页面内跳转继续留在 WebView 内，不跳出系统浏览器
                    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = false
                })

                setContentView(web)
                web.loadUrl("file:///android_asset/index.html")
            }

            // 返回键先让 WebView 回退历史，没有历史再退出
            override fun onBackPressed() {
                val web = webView
                if (web != null && web.canGoBack()) web.goBack() else super.onBackPressed()
            }
        }
    """.trimIndent() + "\n"

    /**
     * [v15.0] 原生桥接类：注入到套壳 WebView 的 window.AndroidBridge。
     * 只提供三个安全、离线可用的方法：showToast / saveToLocal / vibrate。
     * 所有 @JavascriptInterface 方法运行在 JavaBridge 线程，UI 操作 post 到主线程。
     * saveToLocal 用应用私有 SharedPreferences，不落外部目录、不联网。
     */
    fun androidBridge(pkg: String): String = """
        package $pkg

        import android.annotation.SuppressLint
        import android.content.Context
        import android.os.Build
        import android.os.Handler
        import android.os.Looper
        import android.os.VibrationEffect
        import android.os.Vibrator
        import android.webkit.JavascriptInterface
        import android.widget.Toast

        /** 供网页调用的原生能力桥接；只有带 @JavascriptInterface 的方法对 JS 可见 */
        class AndroidBridge(private val ctx: Context) {
            private val prefs = ctx.getSharedPreferences("web_shell_store", Context.MODE_PRIVATE)
            private val mainHandler = Handler(Looper.getMainLooper())

            private fun ui(action: () -> Unit) {
                mainHandler.post(action)
            }

            /** 弹一条原生提示 */
            @JavascriptInterface
            fun showToast(text: String) {
                ui { Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show() }
            }

            /** 同步存一个字符串到本地（应用私有），返回是否成功 */
            @JavascriptInterface
            fun saveToLocal(key: String, value: String): Boolean = try {
                prefs.edit().putString(key, value).apply()
                true
            } catch (_: Exception) { false }

            /** 读取本地字符串，没有返回空串 */
            @JavascriptInterface
            fun loadFromLocal(key: String): String = try {
                prefs.getString(key, "") ?: ""
            } catch (_: Exception) { "" }

            /** 震动 ms 毫秒；无震动硬件时静默失败 */
            @SuppressLint("MissingPermission")
            @JavascriptInterface
            fun vibrate(ms: Long) {
                val vibrator = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
                    } else {
                        @Suppress("DEPRECATION")
                        vibrator.vibrate(ms)
                    }
                } catch (_: Exception) {}
            }
        }
    """.trimIndent() + "\n"

    /** Manifest：INTERNET + VIBRATE 权限 + 全屏 WebView 入口 */
    /**
     * [v15.0.8] 全 ASCII：注释原来是中文，真机 AGP manifest merger 在非 UTF-8 locale 下
     * 会把 prolog 里的中文当成非法内容（Content is not allowed in prolog）。改为英文并统一 LF。
     */
    fun manifest(pkg: String, mainClass: String): String = TermuxProjectBuilder.sanitizeXml("""
        <?xml version="1.0" encoding="utf-8"?>
        <manifest xmlns:android="http://schemas.android.com/apk/res/android">

            <!-- WebView may load remote resources; INTERNET is also needed as a fallback -->
            <uses-permission android:name="android.permission.INTERNET" />
            <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
            <!-- Required by AndroidBridge.vibrate() -->
            <uses-permission android:name="android.permission.VIBRATE" />

            <application
                android:allowBackup="true"
                android:label="@string/app_name"
                android:theme="@android:style/Theme.Material.Light.NoActionBar"
                android:supportsRtl="true">
                <activity
                    android:name=".$mainClass"
                    android:exported="true">
                    <intent-filter>
                        <action android:name="android.intent.action.MAIN" />
                        <category android:name="android.intent.category.LAUNCHER" />
                    </intent-filter>
                </activity>
            </application>
        </manifest>
    """.trimIndent() + "\n", """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.INTERNET" />
    <application android:allowBackup="true" android:label="@string/app_name" android:theme="@android:style/Theme.Material.Light.NoActionBar">
        <activity android:name=".$mainClass" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
""")

    private fun settings(label: String): String = """
        pluginManagement {
            repositories { google(); mavenCentral(); gradlePluginPortal() }
        }
        dependencyResolutionManagement {
            repositories { google(); mavenCentral() }
        }
        rootProject.name = '${label.replace("'", "")}'
        include ':app'
    """.trimIndent() + "\n"

    private fun rootGradle(): String = """
        plugins {
            id 'com.android.application' version '8.1.4' apply false
        }
    """.trimIndent() + "\n"

    private fun gradleProperties(): String = """
        org.gradle.jvmargs=-Xmx1536m -Dfile.encoding=UTF-8
        android.useAndroidX=false
    """.trimIndent() + "\n"

    /** 模块级：无任何依赖（纯 android.* WebView），无需 Node/npm */
    private fun appGradle(pkg: String): String = """
        plugins {
            id 'com.android.application'
        }

        android {
            namespace '$pkg'
            compileSdk 34

            defaultConfig {
                applicationId "$pkg"
                minSdk 24
                targetSdk 34
                versionCode 1
                versionName "1.0"
            }

            buildTypes {
                release {
                    minifyEnabled false
                    proguardFiles getDefaultProguardFile('proguard-android-optimize.txt'), 'proguard-rules.pro'
                }
            }

            compileOptions {
                sourceCompatibility JavaVersion.VERSION_17
                targetCompatibility JavaVersion.VERSION_17
            }
        }

        // 极简工程：不引入任何 third-party 依赖，HTML 原样放 assets，无 npm / 无构建 JS
        dependencies {
        }
    """.trimIndent() + "\n"

    private fun strings(label: String): String = """
        <?xml version="1.0" encoding="utf-8"?>
        <resources>
            <string name="app_name">${escapeXml(label)}</string>
        </resources>
    """.trimIndent() + "\n"

    private fun readme(pkg: String, mainClass: String, label: String): String = """
        $label —— 极简 WebView 套壳工程（由「AI 编程助手」生成）
        ================================================================
        入口：$mainClass    包名：$pkg

        这个工程只有纯原生 MainActivity（一个全屏 WebView），
        加载 app/src/main/assets/index.html —— 就是 AI 生成的网页，原样放入。
        没有任何 androidx / 第三方库，更没有 Node.js / npm（HTML 不需要任何 JS 构建）。

        编译方式（二选一）：
        1. Termux：cd 到本目录 → export ANDROID_HOME=${'$'}HOME/android-sdk
             → ./gradlew assembleDebug
        2. AIDE / Android Studio：直接 Open 本目录 → Run
        产物：app/build/outputs/apk/debug/app-debug.apk
    """.trimIndent() + "\n"

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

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
}
