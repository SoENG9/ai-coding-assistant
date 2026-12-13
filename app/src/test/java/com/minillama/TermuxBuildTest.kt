package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** [v14.5.0] Termux 脚本与工程生成的单测（纯 JVM，不依赖 Android） */
class TermuxBuildTest {

    private val code = """
        package com.example.notes

        import android.app.Activity
        import android.os.Bundle
        import android.widget.TextView

        class MainActivity : Activity() {
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                setContentView(TextView(this).apply { text = "hi" })
            }
        }
    """.trimIndent()

    private fun tempDir(): File = Files.createTempDirectory("termux-build-test").toFile()

    @Test
    fun setupScriptHasAllRequiredSteps() {
        val s = TermuxScripts.setup("com.example.test")
        assertTrue(s.startsWith("#!/data/data/com.termux/files/usr/bin/bash"))
        // v15.0.1：去掉会卡住的 termux-setup-storage（权限改由 Intent 探测验证）
        assertFalse(s.contains("termux-setup-storage"))
        assertTrue(s.contains("mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main"))
        assertTrue(s.contains("pkg update -y && pkg upgrade -y"))
        assertTrue(s.contains("pkg install openjdk-17 gradle wget unzip aapt2 -y"))
        // [v15.0.11] arm64 aapt2 覆盖：初始化阶段就写全局 gradle.properties
        assertTrue("初始化必须写 aapt2FromMavenOverride", s.contains("android.aapt2FromMavenOverride=\$PREFIX/bin/aapt2"))
        assertTrue(s.contains("commandlinetools-linux-11076708_latest.zip"))
        assertTrue(s.contains("sdkmanager --licenses"))
        assertTrue(s.contains("\"platforms;android-34\" \"build-tools;34.0.0\""))
        assertTrue(s.contains("export ANDROID_HOME=\$HOME/android-sdk"))
        assertTrue(s.contains("cmdline-tools/latest/bin"))
    }

    /** [v15.0.17] 编译成功但 APK 回传卡住：独立超时必须生效，且远小于全局 12 分钟 */
    @Test
    fun apkReturnTimeoutIsBoundedAndTestable() {
        assertTrue("超时必须大于 0", BuildErrorParser.APK_RETURN_WAIT_MS > 0)
        assertTrue("回传超时必须远小于全局 12 分钟", BuildErrorParser.APK_RETURN_WAIT_MS < 720_000L)
        assertFalse("刚编译时不应判超时", BuildErrorParser.apkReturnTimedOut(15_000L))
        assertFalse("90 秒内仍应等待", BuildErrorParser.apkReturnTimedOut(89_999L))
        assertTrue("到 90 秒应判超时给指引", BuildErrorParser.apkReturnTimedOut(90_000L))
        assertTrue("超过后仍判超时", BuildErrorParser.apkReturnTimedOut(207_000L))
    }

    @Test
    fun buildScriptCdsIntoProjectAndLogs() {
        val s = TermuxScripts.buildApk("com.minillama.aichat")
        assertTrue(s.startsWith("#!/data/data/com.termux/files/usr/bin/bash"))
        // v15.0.5：公共目录中转，彻底不碰 Android/data
        assertTrue(s.contains("PUB=\"/sdcard/Download/MiniLlamaBuild\""))
        assertFalse(s.contains("/sdcard/Android/data"))
        assertTrue(s.contains("unzip -o \"\$PUB/project.zip\""))
        assertTrue(s.contains("export ANDROID_HOME=\$HOME/android-sdk"))
        assertTrue(s.contains("bash ./gradlew assembleDebug"))
        // [v15.0.11] 编译期自愈：旧环境没跑过新初始化时，自动补装 arm64 aapt2 + 写覆盖配置
        assertTrue("编译脚本必须在 gradle 前检查 arm64 aapt2", s.contains("AAPT2=\"\$PREFIX/bin/aapt2\""))
        assertTrue("必须自动补装 aapt2", s.contains("pkg install -y aapt2"))
        assertTrue("必须写 aapt2FromMavenOverride", s.contains("android.aapt2FromMavenOverride=\$AAPT2"))
        assertTrue(s.contains("BUILD_EXIT="))
        // 日志与 APK 回传公共目录
        // [v15.0.29] 改为写新文件再原子 mv（避免 MediaStore 缓存占位读回空），并保留媒体扫描
        assertTrue(s.contains("app-debug.new.apk"))
        assertTrue("必须 mv 到最终 APK 名", s.contains("mv -f \"\$PUB/app-debug.new.apk\" \"\$PUB/app-debug.apk\""))
        assertTrue(s.contains("app-debug.apk"))
        // 内联版：去掉 shebang，供 bash -c 直接执行
        val inline = TermuxScripts.buildApkInline("com.minillama.aichat")
        assertFalse(inline.startsWith("#!"))
        assertTrue(inline.contains("unzip -o"))
    }

    @Test
    fun buildScriptSelfHealsCorruptedGradleCache() {
        val s = TermuxScripts.buildApk("com.minillama.aichat")
        // [v15.0.28] 缓存损坏特征：与真机日志 outputFiles.bin / values.xml / No package ID 7f 对齐
        assertTrue("必须检测 outputFiles.bin 损坏", s.contains("outputFiles[.]bin"))
        assertTrue("必须检测 CorruptedCacheException", s.contains("CorruptedCacheException"))
        assertTrue("必须检测 values.xml 丢失", s.contains("values[.]xml \\(No such file or directory\\)"))
        assertTrue("必须检测 No package ID 7f", s.contains("No package ID 7f found"))
        // 自愈动作：停守护进程 → 清项目缓存/daemon → 全新进程 + 强制刷新重编
        assertTrue("必须停掉守护进程", s.contains("gradlew --stop"))
        assertTrue("必须清项目 .gradle 缓存", s.contains("rm -rf \"\$WORK/.gradle\""))
        assertTrue("必须清 app/build 中间产物", s.contains("\$WORK/app/build"))
        assertTrue("必须清 daemon 状态", s.contains("rm -rf \"\$HOME/.gradle/daemon\""))
        assertTrue("必须用 --no-daemon 重编", s.contains("--no-daemon --refresh-dependencies assembleDebug"))
        assertTrue("修复失败要写标记", s.contains("CACHE_REPAIR_FAILED=1"))
        // 标记须写在最终 BUILD_EXIT 之前，保证 App 轮询时能读到
        assertTrue(s.indexOf("CACHE_REPAIR_FAILED=1") < s.indexOf("echo \"BUILD_EXIT=\$EXIT\""))
    }

    @Test
    fun cacheCorruptionDetectionMatchesRealLog() {
        val realLog = """
            org.gradle.api.UncheckedIOException: Could not add entry '.../app/build/generated/res/pngs' to cache outputFiles.bin
            Resource compilation failed (.../mergeDebugResources/merged.dir/values/values.xml (No such file or directory). Cause: null).
            E aapt2 : No package ID 7f found for resource ID 0x7f03034c.
        """.trimIndent()
        assertTrue(BuildErrorParser.isCacheCorruption(realLog))
        assertFalse(BuildErrorParser.isCacheCorruption("e: Unresolved reference: foo"))
        assertFalse(BuildErrorParser.isCacheCorruption(""))
        assertTrue(BuildErrorParser.cacheRepairFailed("BUILD_EXIT=1\nCACHE_REPAIR_FAILED=1"))
        assertFalse(BuildErrorParser.cacheRepairFailed("BUILD_EXIT=1"))
    }

    @Test
    fun autoConfigScriptIsIdempotentAndSafe() {
        val s = TermuxScripts.autoConfig()
        assertTrue(s.startsWith("#!/data/data/com.termux/files/usr/bin/bash"))
        assertTrue(s.contains("allow-external-apps = true"))
        assertTrue(s.contains("grep -q"))
        assertTrue(s.contains("termux-reload-settings"))
    }

    @Test
    fun setupStorageScriptRunsTermuxSetupStorageInForeground() {
        // [v15.0.10] 存储授权脚本：echo y | termux-setup-storage，自动应答重建提示
        val s = TermuxScripts.setupStorage()
        assertTrue(s.startsWith("#!/data/data/com.termux/files/usr/bin/bash"))
        assertTrue(s.contains(TermuxScripts.SETUP_STORAGE_COMMAND))
        assertTrue("存储命令必须含 termux-setup-storage", TermuxScripts.SETUP_STORAGE_COMMAND.contains("termux-setup-storage"))
        // [v15.0.10] 自动应答 y，避免 ~/storage 已存在时卡在 [y/n] 提示
        assertTrue("存储命令必须自动应答 y", TermuxScripts.SETUP_STORAGE_COMMAND.startsWith("echo y | "))
        assertTrue(s.contains("export PATH"))
    }

    @Test
    fun gradlewShimLocksGradle8AndFallsBack() {
        val s = TermuxScripts.gradlewShim()
        // [v15.0.6] 锁定 Gradle 8.x（AGP 8.1.4 不兼容 Gradle 9 的 DependencyHandler.module）
        assertEquals("8.6", TermuxScripts.GRADLE_VERSION)
        assertTrue(s.contains("gradle-\$GVER-bin.zip"))
        assertTrue(s.contains("services.gradle.org/distributions"))
        assertTrue(s.contains("mirrors.cloud.tencent.com/gradle"))
        assertTrue(s.contains("exec \"\$GDIR/bin/gradle\""))
        // 下载失败仍回退系统 gradle
        assertTrue(s.contains("exec gradle \"\$@\""))
        // [v15.0.7] 下载 Gradle 会 cd 到 HOME，必须保存并恢复工作目录，否则 gradle 找错工程根
        assertTrue(s.contains("ORIG_PWD=\"\$PWD\""))
        assertTrue(s.contains("cd \"\$ORIG_PWD\""))
    }

    @Test
    fun projectContainsGradleManifestAndSource() {
        val dir = tempDir()
        val report = TermuxProjectBuilder.generate(dir, code, "记事本")
        assertEquals("com.example.notes", report.packageName)
        assertEquals("MainActivity", report.mainClass)
        listOf(
            "settings.gradle", "build.gradle", "gradle.properties", "local.properties",
            "gradlew", "app/build.gradle", "app/src/main/AndroidManifest.xml",
            "app/src/main/res/values/strings.xml", "app/src/main/res/values/styles.xml",
            "app/src/main/java/com/example/notes/MainActivity.kt", "README.txt"
        ).forEach { assertTrue("缺少 $it", File(dir, it).isFile) }

        val app = File(dir, "app/build.gradle").readText()
        assertTrue(app.contains("namespace 'com.example.notes'"))
        assertTrue(app.contains("androidx.appcompat:appcompat"))
        assertTrue(app.contains("androidx.core:core-ktx"))
        assertTrue(app.contains("compileSdk 34"))

        val manifest = File(dir, "app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:name=\".MainActivity\""))

        val src = File(dir, "app/src/main/java/com/example/notes/MainActivity.kt").readText()
        assertTrue(src.startsWith("package com.example.notes"))
    }

    /** [v15.0.15] AI 漏写 ConstraintLayout 等 import 时自动补上，消除 Unresolved reference */
    @Test
    fun ensureImportsAddsMissingWidgetImports() {
        // 真机故障代码：用了 ConstraintLayout + topToTop 但没 import
        val faulty = """
            package com.example.webapp

            import android.os.Bundle
            import androidx.appcompat.app.AppCompatActivity

            class MainActivity : AppCompatActivity() {
                override fun onCreate(savedInstanceState: Bundle?) {
                    super.onCreate(savedInstanceState)
                    val lp = ConstraintLayout.LayoutParams(0, 0)
                    lp.topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                    val rv = RecyclerView(this)
                    val tv = TextView(this)
                }
            }
        """.trimIndent()
        val fixed = TermuxProjectBuilder.ensureImports(faulty)
        assertTrue("应补 ConstraintLayout import", fixed.contains("import androidx.constraintlayout.widget.ConstraintLayout"))
        assertTrue("应补 RecyclerView import", fixed.contains("import androidx.recyclerview.widget.RecyclerView"))
        assertTrue("应补 TextView import", fixed.contains("import android.widget.TextView"))
        // 已存在的不能重复补
        assertEquals(1, fixed.lines().count { it.trim() == "import android.os.Bundle" })
        assertEquals(1, fixed.lines().count { it.trim() == "import androidx.appcompat.app.AppCompatActivity" })
        // import 应在 package 之后、类之前
        assertTrue(fixed.indexOf("package com.example.webapp") < fixed.indexOf("import androidx.constraintlayout.widget.ConstraintLayout"))

        // 幂等：补过一次的代码再补不再增加
        val again = TermuxProjectBuilder.ensureImports(fixed)
        assertEquals(fixed, again)
    }

    /** [v15.0.18] 真机报 Type mismatch: Int but LinearLayout.LayoutParams expected：
     *  AI 把布局常量直接赋给 layoutParams，生成时必须机械修正成构造函数 */
    @Test
    fun fixLayoutParamsTypeMismatchWrapsConstantIntoConstructor() {
        val faulty = """
            btn.layoutParams = LinearLayout.LayoutParams.MATCH_PARENT
            iv.layoutParams = LinearLayout.LayoutParams.WRAP_CONTENT
        """.trimIndent()
        val fixed = TermuxProjectBuilder.fixLayoutParamsTypeMismatch(faulty)
        assertTrue("MATCH_PARENT 必须包进构造函数",
            fixed.contains("LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)"))
        assertTrue("WRAP_CONTENT 必须包进构造函数",
            fixed.contains("LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)"))
        // 合法写法不能误伤
        val valid = "btn.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0)\n" +
            "val w = LinearLayout.LayoutParams.MATCH_PARENT"
        assertEquals(valid, TermuxProjectBuilder.fixLayoutParamsTypeMismatch(valid))
        // 幂等
        assertEquals(fixed, TermuxProjectBuilder.fixLayoutParamsTypeMismatch(fixed))
    }

    /** [v15.0.8] 真机报 Error parsing AndroidManifest.xml：模板必须纯 ASCII 且能被解析 */
    @Test
    fun manifestIsPureAsciiAndWellFormed() {
        val xml = TermuxProjectBuilder.manifest("MainActivity", true)
        val nonAscii = xml.filter { it.code > 127 }
        assertEquals("manifest 含非 ASCII 字符：$nonAscii", 0, nonAscii.length)
        assertFalse(xml.startsWith("\uFEFF"))
        assertTrue(xml.startsWith("<?xml version=\"1.0\" encoding=\"utf-8\"?>"))
        assertTrue(TermuxProjectBuilder.isWellFormedXml(xml))
        assertTrue(xml.contains("android:name=\".MainActivity\""))

        val dir = tempDir()
        TermuxProjectBuilder.generate(dir, code, "记事本")
        val bytes = File(dir, "app/src/main/AndroidManifest.xml").readBytes()
        // 落盘文件不能带 BOM，且仍是合法 XML
        assertFalse(bytes.take(3) == listOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
        assertTrue(TermuxProjectBuilder.isWellFormedXml(String(bytes, Charsets.UTF_8)))
    }

    @Test
    fun sanitizeXmlRepairsBrokenPrologAndFallsBack() {
        val fallback = TermuxProjectBuilder.manifestMinimal("MainActivity")
        val broken = "\uFEFF\r\n\r\n<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n" +
            "<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"/>\r\n"
        val fixed = TermuxProjectBuilder.sanitizeXml(broken, fallback)
        assertFalse(fixed.startsWith("\uFEFF"))
        assertFalse(fixed.contains("\r"))
        assertTrue(TermuxProjectBuilder.isWellFormedXml(fixed))
        // 彻底坏掉的内容回退兜底
        assertEquals(fallback, TermuxProjectBuilder.sanitizeXml("not xml at all <<<", fallback))
    }

    /** [v15.0.8] 编译脚本自带自愈：失败若是 manifest 解析错误，重写最简 manifest 再编一次 */
    @Test
    fun buildScriptSelfHealsManifestParseFailure() {
        val s = TermuxScripts.buildApk("com.example.notes")
        assertTrue(s.contains("sed -i '1s/^\\xef\\xbb\\xbf//'"))
        assertTrue(s.contains("Error parsing.*AndroidManifest"))
        assertTrue(s.contains("[2b/4]"))
        assertTrue(s.contains("MAIN=MainActivity"))
        assertTrue(s.contains("BUILD_EXIT="))
    }

    @Test
    fun packageIsNormalizedToDetectedOne() {
        val dir = tempDir()
        val weird = "package com.wrong.pkg\nimport android.app.Activity\nclass MainActivity : Activity() {}"
        val report = TermuxProjectBuilder.generate(dir, weird, "X")
        // 检测到的是代码里写的包名 → 统一成它，路径与 namespace 一致
        assertEquals("com.wrong.pkg", report.packageName)
        assertTrue(File(dir, "app/src/main/java/com/wrong/pkg/MainActivity.kt").isFile)
        assertTrue(File(dir, "app/build.gradle").readText().contains("namespace 'com.wrong.pkg'"))
    }

    @Test
    fun missingPackageIsAdded() {
        val dir = tempDir()
        TermuxProjectBuilder.generate(dir, "import android.app.Activity\nclass MainActivity : Activity() {}", "X")
        val src = File(dir, "app/src/main/java/com/example/termuxbuild/MainActivity.kt").readText()
        assertTrue(src.startsWith("package com.example.termuxbuild"))
    }

    /** [v15.0.9] 全新/重置 Termux 的补救命令必须齐全且可整段复制 */
    @Test
    fun bootstrapCommandsAreCopyableAndComplete() {
        val a = TermuxScripts.ALLOW_EXTERNAL_COMMAND
        assertTrue(a.contains("allow-external-apps = true"))
        assertTrue(a.contains("termux-reload-settings"))
        assertFalse("必须是一行，才能长按粘贴回车一次生效：${a.replace("\n", "\\n")}", a.contains("\n"))
        assertTrue(TermuxScripts.VERIFY_EXTERNAL_COMMAND.contains("grep"))
        assertTrue(TermuxScripts.VERIFY_EXTERNAL_COMMAND.contains("allow-external-apps"))
        assertTrue(TermuxScripts.CHECK_ENV_COMMAND.contains("android-sdk"))
        assertTrue(TermuxScripts.CHECK_PUBLIC_DIR_COMMAND.contains("MiniLlamaBuild"))
        assertTrue("存储命令必须含 termux-setup-storage", TermuxScripts.SETUP_STORAGE_COMMAND.contains("termux-setup-storage"))
        // [v15.0.10] 自动应答 y，避免 ~/storage 已存在时卡在 [y/n] 提示
        assertTrue("存储命令必须自动应答 y", TermuxScripts.SETUP_STORAGE_COMMAND.startsWith("echo y | "))
    }

    @Test
    fun buildScriptIsWrittenByControllerContract() {
        // 控制器把脚本写在工程根目录，名字必须与轮询读取的日志一致
        assertEquals("build_log.txt", TermuxProjectBuilder.LOG_NAME)
        assertEquals("app/build/outputs/apk/debug/app-debug.apk", TermuxProjectBuilder.APK_RELATIVE)
        assertEquals("ProjectBuild", TermuxProjectBuilder.PROJECT_DIR_NAME)
    }
}

/** [v14.6] 解除端侧封印后的现代工程能力测试 */
class TermuxModernProjectTest {

    private val modernCode = """
        package com.example.webapp

        import android.os.Bundle
        import androidx.appcompat.app.AppCompatActivity
        import androidx.recyclerview.widget.RecyclerView
        import com.example.webapp.databinding.ActivityMainBinding

        class MainActivity : AppCompatActivity() {
            private lateinit var binding: ActivityMainBinding
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                binding = ActivityMainBinding.inflate(layoutInflater)
                setContentView(binding.root)
                binding.textView.text = getString(R.string.app_name)
                findViewById<RecyclerView>(R.id.recycler)
            }
        }
    """.trimIndent()

    /** [v15.0.16] 真机日志：AI 用 ActivityMainBinding + binding.saveButton 却漏写 databinding import */
    @Test
    fun viewBindingWithoutExplicitImportIsFixed() {
        // 真实故障代码：无 databinding import，用小写 binding.saveButton
        val faulty = """
            package com.example.webapp

            import android.os.Bundle
            import androidx.appcompat.app.AppCompatActivity

            class MainActivity : AppCompatActivity() {
                private lateinit var binding: ActivityMainBinding
                override fun onCreate(savedInstanceState: Bundle?) {
                    super.onCreate(savedInstanceState)
                    binding = ActivityMainBinding.inflate(layoutInflater)
                    setContentView(binding.root)
                    binding.saveButton.setOnClickListener { }
                }
            }
        """.trimIndent()

        // 1) 自动补 databinding import
        val fixed = TermuxProjectBuilder.ensureImports(faulty)
        assertTrue("应补 databinding import",
            fixed.contains("import com.example.webapp.databinding.ActivityMainBinding"))

        // 2) 小写 binding.saveButton 的 id 必须进布局桩
        val ids = TermuxProjectBuilder.idTypes(faulty)
        assertTrue("binding.saveButton 必须识别为 id", ids.containsKey("saveButton"))

        // 3) 生成的工程里 activity_main.xml 存在且含 saveButton
        val files = TermuxProjectBuilder.buildFiles(faulty, "测试")
        val layout = files["app/src/main/res/layout/activity_main.xml"]
        assertTrue("应生成 activity_main.xml", layout != null)
        assertTrue("布局桩应含 saveButton id", layout!!.contains("@+id/saveButton"))

        // 4) 幂等
        assertEquals(fixed, TermuxProjectBuilder.ensureImports(fixed))
    }

    @Test
    fun appGradleHasPluginsAndAndroidxDeps() {
        val g = TermuxProjectBuilder.appGradle("com.example.webapp", modernCode)
        assertTrue(g.contains("plugins {"))
        assertTrue(g.contains("id 'com.android.application'"))
        assertTrue(g.contains("id 'org.jetbrains.kotlin.android'"))
        assertTrue(g.contains("androidx.appcompat:appcompat"))
        assertTrue(g.contains("androidx.core:core-ktx"))
        assertTrue(g.contains("viewBinding true"))
        assertTrue(g.contains("androidx.recyclerview:recyclerview"))
    }

    @Test
    fun appCompatCodeSelectsAppCompatTheme() {
        assertTrue(TermuxProjectBuilder.usesAppCompat(modernCode))
        val plain = "class MainActivity : Activity() {}"
        assertTrue(!TermuxProjectBuilder.usesAppCompat(plain))
    }

    @Test
    fun rResourcesGetStubs() {
        val files = TermuxProjectBuilder.buildFiles(modernCode, "现代工程")
        assertTrue(files.containsKey("app/src/main/res/values/strings.xml"))
        // R.id.recycler 被 findViewById<RecyclerView> 反推为 RecyclerView 标签
        val layout = files["app/src/main/res/layout/activity_main.xml"] ?: ""
        assertTrue(layout.contains("@+id/recycler"))
        assertTrue(layout.contains("androidx.recyclerview.widget.RecyclerView"))
    }

    @Test
    fun exportZipContainsFullModernProject() {
        val (bytes, name) = TermuxProjectBuilder.exportZip(modernCode, "现代工程")
        assertTrue(name.endsWith(".zip"))
        val zis = java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes))
        val names = mutableListOf<String>()
        var e = zis.nextEntry
        while (e != null) { names += e.name; zis.closeEntry(); e = zis.nextEntry }
        assertTrue(names.any { it.endsWith("/app/build.gradle") })
        assertTrue(names.any { it.endsWith("/app/src/main/AndroidManifest.xml") })
        assertTrue(names.any { it.endsWith("/MainActivity.kt") })
        assertTrue(names.any { it.endsWith("/README.txt") })
        assertTrue(names.all { it.startsWith("现代工程/") })
    }

    @Test
    fun promptNoLongerForbidsAndroidx() {
        val p = DevMode.KOTLIN.prompt
        assertTrue(!p.contains("严禁一切 androidx"))
        assertTrue(p.contains("AppCompatActivity"))
        assertTrue(p.contains("ViewBinding"))
    }

    @Test
    fun promptForbidsWildcardImportAndUntypedDataClass() {
        // [v15.0.12] 降低源码语法错误概率：提示词必须含禁止通配符 import / data class 参数带类型
        val p = DevMode.KOTLIN.prompt
        assertTrue("提示词必须禁通配符 import", p.contains("严禁通配符 import"))
        assertTrue("提示词必须要求 data class 参数带类型", p.contains("每个参数都必须写类型注解"))
        assertTrue("提示词必须要求函数有名字", p.contains("每个函数声明必须"))
        assertTrue("提示词必须要求 override 在类体内", p.contains("类体内"))
        // 简洁版同样要有硬契约
        val b = DevMode.KOTLIN.briefPrompt
        assertTrue("briefPrompt 必须禁通配符", b.contains("严禁通配符"))
        assertTrue("briefPrompt 必须要求 data class 带类型", b.contains("带类型"))
    }

    @Test
    fun debugPromptHardensSyntaxContract() {
        // 排错提示词也要防 AI 修复时再写出同样的坏代码
        val dp = com.minillama.DebugPrompt.KOTLIN_SYSTEM
        assertTrue("排错提示词必须禁通配符", dp.contains("严禁通配符"))
        assertTrue("排错提示词必须要求参数带类型", dp.contains("必须带类型注解"))
    }

    // ===== [v15.0.19] Missing '}' 机械兜底 + 未闭合围栏宽松解析 =====

    @Test
    fun balanceBracesAppendsMissingCloseBrace() {
        // 真机：MainActivity.kt:21:43 Missing '}' —— 类体漏了一个 }
        val broken = """
            package com.example.webapp
            import android.app.Activity
            class MainActivity : Activity() {
                override fun onCreate(savedInstanceState: android.os.Bundle?) {
                    super.onCreate(savedInstanceState)
                }
        """.trimIndent()
        val fixed = TermuxProjectBuilder.balanceBraces(broken)
        assertEquals(broken.trimEnd() + "\n}\n", fixed)
        assertEquals(0, fixed.count { it == '{' } - fixed.count { it == '}' })
    }

    @Test
    fun balanceBracesKeepsBalancedCodeUntouched() {
        // 已配平的代码必须原样返回，绝不误加 }
        val balanced = "package com.example.webapp\nclass MainActivity : Activity() {\nfun f() {}\n}"
        assertEquals(balanced, TermuxProjectBuilder.balanceBraces(balanced))
        // 幂等：补过一次后再补不再变化
        val once = TermuxProjectBuilder.balanceBraces("class A {\nfun f() {\n}")
        val twice = TermuxProjectBuilder.balanceBraces(once)
        assertEquals(once, twice)
    }

    @Test
    fun balanceBracesIgnoresBracesInStringsAndComments() {
        // 字符串模板 "${...}"、普通字符串、三引号、注释里的括号都不参与配平
        val dollar = '$'
        val tpl = "${dollar}{foo}"   // 字面文本 ${foo}
        val triple = "\"\"\""
        val src = "class A {\n" +
            "val s = \"$tpl\"\n" +
            "val t = \"a { b } c\"\n" +
            "val u = $triple\n raw { brace\n $triple\n" +
            "// comment { open\n" +
            "/* block { open */\n" +
            "fun f() {}\n" +
            "}"
        assertEquals("已配平代码不应被改动", src, TermuxProjectBuilder.balanceBraces(src))
        // 只有正文缺 } 时才补（字符串里再多 { 也不算）
        val missing = "class A {\nval s = \"{ not counted\"\n"
        assertEquals(missing.trimEnd() + "\n}\n", TermuxProjectBuilder.balanceBraces(missing))
    }

    @Test
    fun parseLenientRecognizesUnclosedFence() {
        // AI 修复输出被 token 截断：只有开头 ```kotlin，没有结尾围栏
        val truncated = "先定位：第 21 行少一个 }\n```kotlin\npackage com.example.webapp\nclass MainActivity {\nfun f() {"
        val strict = CodeBlockParser.parse(truncated)
        assertTrue("严格解析应为空", strict.isEmpty())
        val lenient = CodeBlockParser.parseLenient(truncated)
        assertEquals(1, lenient.size)
        assertEquals("kotlin", lenient[0].language)
        assertTrue(lenient[0].code.contains("package com.example.webapp"))
    }

    @Test
    fun parseLenientPrefersStrictAndHandlesNoFence() {
        // 成对围栏时与严格解析完全一致
        val normal = "说明\n```kotlin\nclass A {}\n```\n尾部"
        assertEquals(CodeBlockParser.parse(normal), CodeBlockParser.parseLenient(normal))
        // 完全没有围栏的纯文本返回空
        assertTrue(CodeBlockParser.parseLenient("只是一段纯文字说明，没有代码").isEmpty())
    }

    @Test
    fun promptsHardenBraceClosure() {
        // 三处提示词都要强调花括号配平，降低 Missing '}' 复发
        assertTrue(DevMode.KOTLIN.prompt.contains("Missing '}'"))
        assertTrue(DevMode.KOTLIN.briefPrompt.contains("配平"))
        assertTrue(com.minillama.DebugPrompt.KOTLIN_SYSTEM.contains("Missing '}'"))
    }
}
