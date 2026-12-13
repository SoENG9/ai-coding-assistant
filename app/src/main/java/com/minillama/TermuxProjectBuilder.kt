package com.minillama

import java.io.File

/**
 * [v14.6.0] 在 App 私有目录生成一个「Termux 里能直接 gradle assembleDebug」的完整现代 Android 工程。
 *
 * [v14.6] 解除端侧封印后的正解：代码交给 Termux 的完整 Android SDK + Gradle 编译，
 * androidx / aapt2 资源表 / ViewBinding / R 资源全部可用。生成器负责把 AI 输出补成一棵
 * 一次就能编过的标准工程：
 *   - app/build.gradle 用 plugins {} 声明 AGP + Kotlin，基础 androidx 依赖一次给齐，
 *     并按代码真实用法追加 recyclerview / fragment / lifecycle / room / compose 等；
 *   - AndroidManifest 自动识别主类，若代码继承 AppCompatActivity 则挂 AppCompat 主题；
 *   - 开启 viewBinding；代码中引用的 R.layout / R.id / R.string / R.color / R.drawable
 *     自动补占位资源，保证有引用就能解析；
 *   - AI 输出的多个 ```kotlin 代码块按「文件：类名.kt」拆成多个源文件（缺省全部落主类文件）。
 *
 * 纯文件生成（无 Android 依赖），便于单测；[generate] 落盘、[exportZip] 打包，共用 [buildFiles]。
 */
object TermuxProjectBuilder {

    const val PROJECT_DIR_NAME = "ProjectBuild"
    const val APK_RELATIVE = "app/build/outputs/apk/debug/app-debug.apk"
    const val LOG_NAME = "build_log.txt"

    data class Report(
        val dir: File,
        val files: Int,
        val packageName: String,
        val mainClass: String,
        val sourcePath: String
    )

    data class SourceFile(val path: String, val content: String)

    private val PACKAGE_RE = Regex("""(?m)^\s*package\s+([\w.]+)""")
    private val MAIN_CLASS_RE = Regex("""class\s+(\w+)\s*:\s*(?:androidx\.appcompat\.app\.)?(?:AppCompat|Component)?Activity\b""")
    private val FILE_MARKER = Regex("""文件[：:]\s*([\w.]+\.kt)""")
    private val FENCE_RE = Regex("""```kotlin[^\n]*\n([\s\S]*?)```""", RegexOption.IGNORE_CASE)
    private val R_LAYOUT = Regex("""\bR\.layout\.(\w+)""")
    /** ViewBinding 类名 → 布局名：XxxYyyBinding（排除 databinding 包的中间段） */
    private val R_BINDING = Regex("""\b([A-Z]\w*[A-Z]\w*)Binding\b(?=\s*[.(])""")
    /** ViewBinding 类型声明处：lateinit var binding: ActivityMainBinding / var b: XxxBinding */
    private val BINDING_TYPE_DECL = Regex("""\b(?:var|val)\s+\w+\s*:\s*([A-Z]\w*Binding)\b""")

    // [v15.0.24] camelToSnake 每次调用都会 new 两个 Regex，提取为单例常量复用（Regex 线程安全）
    private val CAMEL_LOWER_DIGIT_UPPER = Regex("""([a-z0-9])([A-Z])""")
    private val CAMEL_UPPER_UPPER_LOWER = Regex("""([A-Z])([A-Z][a-z])""")

    /**
     * [v15.0.18] AI 高频类型错误：把 LayoutParams 的 Int 常量直接当成对象赋给 view.layoutParams，
     * 漏掉构造函数 → 报 "Type mismatch: inferred type is Int but LinearLayout.LayoutParams was expected"。
     * 典型错误：view.layoutParams = LinearLayout.LayoutParams.MATCH_PARENT
     * 只匹配「.layoutParams = XxxLayoutParams.CONST 且右边没有构造括号」这一明确形态，保守替换，避免误伤
     * 合法的 val w = ...MATCH_PARENT 或 view.layoutParams = XxxLayoutParams(w, h)。
     */
    // 逐行扫描：`.layoutParams = XxxLayoutParams.CONST`（右边没有 '(' 构造）→ 包成构造函数。
    // 用简单字符串操作，避开正则前瞻在不同引擎的边界差异。
    private val LP_ASSIGN_LINE = Regex("""\.layoutParams\s*=\s*""")
    private val LP_CONST_TAIL = Regex("""^((?:[\w.]+\.)?LayoutParams)\.(MATCH_PARENT|WRAP_CONTENT)$""")

    /** 机械修正 layoutParams 常量误用，返回修正后的代码（无匹配时原样返回） */
    fun fixLayoutParamsTypeMismatch(code: String): String = code.lineSequence().map { line ->
        val m = LP_ASSIGN_LINE.find(line) ?: return@map line
        val rhs = line.substring(m.range.last + 1).trim()
        val tail = LP_CONST_TAIL.find(rhs) ?: return@map line
        val cls = tail.groupValues[1]
        val const = tail.groupValues[2]
        // 宽度用原常量，高度默认 WRAP_CONTENT（安全默认，避免撑满整屏）；
        // 若原常量本身是 WRAP_CONTENT，则宽高都 WRAP_CONTENT。
        line.substring(0, m.range.last + 1) + "$cls($cls.$const, $cls.WRAP_CONTENT)"
    }.joinToString("\n")

    /** 驼峰转下划线：ActivityMain → activity_main */
    fun camelToSnake(name: String): String = name
        .replace(CAMEL_LOWER_DIGIT_UPPER, "$1_$2")
        .replace(CAMEL_UPPER_UPPER_LOWER, "$1_$2")
        .lowercase()
    private val R_STRING = Regex("""\bR\.string\.(\w+)""")
    private val R_COLOR = Regex("""\bR\.color\.(\w+)""")
    private val R_DRAWABLE = Regex("""\bR\.drawable\.(\w+)""")
    private val R_DIMEN = Regex("""\bR\.dimen\.(\w+)""")
    private val R_ID = Regex("""\bR\.id\.(\w+)""")
    private val R_ID_TYPED = Regex("""findViewById\s*<\s*([\w.]+)\s*>\s*\(\s*R\.id\.(\w+)\s*\)""")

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

    /**
     * [v15.0.15] 自动补全缺失 import（Termux 完整 SDK 编译专用，只补不删）。
     *
     * 云端模型高频"用了控件却漏写 import"——真机日志里 AI 写了 ConstraintLayout +
     * topToTop/topToBottom 等，却没 import androidx.constraintlayout.widget.ConstraintLayout，
     * 导致 compileDebugKotlin 报几十个 Unresolved reference。补上 import 后这些连带错误全部消失。
     *
     * 这是确定性机械补全：代码里出现某类名且缺对应 import 就补一行（Kotlin 的 unused import
     * 只是警告、不影响编译，多补无害）。与 KotlinCompileCompat.sanitize 不同——那个会把
     * androidx 降级成 android.app.Activity，绝不能用于 Termux 完整 SDK 链路。
     */
    private val CLASS_IMPORTS = mapOf(
        // android.widget
        "TextView" to "android.widget.TextView", "Button" to "android.widget.Button",
        "EditText" to "android.widget.EditText", "ImageView" to "android.widget.ImageView",
        "ImageButton" to "android.widget.ImageButton", "LinearLayout" to "android.widget.LinearLayout",
        "FrameLayout" to "android.widget.FrameLayout", "RelativeLayout" to "android.widget.RelativeLayout",
        "ScrollView" to "android.widget.ScrollView", "HorizontalScrollView" to "android.widget.HorizontalScrollView",
        "ListView" to "android.widget.ListView", "GridView" to "android.widget.GridView",
        "Spinner" to "android.widget.Spinner", "SeekBar" to "android.widget.SeekBar",
        "Switch" to "android.widget.Switch", "CheckBox" to "android.widget.CheckBox",
        "RadioButton" to "android.widget.RadioButton", "RadioGroup" to "android.widget.RadioGroup",
        "ProgressBar" to "android.widget.ProgressBar", "WebView" to "android.widget.WebView",
        "Toast" to "android.widget.Toast", "AdapterView" to "android.widget.AdapterView",
        // android.view
        "View" to "android.view.View", "ViewGroup" to "android.view.ViewGroup",
        "Gravity" to "android.view.Gravity", "LayoutInflater" to "android.view.LayoutInflater",
        "ContextThemeWrapper" to "android.view.ContextThemeWrapper", "Menu" to "android.view.Menu",
        "MenuItem" to "android.view.MenuItem", "MotionEvent" to "android.view.MotionEvent",
        // android.os / android.content / android.graphics
        "Bundle" to "android.os.Bundle", "Handler" to "android.os.Handler", "Looper" to "android.os.Looper",
        "Intent" to "android.content.Intent", "Context" to "android.content.Context",
        "SharedPreferences" to "android.content.SharedPreferences", "Color" to "android.graphics.Color",
        "Canvas" to "android.graphics.Canvas", "Paint" to "android.graphics.Paint",
        "Bitmap" to "android.graphics.Bitmap", "Typeface" to "android.graphics.Typeface",
        // androidx / material（工程已带这些依赖）
        "AppCompatActivity" to "androidx.appcompat.app.AppCompatActivity",
        "RecyclerView" to "androidx.recyclerview.widget.RecyclerView",
        "ConstraintLayout" to "androidx.constraintlayout.widget.ConstraintLayout",
        "MaterialButton" to "com.google.android.material.button.MaterialButton",
        "FloatingActionButton" to "com.google.android.material.floatingactionbutton.FloatingActionButton",
        "TextInputEditText" to "com.google.android.material.textfield.TextInputEditText",
        "TextInputLayout" to "com.google.android.material.textfield.TextInputLayout",
        "ViewPager2" to "androidx.viewpager2.widget.ViewPager2",
        "TabLayout" to "com.google.android.material.tabs.TabLayout",
        "LinearLayoutManager" to "androidx.recyclerview.widget.LinearLayoutManager",
        // kotlinx
        "CoroutineScope" to "kotlinx.coroutines.CoroutineScope",
        "Dispatchers" to "kotlinx.coroutines.Dispatchers", "launch" to "kotlinx.coroutines.launch",
        "delay" to "kotlinx.coroutines.delay"
    )

    /**
     * 扫描 code，把出现但未 import 的类的 import 插到 package 行之后。只补不删、去重。
     *
     * [v15.0.16] 额外补 ViewBinding 类：AI 用 `ActivityMainBinding.inflate(...)` 却常漏写
     * `import <pkg>.databinding.ActivityMainBinding`，导致 "Unresolved reference: ActivityMainBinding"。
     * Binding 类由 AGP 在 `<pkg>.databinding` 包生成，必须显式 import。
     */
    fun ensureImports(code: String): String {
        if (code.isBlank()) return code
        val existing = code.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("import ") }
            .map { it.removePrefix("import ").removeSuffix(".*").trim() }
            .toSet()
        val toAdd = linkedSetOf<String>()
        CLASS_IMPORTS.forEach { (simple, imp) ->
            val simpleName = imp.substringAfterLast('.')
            if (simpleName !in existing && imp !in existing &&
                Regex("""\b${Regex.escape(simple)}\b""").containsMatchIn(code)
            ) toAdd += imp
        }
        // ViewBinding：找 XxxBinding 类型用法（声明/inflate/bind），补 <pkg>.databinding.XxxBinding
        val pkgName = Regex("""(?m)^\s*package\s+([\w.]+)""").find(code)?.groupValues?.get(1)
        if (pkgName != null) {
            (R_BINDING.findAll(code).map { it.groupValues[1] + "Binding" } +
                BINDING_TYPE_DECL.findAll(code).map { it.groupValues[1] })
                .distinct().forEach { bindingCls ->
                    val imp = "$pkgName.databinding.$bindingCls"
                    if (bindingCls !in existing && imp !in existing) toAdd += imp
                }
        }
        if (toAdd.isEmpty()) return code
        val block = toAdd.joinToString("\n") { "import $it" }
        val pkg = Regex("""(?m)^package\s+[\w.]+[^\n]*$""").find(code)
        return if (pkg != null)
            code.substring(0, pkg.range.last + 1) + "\n\n$block" + code.substring(pkg.range.last + 1)
        else "$block\n\n$code"
    }

    /** 把所有输入源码归一成「包声明 + 代码正文」，包名统一到 pkg */
    fun normalizeCode(raw: String, pkg: String): String {
        var code = KotlinCompileCompat.stripFence(raw).trim()
        code = if (PACKAGE_RE.containsMatchIn(code)) {
            code.replace(Regex("""(?m)^\s*package\s+[\w.]+[^\n]*$"""), "package $pkg")
        } else {
            "package $pkg\n\n$code"
        }
        // [v15.0.18] 机械修正 layoutParams = XxxLayoutParams.MATCH_PARENT（漏构造函数）类型错误
        code = fixLayoutParamsTypeMismatch(code)
        // [v15.0.15] 自动补全缺失 import：AI 高频漏写 ConstraintLayout/RecyclerView 等的 import，
        // 补上后 topToTop 等连带 Unresolved 错误一并消失（真机日志验证）。
        code = ensureImports(code)
        // [v15.0.19] 机械补齐缺失的右花括号：真机报 MainActivity.kt:21:43 Missing '}'，
        // 系 AI 生成代码某个 {（类体/apply/when 等）漏了配对 }。字符串/注释里的括号要跳过，
        // 只在净差 1..16 时在文末补齐，绝不删改任何已有代码。
        code = balanceBraces(code)
        return code.trimEnd() + "\n"
    }

    /**
     * [v15.0.19] 保守补齐缺失的右花括号。
     *
     * 逐字符扫描并跳过：三引号字符串 """..."""、普通字符串 "..."（含转义）、字符字面量 '...'、
     * 行注释 // 与块注释 /* */——这些里面的 { } 不参与配平（尤其字符串模板 "${...}"）。
     * 统计正文 { 与 } 的净差 depth：
     *   - depth 在 1..16：在末尾补 depth 个 }（补全永远不会引入新的语法错误）；
     *   - depth <= 0（已配平或多写 }）或 > 16（病态截断）：原样返回，不删改。
     */
    fun balanceBraces(code: String): String {
        var depth = 0
        var i = 0
        val n = code.length
        while (i < n) {
            val c = code[i]
            val next = if (i + 1 < n) code[i + 1] else '\u0000'
            when {
                // 三引号字符串：跳到结尾的 """ 之后
                c == '"' && next == '"' && i + 2 < n && code[i + 2] == '"' -> {
                    i += 3
                    while (i < n) {
                        if (code[i] == '"' && i + 2 < n && code[i + 1] == '"' && code[i + 2] == '"') { i += 3; break }
                        i++
                    }
                }
                // 行注释
                c == '/' && next == '/' -> { i += 2; while (i < n && code[i] != '\n') i++ }
                // 块注释
                c == '/' && next == '*' -> {
                    i += 2
                    while (i < n && !(code[i] == '*' && i + 1 < n && code[i + 1] == '/')) i++
                    i += 2
                }
                // 普通字符串（含转义）
                c == '"' -> {
                    i++
                    while (i < n) {
                        if (code[i] == '\\') { i += 2; continue }
                        if (code[i] == '"') { i++; break }
                        i++
                    }
                }
                // 字符字面量（含转义）
                c == '\'' -> {
                    i++
                    while (i < n) {
                        if (code[i] == '\\') { i += 2; continue }
                        if (code[i] == '\'') { i++; break }
                        i++
                    }
                }
                c == '{' -> { depth++; i++ }
                c == '}' -> { depth--; i++ }
                else -> i++
            }
        }
        return if (depth in 1..16) code.trimEnd() + "\n" + "}\n".repeat(depth) else code
    }

    /** 识别主类（继承 Activity 的类），无则 MainActivity */
    fun detectMainClass(code: String): String =
        MAIN_CLASS_RE.find(code)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: "MainActivity"

    /** 代码是否使用 AppCompatActivity / AppCompat 主题 */
    fun usesAppCompat(code: String): Boolean =
        code.contains("AppCompatActivity") || code.contains("androidx.appcompat")

    /**
     * 按「文件：Xxx.kt」标记把 AI 输出拆成多个源文件。
     * 没标记时全部落 [mainClass].kt；带标记时主类优先，其余按标记落盘。
     */
    fun splitSources(raw: String, pkg: String, mainClass: String): List<SourceFile> {
        val fences = FENCE_RE.findAll(raw).toList()
        val blocks = if (fences.isEmpty()) listOf(raw to null) else fences.map { m ->
            val before = raw.substring(0, m.range.first)
            val marks = FILE_MARKER.findAll(before).toList()
            val mark = marks.lastOrNull()?.groupValues?.get(1)
            m.groupValues[1] to mark
        }
        val out = linkedMapOf<String, String>()
        blocks.forEach { (body, mark) ->
            val code = normalizeCode(body, pkg)
            val cls = detectMainClass(code)
            val fileName = when {
                mark != null -> mark
                cls == "MainActivity" && out.isEmpty() -> "$mainClass.kt"
                else -> "$cls.kt"
            }
            val key = fileName.substringBeforeLast('.')
            if (out.containsKey(key)) out[key] = out[key] + "\n" + code
            else out[key] = code
        }
        return out.map { (name, code) ->
            SourceFile("app/src/main/java/${pkg.replace('.', '/')}/$name.kt", code)
        }
    }

    /** 生成完整工程文件表（路径 → 内容），generate 与 exportZip 共用 */
    fun buildFiles(rawCode: String, appName: String): Map<String, String> {
        // 若输入本身是完整源码（非多块围栏），先规整成一个 kotlin 围栏，splitSources 走单文件分支
        val pkg = AideProjectExporter.detectPackage(KotlinCompileCompat.stripFence(rawCode), "com.example.termuxbuild")
        val mainClass = detectMainClass(KotlinCompileCompat.stripFence(rawCode))
        val safeLabel = appName.trim().ifBlank { "Generated App" }
            .replace(Regex("""[^\w\u4e00-\u9fa5 -]"""), "_").take(30)
        val allCode = FENCE_RE.findAll(rawCode).toList().joinToString("\n") { it.groupValues[1] }
            .ifBlank { KotlinCompileCompat.stripFence(rawCode) }
        val sources = splitSources(rawCode, pkg, mainClass)

        val files = linkedMapOf<String, String>()
        files["settings.gradle"] = settings(safeLabel)
        files["build.gradle"] = ROOT_GRADLE
        files["gradle.properties"] = GRADLE_PROPERTIES
        files["local.properties"] = "sdk.dir=${TermuxManager.TERMUX_HOME}/android-sdk\n"
        files["gradlew"] = TermuxScripts.gradlewShim()
        files["app/build.gradle"] = appGradle(pkg, allCode)
        files["app/proguard-rules.pro"] = "# 默认不混淆\n"
        files["app/src/main/AndroidManifest.xml"] = sanitizeXml(
            manifest(mainClass, usesAppCompat(allCode)),
            manifestMinimal(mainClass)
        )
        files["app/src/main/res/values/strings.xml"] = strings(safeLabel, allCode)
        files["app/src/main/res/values/styles.xml"] = styles(usesAppCompat(allCode))
        sources.forEach { files[it.path] = it.content }

        // R 资源桩：有引用就补，保证 aapt2 能解析
        val idTypes = idTypes(allCode)
        R_LAYOUT.findAll(allCode).map { it.groupValues[1] }.distinct().forEach { name ->
            files["app/src/main/res/layout/$name.xml"] = layoutStub(idTypes)
        }
        // [v14.6] ViewBinding：代码用 XxxBinding.inflate 但没写 R.layout.xxx 时，
        // 由 Binding 类名反推布局文件（ActivityMainBinding → activity_main.xml），
        // 否则 aapt2 生成不出 Binding 类，ViewBinding 代码必编译失败。
        R_BINDING.findAll(allCode).map { it.groupValues[1] }.distinct()
            .map { camelToSnake(it) }
            .filter { it.isNotBlank() }
            .forEach { name -> files.putIfAbsent("app/src/main/res/layout/$name.xml", layoutStub(idTypes)) }
        R_DRAWABLE.findAll(allCode).map { it.groupValues[1] }.distinct().forEach { name ->
            files["app/src/main/res/drawable/$name.xml"] = DRAWABLE_STUB
        }
        if (R_COLOR.containsMatchIn(allCode)) files["app/src/main/res/values/colors.xml"] = colors(allCode)
        if (R_DIMEN.containsMatchIn(allCode)) files["app/src/main/res/values/dimens.xml"] = dimens(allCode)
        files["README.txt"] = readme(pkg, mainClass, files.size)
        return files
    }

    fun generate(root: File, kotlinCode: String, appName: String): Report {
        val files = buildFiles(kotlinCode, appName)
        val pkg = AideProjectExporter.detectPackage(KotlinCompileCompat.stripFence(kotlinCode), "com.example.termuxbuild")
        val mainClass = detectMainClass(KotlinCompileCompat.stripFence(kotlinCode))
        val srcPath = "app/src/main/java/${pkg.replace('.', '/')}/$mainClass.kt"

        root.mkdirs()
        files.forEach { (path, content) ->
            val f = File(root, path)
            f.parentFile?.mkdirs()
            f.writeText(content)
        }
        File(root, "gradlew").setExecutable(true)
        return Report(root, files.size, pkg, mainClass, srcPath)
    }

    // [v15.0.24] DateTimeFormatter 不可变且线程安全，替代每次 new 的非线程安全 SimpleDateFormat
    private val ZIP_TS_FORMATTER = java.time.format.DateTimeFormatter.ofPattern(
        "MMdd_HHmmss", java.util.Locale.getDefault()
    )

    /** 把完整现代工程打包成 ZIP（顶层套一层工程目录），供【导出 ZIP】按钮保存 */
    fun exportZip(kotlinCode: String, appName: String): Pair<ByteArray, String> {
        val files = buildFiles(kotlinCode, appName)
        val safeName = appName.trim().ifBlank { "GeneratedApp" }
            .replace(Regex("""[^\w\u4e00-\u9fa5-]"""), "_").take(24)
        val zipped = linkedMapOf<String, String>()
        files.forEach { (path, content) -> zipped["$safeName/$path"] = content }
        val bytes = AideProjectExporter.zipForTest(zipped)
        // [v15.0.24] 复用线程安全的 DateTimeFormatter，输出格式与 SimpleDateFormat 一致
        val ts = java.time.LocalDateTime.now().format(ZIP_TS_FORMATTER)
        return bytes to "AndroidProject_${safeName}_$ts.zip"
    }

    private fun settings(projectName: String): String = """
        pluginManagement {
            repositories {
                google()
                mavenCentral()
                gradlePluginPortal()
            }
        }
        dependencyResolutionManagement {
            repositories {
                google()
                mavenCentral()
            }
        }
        rootProject.name = "$projectName"
        include ':app'
    """.trimIndent() + "\n"

    private val ROOT_GRADLE = """
        plugins {
            id 'com.android.application' version '8.1.4' apply false
            id 'org.jetbrains.kotlin.android' version '1.9.22' apply false
        }
    """.trimIndent() + "\n"

    private val GRADLE_PROPERTIES = """
        org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
        org.gradle.daemon=true
        android.useAndroidX=true
    """.trimIndent() + "\n"

    /** 模块级：plugins {} + 基础 androidx 依赖，按代码用法追加，开启 viewBinding */
    fun appGradle(pkg: String, code: String): String {
        val deps = mutableListOf(
            "implementation 'androidx.core:core-ktx:1.12.0'",
            "implementation 'androidx.appcompat:appcompat:1.6.1'",
            "implementation 'com.google.android.material:material:1.11.0'",
            "implementation 'androidx.constraintlayout:constraintlayout:2.1.4'"
        )
        if (code.contains("RecyclerView") || code.contains("androidx.recyclerview")) {
            deps += "implementation 'androidx.recyclerview:recyclerview:1.3.2'"
        }
        if (code.contains("Fragment") || code.contains("androidx.fragment")) {
            deps += "implementation 'androidx.fragment:fragment-ktx:1.6.2'"
        }
        if (code.contains("androidx.lifecycle") || code.contains("ViewModel")) {
            deps += "implementation 'androidx.lifecycle:lifecycle-runtime-ktx:2.7.0'"
        }
        if (code.contains("ViewPager2") || code.contains("androidx.viewpager2")) {
            deps += "implementation 'androidx.viewpager2:viewpager2:1.1.0'"
        }
        if (code.contains("androidx.room") || code.contains("@Entity")) {
            deps += "implementation 'androidx.room:room-ktx:2.6.1'"
        }
        if (code.contains("kotlinx.coroutines")) {
            deps += "implementation 'org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3'"
        }
        val compose = code.contains("@Composable") || code.contains("androidx.compose") || code.contains("setContent {")
        if (compose) {
            deps += "implementation platform('androidx.compose:compose-bom:2024.02.00')"
            deps += "implementation 'androidx.compose.ui:ui'"
            deps += "implementation 'androidx.compose.material3:material3'"
            deps += "implementation 'androidx.activity:activity-compose:1.8.2'"
        }
        val features = buildString {
            append("        viewBinding true\n")
            if (compose) append("        compose true\n")
        }
        val composeOptions = if (compose)
            "\n        composeOptions { kotlinCompilerExtensionVersion '1.5.8' }\n"
        else ""
        val depsBlock = deps.joinToString("\n") { "            $it" }
        return """
            plugins {
                id 'com.android.application'
                id 'org.jetbrains.kotlin.android'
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

                buildFeatures {
            $features        }
            $composeOptions
                compileOptions {
                    sourceCompatibility JavaVersion.VERSION_17
                    targetCompatibility JavaVersion.VERSION_17
                }
                kotlinOptions { jvmTarget = '17' }
            }

            dependencies {
            $depsBlock
            }
        """.trimIndent() + "\n"
    }

    /**
     * Manifest：识别主类，AppCompat 代码挂 AppCompat 主题。
     *
     * [v15.0.8] 真机 AGP 8.1.4 的 ManifestMerger2 报 `Error parsing .../AndroidManifest.xml`。
     * 复现校验后模板结构本身合法，剩下的变量只有「非 ASCII 内容」与「文件头字节」：
     *  - 原实现插入了含中文的 <!-- --> 注释，真机 locale/编码不一致时解析器会把它当成
     *    prolog 里的非法内容（Content is not allowed in prolog）；
     *  - 任何 BOM / CR / 控制字符都会让 SAX 直接失败。
     * 因此这里改为**纯 ASCII 手写拼接**：无注释、无插值缩进、统一 LF、结尾单个换行，
     * 保证任何编码环境下都能被 XML 解析器读进来。主题仍由 styles.xml 按 appCompat 决定。
     */
    fun manifest(mainClass: String, appCompat: Boolean): String {
        @Suppress("UNUSED_EXPRESSION") appCompat // 保留签名：主题选择在 styles.xml
        val cls = mainClass.trim().ifBlank { "MainActivity" }
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n")
            append("    <application\n")
            append("        android:allowBackup=\"true\"\n")
            append("        android:label=\"@string/app_name\"\n")
            append("        android:theme=\"@style/AppTheme\"\n")
            append("        android:supportsRtl=\"true\">\n")
            append("        <activity\n")
            append("            android:name=\".$cls\"\n")
            append("            android:exported=\"true\">\n")
            append("            <intent-filter>\n")
            append("                <action android:name=\"android.intent.action.MAIN\" />\n")
            append("                <category android:name=\"android.intent.category.LAUNCHER\" />\n")
            append("            </intent-filter>\n")
            append("        </activity>\n")
            append("    </application>\n")
            append("</manifest>\n")
        }
    }

    /** 兜底最简 Manifest：自检失败或 Termux 侧自愈时使用，功能等价（入口 Activity + LAUNCHER） */
    fun manifestMinimal(mainClass: String): String {
        val cls = mainClass.trim().ifBlank { "MainActivity" }
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\">\n" +
            "    <application android:allowBackup=\"true\" android:label=\"@string/app_name\" android:theme=\"@style/AppTheme\">\n" +
            "        <activity android:name=\".$cls\" android:exported=\"true\">\n" +
            "            <intent-filter>\n" +
            "                <action android:name=\"android.intent.action.MAIN\" />\n" +
            "                <category android:name=\"android.intent.category.LAUNCHER\" />\n" +
            "            </intent-filter>\n" +
            "        </activity>\n" +
            "    </application>\n" +
            "</manifest>\n"
    }

    /**
     * [v15.0.8] 落盘前自检：去掉 BOM / CR / 非法控制字符，再用 JDK 的 XML 解析器验证一次。
     * 验证失败时回退到 [manifestMinimal]，保证交给 Gradle 的文件永远不会是坏的。
     */
    fun sanitizeXml(xml: String, fallback: String): String {
        var s = xml
        if (s.startsWith("\uFEFF")) s = s.removePrefix("\uFEFF")
        s = s.replace("\r\n", "\n").replace('\r', '\n')
        s = s.filter { ch -> ch == '\n' || ch == '\t' || ch.code >= 0x20 }
        // 去掉声明前的空白/杂字节（prolog 只允许空白，但有的解析器更严格）
        s = s.trimStart('\n', ' ')
        return if (isWellFormedXml(s)) s else fallback
    }

    /** 用 JVM 自带 DOM 解析器验一遍（Android 与单测 JVM 都可用），异常即视为非法 */
    fun isWellFormedXml(xml: String): Boolean = try {
        val f = javax.xml.parsers.DocumentBuilderFactory.newInstance()
        runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        f.isNamespaceAware = true
        val builder = f.newDocumentBuilder()
        // 静音默认 ErrorHandler，避免解析失败时往 stderr 刷一屏；错误仍以异常形式抛出
        builder.setErrorHandler(object : org.xml.sax.helpers.DefaultHandler() {
            override fun warning(e: org.xml.sax.SAXParseException) = Unit
        })
        builder.parse(xml.byteInputStream(Charsets.UTF_8))
        true
    } catch (e: Throwable) {
        false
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

    private fun styles(appCompat: Boolean): String {
        val parent = if (appCompat) "Theme.AppCompat.Light.NoActionBar"
        else "android:Theme.Material.Light.NoActionBar"
        return """
            <?xml version="1.0" encoding="utf-8"?>
            <resources>
                <style name="AppTheme" parent="$parent" />
            </resources>
        """.trimIndent() + "\n"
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

    private fun dimens(code: String): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>\n")
        R_DIMEN.findAll(code).map { it.groupValues[1] }.distinct().forEach { name ->
            sb.append("    <dimen name=\"").append(name).append("\">16dp</dimen>\n")
        }
        sb.append("</resources>\n")
        return sb.toString()
    }

    fun idTypes(code: String): Map<String, String> {
        val map = linkedMapOf<String, String>()
        R_ID_TYPED.findAll(code).forEach { m ->
            map[m.groupValues[2]] = m.groupValues[1].substringAfterLast('.')
        }
        R_ID.findAll(code).forEach { m -> map.putIfAbsent(m.groupValues[1], "View") }
        // [v14.6] ViewBinding 直接用 binding.xxx：xxx 就是布局里的 android:id，必须补进桩，
        // 否则 binding.textView 在生成的 Binding 类里不存在，编译失败。
        BINDING_MEMBER.findAll(code).forEach { m ->
            val id = m.groupValues[1]
            if (id != "root") map.putIfAbsent(id, guessWidgetType(id, code))
        }
        return map
    }

    /**
     * binding.xxx 的成员引用。
     * [v15.0.16] 修正：AI 的标准 ViewBinding 写法是小写变量 `binding.saveButton`，
     * 旧正则 `\w+Binding\.` 只匹配 `ActivityMainBinding.saveButton`，匹配不到小写 binding，
     * 导致 saveButton 等 id 没进布局桩 → Binding 类里无该字段 → 一堆 Unresolved/Variable expected。
     * 现在同时识别 `binding.` / `mBinding.` / `viewBinding.` 等常见变量名与 `XxxBinding.` 类名。
     */
    private val BINDING_MEMBER = Regex("""\b(?:binding|[\w]*[Bb]inding|[\w]+Binding)\.(\w+)""")

    /** 按变量名猜控件类型，猜不出用 View（能编过即可） */
    private fun guessWidgetType(id: String, code: String): String {
        val lower = id.lowercase()
        // 若代码里出现 val xxx: TextView = findViewById 之类，优先已推断结果由调用方 putIfAbsent 保护
        return when {
            lower.contains("recycler") || lower == "list" -> "RecyclerView"
            lower.contains("edit") || lower.contains("input") || lower.contains("textfield") -> "EditText"
            lower.contains("img") || lower.contains("image") || lower.contains("icon") -> "ImageView"
            lower.contains("btn") || lower.contains("button") || lower.contains("submit") -> "Button"
            lower.contains("check") -> "CheckBox"
            lower.contains("switch") -> "Switch"
            lower.contains("progress") || lower.contains("bar") -> "ProgressBar"
            lower.contains("text") || lower.contains("label") || lower.contains("title") -> "TextView"
            else -> "View"
        }
    }

    private fun layoutStub(idTypes: Map<String, String>): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        sb.append("<FrameLayout xmlns:android=\"http://schemas.android.com/apk/res/android\"\n")
        sb.append("    xmlns:app=\"http://schemas.android.com/apk/res-auto\"\n")
        sb.append("    android:layout_width=\"match_parent\"\n")
        sb.append("    android:layout_height=\"match_parent\">\n")
        if (idTypes.isEmpty()) {
            sb.append("    <TextView\n        android:id=\"@+id/placeholder\"\n")
            sb.append("        android:layout_width=\"wrap_content\"\n        android:layout_height=\"wrap_content\"\n")
            sb.append("        android:text=\"Generated\" />\n")
        } else {
            idTypes.entries.forEach { (id, type) ->
                val tag = WIDGET_TAGS[type] ?: "View"
                sb.append("    <").append(tag).append("\n        android:id=\"@+id/").append(id).append("\"\n")
                sb.append("        android:layout_width=\"wrap_content\"\n        android:layout_height=\"wrap_content\" />\n")
            }
        }
        sb.append("</FrameLayout>\n")
        return sb.toString()
    }

    private val DRAWABLE_STUB = """
        <?xml version="1.0" encoding="utf-8"?>
        <shape xmlns:android="http://schemas.android.com/apk/res/android" android:shape="rectangle">
            <solid android:color="#FF6200EE" />
        </shape>
    """.trimIndent() + "\n"

    private fun readme(pkg: String, mainClass: String, count: Int): String = """
        由「AI 编程助手」生成 —— Termux 完整现代 Android 工程
        ================================================================
        包名：$pkg
        入口：$mainClass
        文件数：$count

        工程配置：plugins {} 声明 AGP 8.1.4 + Kotlin 1.9.22；compileSdk 34；
        基础 androidx 依赖（core-ktx / appcompat / material / constraintlayout）+ 按代码追加；
        已开启 viewBinding，代码引用的 R 资源自动补桩。

        编译方式（二选一）：
        1. App 内点「一键编译 APK」，脚本后台执行 gradle assembleDebug；
        2. Termux 里手动：
             cd /sdcard/Android/data/<本App包名>/files/ProjectBuild
             export ANDROID_HOME=${'$'}HOME/android-sdk
             ./gradlew assembleDebug

        产物：app/build/outputs/apk/debug/app-debug.apk
        日志：本目录 build_log.txt
        注意：./gradlew 是转发脚本（exec gradle "$@"），依赖 pkg install gradle。
    """.trimIndent() + "\n"

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;")
}
