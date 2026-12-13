package com.minillama

import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * [v14.4.0] 「极简可编译工程」导出器（AIDE / Android Studio 都能直接 Import）。
 *
 * 为什么单独做一个：ProjectExporter 产的是 Kotlin DSL + AGP 8.5 的现代工程，AIDE 根本吃不下；
 * 而端侧一旦因为 androidx / R 资源编不了，用户手上只剩一段「编译不过的代码」。这里把
 * 当前这份代码补成一棵最小可编译的 Gradle 工程：
 *
 *   - Groovy `build.gradle`（经典 apply plugin 写法，AIDE 与 AS 7.x 都能读）
 *   - 按代码里真实出现的 androidx/Compose/material 推断依赖，不多写一行
 *   - 缺什么资源就补什么桩：R.layout → 生成含对应 id 的 FrameLayout，
 *     R.string / R.color / R.drawable → 生成 values/drawable 占位，保证「打开就能编过」
 *
 * 纯函数、无 Android 依赖，便于单测。
 */
object AideProjectExporter {

    data class Result(
        val bytes: ByteArray,
        val fileName: String,
        /** 顶层目录名（解压后的工程文件夹） */
        val projectDir: String,
        val entries: Int,
        /** 推断出的依赖，便于 toast/日志 */
        val deps: List<String>
    )

    private val PACKAGE_RE = Regex("""(?m)^\s*package\s+([\w.]+)""")
    private val MAIN_CLASS_RE = Regex("""class\s+(\w+)\s*:\s*(?:androidx\.appcompat\.app\.)?(?:AppCompat|Component)?Activity\b""")
    private val R_LAYOUT = Regex("""\bR\.layout\.(\w+)""")
    private val R_STRING = Regex("""\bR\.string\.(\w+)""")
    private val R_COLOR = Regex("""\bR\.color\.(\w+)""")
    private val R_DRAWABLE = Regex("""\bR\.drawable\.(\w+)""")
    private val R_ID = Regex("""\bR\.id\.(\w+)""")
    private val R_ID_TYPED = Regex("""findViewById\s*<\s*([\w.]+)\s*>\s*\(\s*R\.id\.(\w+)\s*\)""")

    /** 能直接当 XML 标签用的控件（其余一律退化成 View，只为「编得过」） */
    private val WIDGET_TAGS = mapOf(
        "TextView" to "TextView", "Button" to "Button", "EditText" to "EditText",
        "ImageView" to "ImageView", "ImageButton" to "ImageButton",
        "LinearLayout" to "LinearLayout", "FrameLayout" to "FrameLayout",
        "RelativeLayout" to "RelativeLayout", "ScrollView" to "ScrollView",
        "ListView" to "ListView", "GridView" to "GridView", "Spinner" to "Spinner",
        "SeekBar" to "SeekBar", "Switch" to "Switch", "CheckBox" to "CheckBox",
        "RadioButton" to "RadioButton", "RadioGroup" to "RadioGroup",
        "ProgressBar" to "ProgressBar", "WebView" to "WebView",
        "RecyclerView" to "androidx.recyclerview.widget.RecyclerView",
        "ConstraintLayout" to "androidx.constraintlayout.widget.ConstraintLayout",
        "MaterialButton" to "com.google.android.material.button.MaterialButton",
        "TextInputEditText" to "com.google.android.material.textfield.TextInputEditText",
        "FloatingActionButton" to "com.google.android.material.floatingactionbutton.FloatingActionButton"
    )

    fun export(kotlinCode: String, appName: String, appIdHint: String = "com.example.webapp"): Result {
        val code = KotlinCompileCompat.stripFence(kotlinCode)
        val pkg = detectPackage(code, appIdHint)
        val mainClass = detectMainClass(code)
        val deps = inferDeps(code)
        val usesCompose = deps.any { it.contains("compose-bom") }
        val usesAppCompat = code.contains("AppCompatActivity") || code.contains("androidx.appcompat")
        val safeName = appName.trim().ifBlank { "GeneratedApp" }
            .replace(Regex("""[^\w\u4e00-\u9fa5-]"""), "_").take(24)
        val projectDir = safeName

        val files = linkedMapOf<String, String>()
        // ---- Gradle 骨架（Groovy，经典写法）----
        files["settings.gradle"] = SETTINGS
        files["build.gradle"] = ROOT_GRADLE
        files["gradle.properties"] = GRADLE_PROPERTIES
        files["app/build.gradle"] = appGradle(pkg, deps, usesCompose)
        files["app/proguard-rules.pro"] = "# 导出工程默认不混淆\n"

        // ---- Manifest + 源码 ----
        files["app/src/main/AndroidManifest.xml"] = manifest(pkg, mainClass)
        val srcPath = "app/src/main/java/${pkg.replace('.', '/')}/${if (mainClass == "MainActivity") "MainActivity" else mainClass}.kt"
        files[srcPath] = code.trimEnd() + "\n"

        // ---- 资源：主题 / 应用名 ----
        files["app/src/main/res/values/styles.xml"] = styles(usesAppCompat)
        files["app/src/main/res/values/strings.xml"] = strings(appName, code)
        if (R_COLOR.containsMatchIn(code)) {
            files["app/src/main/res/values/colors.xml"] = colors(code)
        }
        // ---- R.layout / R.drawable 桩，缺了就编不过 ----
        val idTypes = idTypes(code)
        R_LAYOUT.findAll(code).map { it.groupValues[1] }.distinct().forEach { name ->
            files["app/src/main/res/layout/$name.xml"] = layoutStub(idTypes)
        }
        R_DRAWABLE.findAll(code).map { it.groupValues[1] }.distinct().forEach { name ->
            files["app/src/main/res/drawable/$name.xml"] = DRAWABLE_STUB
        }
        files["README-AIDE.txt"] = readme(safeName, pkg, mainClass, deps, usesCompose)

        // ---- 套一层工程目录再打包 ----
        val zipped = linkedMapOf<String, String>()
        files.forEach { (path, content) -> zipped["$projectDir/$path"] = content }
        val bytes = zip(zipped)
        val ts = java.text.SimpleDateFormat("MMdd_HHmmss", Locale.getDefault()).format(java.util.Date())
        return Result(bytes, "AideProject_${safeName}_$ts.zip", projectDir, zipped.size, deps)
    }

    /** 代码里的 package；非法或缺失时退回 hint */
    fun detectPackage(code: String, hint: String = "com.example.webapp"): String {
        val p = PACKAGE_RE.find(code)?.groupValues?.get(1)?.trim()
        return if (p != null && Regex("""^[a-zA-Z_]\w*(\.[a-zA-Z_]\w*)+$""").matches(p)) p else hint
    }

    /** 继承 Activity 的主类名，默认 MainActivity */
    fun detectMainClass(code: String): String =
        MAIN_CLASS_RE.find(code)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: "MainActivity"

    /**
     * 只按代码里真实出现的类型补依赖，避免把工程撑成"全家桶"。
     * [v15.0.24] 已与 TermuxProjectBuilder.appGradle() 的依赖版本表逐项核对：
     * compose-bom 2024.02.00、activity-compose 1.8.2、appcompat 1.6.1、recyclerview 1.3.2、
     * constraintlayout 2.1.4、material 1.11.0、core-ktx 1.12.0、lifecycle 2.7.0 均一致，无需改数值。
     */
    fun inferDeps(code: String): List<String> {
        val deps = mutableListOf<String>()
        val compose = code.contains("@Composable") || code.contains("androidx.compose") ||
            code.contains("setContent {") || code.contains("setContent{")
        if (compose) {
            deps += "implementation platform('androidx.compose:compose-bom:2024.02.00')"
            deps += "implementation 'androidx.compose.ui:ui'"
            deps += "implementation 'androidx.compose.material3:material3'"
            deps += "implementation 'androidx.activity:activity-compose:1.8.2'"
        }
        if (code.contains("AppCompatActivity") || code.contains("androidx.appcompat")) {
            deps += "implementation 'androidx.appcompat:appcompat:1.6.1'"
        }
        if (code.contains("RecyclerView") || code.contains("androidx.recyclerview")) {
            deps += "implementation 'androidx.recyclerview:recyclerview:1.3.2'"
        }
        if (code.contains("ConstraintLayout") || code.contains("androidx.constraintlayout")) {
            deps += "implementation 'androidx.constraintlayout:constraintlayout:2.1.4'"
        }
        if (code.contains("MaterialButton") || code.contains("TextInputLayout") ||
            code.contains("com.google.android.material")
        ) {
            deps += "implementation 'com.google.android.material:material:1.11.0'"
        }
        if (code.contains("androidx.core.")) {
            deps += "implementation 'androidx.core:core-ktx:1.12.0'"
        }
        if (code.contains("androidx.lifecycle")) {
            deps += "implementation 'androidx.lifecycle:lifecycle-runtime-ktx:2.7.0'"
        }
        return deps
    }

    /** findViewById<T>(R.id.x) 推断出的 id → 控件类型；没推断到的给 View */
    fun idTypes(code: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        R_ID_TYPED.findAll(code).forEach { m ->
            val type = m.groupValues[1].substringAfterLast('.')
            map[m.groupValues[2]] = type
        }
        R_ID.findAll(code).forEach { m -> map.putIfAbsent(m.groupValues[1], "View") }
        return map
    }

    // ---------------- 各文件内容 ----------------

    private val SETTINGS = """
        include ':app'
        rootProject.name = 'GeneratedApp'
    """.trimIndent() + "\n"

    private val ROOT_GRADLE = """
        buildscript {
            repositories { google(); mavenCentral() }
            dependencies {
                classpath 'com.android.tools.build:gradle:7.4.2'
                classpath "org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.22"
            }
        }
        allprojects {
            repositories { google(); mavenCentral() }
        }
    """.trimIndent() + "\n"

    private val GRADLE_PROPERTIES = """
        org.gradle.jvmargs=-Xmx2048m
        android.useAndroidX=true
        android.enableJetifier=true
    """.trimIndent() + "\n"

    private fun appGradle(pkg: String, deps: List<String>, compose: Boolean): String {
        val sb = StringBuilder()
        sb.append("apply plugin: 'com.android.application'\n")
        sb.append("apply plugin: 'kotlin-android'\n\n")
        sb.append("android {\n")
        sb.append("    namespace '$pkg'\n")
        sb.append("    compileSdk 34\n\n")
        sb.append("    defaultConfig {\n")
        sb.append("        applicationId \"$pkg\"\n")
        sb.append("        minSdk 23\n")
        sb.append("        targetSdk 34\n")
        sb.append("        versionCode 1\n")
        sb.append("        versionName \"1.0\"\n")
        sb.append("    }\n\n")
        sb.append("    buildTypes {\n")
        sb.append("        release {\n")
        sb.append("            minifyEnabled false\n")
        sb.append("            proguardFiles getDefaultProguardFile('proguard-android-optimize.txt'), 'proguard-rules.pro'\n")
        sb.append("        }\n")
        sb.append("    }\n\n")
        if (compose) {
            sb.append("    buildFeatures { compose true }\n")
            sb.append("    composeOptions { kotlinCompilerExtensionVersion '1.5.8' }\n\n")
        }
        sb.append("    compileOptions {\n")
        sb.append("        sourceCompatibility JavaVersion.VERSION_1_8\n")
        sb.append("        targetCompatibility JavaVersion.VERSION_1_8\n")
        sb.append("    }\n")
        sb.append("    kotlinOptions { jvmTarget = '1.8' }\n")
        sb.append("}\n\n")
        sb.append("dependencies {\n")
        sb.append("    implementation \"org.jetbrains.kotlin:kotlin-stdlib:1.9.22\"\n")
        deps.forEach { sb.append("    ").append(it).append('\n') }
        sb.append("}\n")
        return sb.toString()
    }

    private fun manifest(pkg: String, mainClass: String): String = """
        <?xml version="1.0" encoding="utf-8"?>
        <manifest xmlns:android="http://schemas.android.com/apk/res/android"
            package="$pkg">

            <application
                android:allowBackup="true"
                android:label="@string/app_name"
                android:theme="@style/AppTheme"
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
    """.trimIndent() + "\n"

    private fun styles(usesAppCompat: Boolean): String {
        val parent = if (usesAppCompat) "Theme.AppCompat.Light.NoActionBar"
        else "android:Theme.Material.Light.NoActionBar"
        return """
            <?xml version="1.0" encoding="utf-8"?>
            <resources>
                <style name="AppTheme" parent="$parent" />
            </resources>
        """.trimIndent() + "\n"
    }

    private fun strings(appName: String, code: String): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>\n")
        sb.append("    <string name=\"app_name\">").append(escapeXml(appName.trim().ifBlank { "Generated App" })).append("</string>\n")
        R_STRING.findAll(code).map { it.groupValues[1] }.distinct().forEach { name ->
            sb.append("    <string name=\"").append(name).append("\">")
                .append(escapeXml(name.replace('_', ' '))).append("</string>\n")
        }
        sb.append("</resources>\n")
        return sb.toString()
    }

    private fun colors(code: String): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>\n")
        R_COLOR.findAll(code).map { it.groupValues[1] }.distinct().forEach { name ->
            sb.append("    <color name=\"").append(name).append("\">#FF6200EE</color>\n")
        }
        sb.append("</resources>\n")
        return sb.toString()
    }

    /** 生成一个包含所有 R.id 的 FrameLayout：只为让工程编过，界面细节由用户自己补 */
    private fun layoutStub(idTypes: Map<String, String>): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        sb.append("<FrameLayout xmlns:android=\"http://schemas.android.com/apk/res/android\"\n")
        sb.append("    android:layout_width=\"match_parent\"\n")
        sb.append("    android:layout_height=\"match_parent\">\n")
        if (idTypes.isEmpty()) {
            sb.append("    <TextView\n")
            sb.append("        android:id=\"@+id/placeholder\"\n")
            sb.append("        android:layout_width=\"wrap_content\"\n")
            sb.append("        android:layout_height=\"wrap_content\"\n")
            sb.append("        android:text=\"Generated\" />\n")
        } else {
            idTypes.entries.forEach { (id, type) ->
                val tag = WIDGET_TAGS[type] ?: "View"
                sb.append("    <").append(tag).append('\n')
                sb.append("        android:id=\"@+id/").append(id).append("\"\n")
                sb.append("        android:layout_width=\"wrap_content\"\n")
                sb.append("        android:layout_height=\"wrap_content\" />\n")
            }
        }
        sb.append("</FrameLayout>\n")
        return sb.toString()
    }

    private val DRAWABLE_STUB = """
        <?xml version="1.0" encoding="utf-8"?>
        <shape xmlns:android="http://schemas.android.com/apk/res/android"
            android:shape="rectangle">
            <solid android:color="#FF6200EE" />
        </shape>
    """.trimIndent() + "\n"

    private fun readme(
        appName: String, pkg: String, mainClass: String,
        deps: List<String>, compose: Boolean
    ): String = buildString {
        appendLine("$appName —— 由「AI 编程助手」导出的极简 Android 工程")
        appendLine()
        appendLine("## 怎么用")
        appendLine("1. 把整个文件夹（$appName）拷到手机；")
        appendLine("2. AIDE：Open → 选择该文件夹 → 直接 Build & Run（或 Android Studio：Open 该文件夹，等 Gradle 同步完）；")
        appendLine("3. 主入口：$mainClass，包名 $pkg。")
        appendLine()
        appendLine("## 为什么要导出")
        appendLine("这段代码依赖 androidx / R 资源，手机端侧编译器（只有 android.jar，无 aapt2）编不了，")
        appendLine("所以在这里补成了标准 Gradle 工程，交给 AIDE / Android Studio 编译。")
        appendLine()
        appendLine("## 已经替你补好的东西")
        appendLine("- build.gradle / settings.gradle（Groovy，AGP 7.4.2 + Kotlin 1.9.22）")
        appendLine("- AndroidManifest.xml（已注册 $mainClass 为启动页）")
        appendLine("- res/values/styles.xml、strings.xml，以及代码里引用到的 layout / color / drawable 占位资源")
        appendLine("  （layout 是按 findViewById 的类型反推生成的 FrameLayout，只为编过，界面请自己再调）")
        if (deps.isNotEmpty()) {
            appendLine("- 依赖（按代码推断，不用的没有加）：")
            deps.forEach { appendLine("    $it") }
        }
        if (compose) {
            appendLine()
            appendLine("⚠️ 这份代码用了 Jetpack Compose：AIDE 不支持 Compose，请用 Android Studio 打开编译。")
        }
        appendLine()
        appendLine("## 如果 Gradle 报版本错")
        appendLine("把 build.gradle 里的 AGP 7.4.2 / Kotlin 1.9.22 调低到 AIDE 支持的版本（例如 4.2.2 / 1.5.31），")
        appendLine("或直接用 Android Studio 打开。")
        appendLine("若 AIDE 报「namespace 不支持」：删掉 app/build.gradle 里的 namespace 那一行即可——")
        appendLine("AndroidManifest.xml 里已经写好了 package，老版本 AGP 会从那里取。")
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;")

    /** [v14.6] 供 TermuxProjectBuilder.exportZip 共用的打包工具 */
    fun zipForTest(entries: Map<String, String>): ByteArray = zip(entries)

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
