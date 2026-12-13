package com.minillama

import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * [v9.0] 把对话里生成的代码导出成「可直接用 Android Studio 打开编译」的完整项目 ZIP。
 *
 * 分步模式下每一步输出的是「当前完整快照」（审查器要求完整类），因此同一类会多次出现；
 * 导出时按类名取最后一个（最完整的）代码块，并做 import 去重、package 归一化。
 *
 * 非 Android 模式（Web / 聊天）走通用兜底：把代码块按语言存成散文件。
 */
object ProjectExporter {

    /** 包名固定，避免模型输出里的随机 package 导致 R / BuildConfig 引用错乱 */
    private const val PACKAGE = "com.example.generated"
    private const val MAIN_ACTIVITY = "MainActivity"

    data class ExportResult(val bytes: ByteArray, val fileName: String, val fileCount: Int)

    /** 从所有助手消息收集代码块，构建项目 ZIP */
    fun export(messages: List<Message>, isAndroid: Boolean): ExportResult {
        val blocks = messages.filter { !it.isUser && !it.isError }
            .flatMap { CodeBlockParser.parse(it.content) }
        if (blocks.isEmpty()) throw IllegalArgumentException("没有可导出的代码块")

        val entries = if (isAndroid) buildAndroidProject(blocks) else buildGenericProject(blocks)
        val bytes = zip(entries)
        val ts = java.text.SimpleDateFormat("MMdd_HHmmss", Locale.getDefault()).format(java.util.Date())
        val prefix = if (isAndroid) "AndroidProject" else "GeneratedCode"
        return ExportResult(bytes, "${prefix}_$ts.zip", entries.size)
    }

    /** 构建 Android 项目条目：按类名取每类最后一个完整块 */
    private fun buildAndroidProject(blocks: List<CodeBlock>): LinkedHashMap<String, String> {
        val kotlinBlocks = blocks.filter {
            it.language.lowercase(Locale.ROOT) in setOf("kotlin", "kt")
        }
        val xmlBlocks = blocks.filter { it.language.lowercase(Locale.ROOT) == "xml" }

        // 按类别归集：每个类别保留最后一个（最完整）的代码块
        val byCategory = linkedMapOf<String, String>()
        for (b in kotlinBlocks) {
            val code = b.code
            val category = when {
                Regex("""class\s+MainActivity\b""").containsMatchIn(code) -> "MainActivity"
                Regex("""\bclass\s+\w+\s*:\s*SurfaceView\b""").containsMatchIn(code)
                        || Regex("""\bclass\s+GameView\b""").containsMatchIn(code) -> "GameView"
                Regex("""class\s+\w+\s*:\s*(AppCompat)?Activity\b""").containsMatchIn(code) -> "MainActivity"
                else -> "Models"
            }
            // 后出现的覆盖先出现的（越往后越完整）
            byCategory[category] = code
        }

        val files = linkedMapOf<String, String>()
        val srcDir = "app/src/main/java/${PACKAGE.replace('.', '/')}/"

        // 主 Activity：必须有，缺失时给一个挂载 GameView 的最小实现
        val mainSrc = byCategory["MainActivity"]
        files[srcDir + "$MAIN_ACTIVITY.kt"] = normalizeKotlin(
            mainSrc ?: DEFAULT_MAIN_ACTIVITY
        )

        // 自定义 View（GameView / 其他 SurfaceView 类）
        byCategory["GameView"]?.let {
            files[srcDir + "GameView.kt"] = normalizeKotlin(it)
        }

        // 数据类 / 枚举 / 其他零散声明（去掉与上面文件重复的类）
        byCategory["Models"]?.let { models ->
            val cleaned = stripDuplicateClasses(models, byCategory)
            if (cleaned.isNotBlank()) files[srcDir + "Models.kt"] = normalizeKotlin(cleaned)
        }

        // 用户显式给出的 XML 布局 / 资源
        xmlBlocks.forEachIndexed { idx, b ->
            val name = Regex("""文件[：:]\s*(\S+\.xml)""").find(b.code)?.groupValues?.get(1)
                ?: "generated_$idx.xml"
            files["app/src/main/res/layout/${name.substringAfterLast('/')}"] = b.code.trim()
        }

        // ---- 自包含项目骨架（硬编码依赖版本，不依赖 version catalog）----
        files["settings.gradle.kts"] = SETTINGS_GRADLE
        files["build.gradle.kts"] = ROOT_GRADLE
        files["gradle.properties"] = GRADLE_PROPERTIES
        files["gradle/wrapper/gradle-wrapper.properties"] = GRADLE_WRAPPER
        files["app/build.gradle.kts"] = APP_GRADLE
        files["app/proguard-rules.pro"] = "# 导出项目默认不混淆\n"
        files["app/src/main/AndroidManifest.xml"] = manifestFor(files)
        files["README-如何编译.md"] = README_BUILD
        files[".gitignore"] = GITIGNORE
        return files
    }

    /** 非 Android 模式：按语言存成散文件 */
    private fun buildGenericProject(blocks: List<CodeBlock>): LinkedHashMap<String, String> {
        val files = linkedMapOf<String, String>()
        blocks.forEachIndexed { idx, b ->
            val ext = CodeBlockParser.extension(b.language)
            files["generated_${idx + 1}.$ext"] = b.code.trim() + "\n"
        }
        files["README.txt"] = "本文件由AI 编程助手导出。\n代码按生成顺序编号，请按需要重命名。\n"
        return files
    }

    /** 归一化 Kotlin：统一 package、import 去重排序、去掉"文件："头注释 */
    private fun normalizeKotlin(code: String): String {
        var body = code.trim()
        // 去掉模型习惯写的「文件：Xxx.kt」「// 文件：Xxx.kt」头行
        body = body.lines().filterNot {
            it.trim().let { t -> t.startsWith("文件：") || t.startsWith("文件:") ||
                    t.startsWith("// 文件") || t.startsWith("//文件") }
        }.joinToString("\n")

        // 收集 import（去重）
        val imports = body.lines().map { it.trim() }
            .filter { it.startsWith("import ") }
            .distinct()
            .sorted()

        // 去掉原 package / import 行，保留其余代码
        val rest = body.lines().filterNot {
            val t = it.trim()
            t.startsWith("package ") || t.startsWith("import ")
        }.joinToString("\n").trim().trimEnd()

        return buildString {
            append("package $PACKAGE\n\n")
            if (imports.isNotEmpty()) {
                imports.forEach { append(it).append('\n') }
                append('\n')
            }
            append(rest).append('\n')
        }
    }

    /** Models.kt 里若重复定义了 MainActivity/GameView 等，去掉整块，避免重复类 */
    private fun stripDuplicateClasses(models: String, byCategory: Map<String, String>): String {
        var out = models
        val names = mutableListOf<String>()
        if (byCategory.containsKey("MainActivity")) names += "MainActivity"
        if (byCategory.containsKey("GameView")) names += "GameView"
        for (name in names) {
            out = removeTopLevelClass(out, name)
        }
        return out
    }

    /** 简单删除一个顶层 class 声明（括号配平，含其前置 data/enum 保留） */
    private fun removeTopLevelClass(code: String, className: String): String {
        val m = Regex("""(?m)^\s*(?:private\s+)?(?:open\s+)?class\s+$className\b[^ \{]*\{""").find(code)
            ?: return code
        var depth = 0
        var end = -1
        for (i in m.range.last until code.length) {
            when (code[i]) {
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) { end = i; break } }
            }
        }
        if (end < 0) return code
        // 连带删除紧邻 class 前的注释行
        var start = m.range.first
        val before = code.substring(0, start).trimEnd()
        if (before.endsWith("*/")) {
            val idx = before.lastIndexOf("/*")
            if (idx >= 0) start = idx
        } else {
            val lastLine = before.substringAfterLast('\n', "").trimStart()
            if (lastLine.startsWith("//")) start = before.length - before.substringAfterLast('\n', "").length
        }
        return code.substring(0, start) + code.substring(end + 1)
    }

    private fun manifestFor(files: Map<String, String>): String {
        val hasMain = files.keys.any { it.endsWith("$MAIN_ACTIVITY.kt") }
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n")
            append("    <uses-permission android:name=\"android.permission.INTERNET\" />\n")
            append("    <application\n")
            append("        android:allowBackup=\"true\"\n")
            append("        android:label=\"Generated App\"\n")
            append("        android:theme=\"@android:style/Theme.Material.Light.NoActionBar\"\n")
            append("        android:supportsRtl=\"true\">\n")
            if (hasMain) {
                append("        <activity android:name=\".$MAIN_ACTIVITY\" android:exported=\"true\">\n")
                append("            <intent-filter>\n")
                append("                <action android:name=\"android.intent.action.MAIN\" />\n")
                append("                <category android:name=\"android.intent.category.LAUNCHER\" />\n")
                append("            </intent-filter>\n")
                append("        </activity>\n")
            }
            append("    </application>\n")
            append("</manifest>\n")
        }
    }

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

    // ---- 项目骨架模板（硬编码稳定版本，自包含，可直接用 Android Studio 打开）----

    private val SETTINGS_GRADLE = """
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    // PREFER_SETTINGS 比 FAIL_ON_PROJECT_REPOS 更宽容：兼容用户本机 gradle init.gradle
    // 注入仓库的场景（公司代理 / 自定义镜像），避免仓库冲突导致同步失败。
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "GeneratedApp"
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

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
}
""".trimIndent()

    private val GRADLE_PROPERTIES = """
org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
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

    private val GITIGNORE = """
*.iml
.gradle/
/local.properties
/.idea/
/build/
/app/build/
""".trimIndent()

    private val README_BUILD = """
# 如何编译成 APK

本 ZIP 由「AI 编程助手」导出，是一个完整的 Android 项目。

## 方法一：Android Studio（推荐）
1. 解压本 ZIP 到任意目录。
2. 打开 Android Studio → File → Open → 选择解压后的目录。
3. 等待 Gradle 同步完成（首次需联网下载依赖）。
4. 手机开启「开发者选项 → USB 调试」，连接电脑。
5. 点击顶部 ▶ Run，即可编译并安装到手机；APK 位于 app/build/outputs/apk/。

## 方法二：命令行
在项目根目录执行（需本机装有 Android SDK）：
    ./gradlew assembleDebug
生成的 APK 在 app/build/outputs/apk/debug/。

## 说明
- 代码由 AI 生成，导出前请通读检查；若提示缺少类/方法，可能是分步生成未全部完成。
- package 统一为 com.example.generated，如需改包名请同步修改 AndroidManifest.xml 需引用的类路径。
""".trimIndent()

    private val DEFAULT_MAIN_ACTIVITY = """
import android.app.Activity
import android.os.Bundle

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }
}
""".trimIndent()
}
