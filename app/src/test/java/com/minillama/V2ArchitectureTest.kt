package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** [v15.0] V2 架构升级：内存闸门 / Termux 向导 / 报错解析 / Web 桥接 的纯逻辑测试 */
class V2ArchitectureTest {

    // ---------- 优先级一-1：MemoryGuard ----------
    @Test
    fun memoryGuardThreshold() {
        assertTrue(MemoryGuard.canCompileWith(1200))
        assertTrue(MemoryGuard.canCompileWith(800))   // 边界：正好等于阈值放行
        assertFalse(MemoryGuard.canCompileWith(799))
        assertFalse(MemoryGuard.canCompileWith(100))
        assertTrue(MemoryGuard.canCompileWith(-1))    // 读不到内存时保守放行，避免误伤
    }

    // ---------- 优先级一-2：Termux 向导 ----------
    @Test
    fun wizardCopyCommandContainsAllowExternalApps() {
        val cmd = TermuxSetupWizard.copyCommand("com.example.test")
        assertTrue(cmd.contains("allow-external-apps = true"))
        assertTrue(cmd.contains("termux-reload-settings"))
        // 防呆：配置必须是 echo 重定向形式，不能出现可被误当命令执行的裸行
        assertTrue(cmd.contains("echo 'allow-external-apps = true' >>"))
        val bareLine = cmd.lineSequence().any {
            it.trim() == "allow-external-apps = true"
        }
        assertFalse("脚本不得含裸配置行（会触发 command not found）", bareLine)
        // 幂等：重复执行不应反复追加
        assertTrue(cmd.contains("grep -q"))
    }

    @Test
    fun wizardVerifyScriptChecksToolsAndMarksReady() {
        val script = TermuxSetupWizard.verifyAndMarkScript("com.example.test")
        assertTrue(script.contains("command -v gradle"))
        assertTrue(script.contains("command -v java"))
        assertTrue(script.contains("sdkmanager"))
        assertTrue(script.contains("platforms/android-34"))
        assertTrue(script.contains("termux_env_ready"))
        assertTrue(script.contains(TermuxSetupWizard.STATUS_OK))
    }

    @Test
    fun wizardEnvReadyDetection() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        assertFalse(TermuxSetupWizard.isEnvironmentReady(dir))
        val f = File(dir, TermuxSetupWizard.STATUS_FILE)
        f.writeText("NOT_READY")
        assertFalse(TermuxSetupWizard.isEnvironmentReady(dir))
        assertEquals("NOT_READY", TermuxSetupWizard.statusOf(dir))
        f.writeText("SETUP_DONE\n")
        assertTrue(TermuxSetupWizard.isEnvironmentReady(dir))
    }

    @Test
    fun setupScriptWritesReadyMarker() {
        val s = TermuxScripts.setup("com.example.test")
        assertTrue(s.contains("termux_env_ready"))
        assertTrue(s.contains("SETUP_DONE"))
        assertTrue(s.contains("command -v gradle"))
    }

    /** [v15.0.33] 首次确认持久化的 key 必须稳定：改了会让老用户重启后又弹向导 */
    @Test
    fun wizardDonePrefKeyIsStableAndDistinct() {
        assertEquals("termux_wizard_done", TermuxSetupWizard.PREF_WIZARD_DONE)
        // 不与就绪文件名/探测文件名撞名
        assertFalse(TermuxSetupWizard.PREF_WIZARD_DONE == TermuxSetupWizard.STATUS_FILE)
        assertFalse(TermuxSetupWizard.PREF_WIZARD_DONE == TermuxSetupWizard.PROBE_FILE)
    }

    // ---------- v15.0.1：Intent 状态探测 + 完整 SDK 脚本 ----------
    @Test
    fun probeCommandWritesStatusFileViaTermux() {
        val cmd = TermuxSetupWizard.probeCommand("com.example.test")
        // [v15.0.5] 探测文件改到公共目录（Android 11+ 下 Termux 无权写 Android/data）
        assertTrue(cmd.contains(PublicDownload.FS_DIR))
        assertFalse(cmd.contains("/sdcard/Android/data"))
        assertTrue(cmd.contains(TermuxSetupWizard.PROBE_FILE))
        assertTrue(cmd.contains("echo"))
        assertTrue(cmd.contains(">"))
        assertTrue(cmd.contains(TermuxSetupWizard.PROBE_OK))
        // 不含裸露的 allow-external-apps 配置行
        assertFalse(cmd.contains("termux.properties"))
    }

    @Test
    fun probeDetectionByFile() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        assertFalse(TermuxSetupWizard.isProbeOk(dir))
        val f = File(dir, TermuxSetupWizard.PROBE_FILE)
        f.writeText("WRONG")
        assertFalse(TermuxSetupWizard.isProbeOk(dir))
        f.writeText(TermuxSetupWizard.PROBE_OK + "\n")
        assertTrue(TermuxSetupWizard.isProbeOk(dir))
    }

    @Test
    fun setupScriptInstallsFullAndroidSdk() {
        val s = TermuxScripts.setup("com.example.test")
        // 完整 SDK 安装链（不能只装 JDK/gradle）
        assertTrue(s.contains("sdkmanager --licenses"))
        assertTrue(s.contains("platforms;android-34"))
        assertTrue(s.contains("build-tools;34.0.0"))
        assertTrue(s.contains("commandlinetools-linux"))
        assertTrue(s.contains("export ANDROID_HOME"))
        // v15.0.1：去掉会卡住的 termux-setup-storage
        assertFalse(s.contains("termux-setup-storage"))
        // 分步骤进度提示
        assertTrue(s.contains("步骤1/5"))
        assertTrue(s.contains("步骤5/5"))
    }

    // ---------- 优先级二-3：BuildErrorParser ----------
    @Test
    fun lastLinesKeepsOnlyTail() {
        val log = (1..60).joinToString("\n") { "line$it" }
        val tail = BuildErrorParser.lastLines(log, 50)
        assertFalse(tail.contains("line1\n"))
        assertTrue(tail.contains("line60"))
        assertEquals(50, tail.lines().size)
    }

    @Test
    fun errorLinesFiltersNoise() {
        val log = """
            > Task :app:compileDebugKotlin
            没有错误的一行
            e: file:///x/MainActivity.kt:12:5 Unresolved reference: findViewById
            BUILD FAILED in 3s
        """.trimIndent()
        val err = BuildErrorParser.errorLines(log)
        assertTrue(err.contains("Unresolved reference"))
        assertTrue(err.contains("BUILD FAILED"))
        assertFalse(err.contains("没有错误的一行"))
    }

    /** [v15.0.10] 编译中的 unzip/Gradle 进度日志不能被 UI 标红成"编译报错" */
    @Test
    fun uiErrorLinesDoesNotFalseAlarmOnUnzipAndTaskProgress() {
        val unzipLog = """
            Archive:  /sdcard/Download/MiniLlamaBuild/project.zip
              inflating: /data/data/com.termux/files/home/MiniLlamaBuild/settings.gradle
              inflating: /data/data/com.termux/files/home/MiniLlamaBuild/build.gradle
              inflating: /data/data/com.termux/files/home/MiniLlamaBuild/app/src/main/AndroidManifest.xml
        """.trimIndent()
        assertEquals("纯解压日志不应产生报错行", "", BuildErrorParser.uiErrorLines(unzipLog))

        val taskLog = """
            > Task :app:preBuild UP-TO-DATE
            > Task :app:mergeDebugResources
            > Task :app:processDebugMainManifest
        """.trimIndent()
        assertEquals("Gradle 正常进度不应产生报错行", "", BuildErrorParser.uiErrorLines(taskLog))

        // 真报错仍能提取
        val realError = """
            > Task :app:compileDebugKotlin
            e: file:///x/MainActivity.kt:12:5 Unresolved reference: findViewById
            BUILD FAILED in 3s
        """.trimIndent()
        val err = BuildErrorParser.uiErrorLines(realError)
        assertTrue(err.contains("Unresolved reference"))
        assertTrue(err.contains("BUILD FAILED"))
    }

    /** [v15.0.14] "> Configure project :app" 是 Gradle 正常配置行，不能标红成"编译报错" */
    @Test
    fun uiErrorLinesDoesNotFalseAlarmOnConfigureProject() {
        val configLog = """
            > Configure project :app
            WARNING: The following variables have been used but are not set
            > Task :app:preBuild UP-TO-DATE
        """.trimIndent()
        assertEquals("配置进度行不应产生报错行", "", BuildErrorParser.uiErrorLines(configLog))

        // 真机那份成功日志里的 aapt2 警告 + 成功标记，也不该产生报错
        val successLog = """
            12-08 15:46:04.514 16670 16670 E aapt2   : No package ID 7f found for resource ID 0x7f030001.
            > Task :app:assembleDebug
            BUILD SUCCESSFUL in 5s
            BUILD_EXIT=0
        """.trimIndent()
        assertEquals("成功日志不应产生报错行", "", BuildErrorParser.uiErrorLines(successLog))
    }

    /** [v15.0.14] 最后一次 BUILD_EXIT 判定：多轮叠加时不能被旧的 =0 误导 */
    @Test
    fun lastBuildExitIsZeroUsesLastOccurrence() {
        // 成功标记在前、失败在后 → 最后一次是失败
        val mixed = "BUILD_EXIT=0\n==== [4/4] 完成 ====\nBUILD FAILED in 3s\nBUILD_EXIT=1"
        assertTrue(BuildErrorParser.hasBuildExitMarker(mixed))
        assertEquals(false, BuildErrorParser.lastBuildExitIsZero(mixed))

        // 失败在前、成功在后 → 最后一次是成功（本版真机日志的形态）
        val retried = "BUILD_EXIT=1\n==== 重试 ====\nBUILD SUCCESSFUL in 5s\nBUILD_EXIT=0"
        assertEquals(true, BuildErrorParser.lastBuildExitIsZero(retried))

        // 纯成功
        val ok = "> Task :app:assembleDebug\nBUILD SUCCESSFUL in 5s\nBUILD_EXIT=0\n==== [4/4] 完成 BUILD_EXIT=0 ===="
        assertEquals(true, BuildErrorParser.lastBuildExitIsZero(ok))

        // 无标记
        assertEquals(false, BuildErrorParser.hasBuildExitMarker("> Task :app:preBuild"))
    }

    @Test
    fun autoDebugPromptMatchesRequiredFormat() {
        val p = BuildErrorParser.autoDebugPrompt("e: something wrong")
        assertTrue(p.contains("我编译时遇到了以下错误"))
        assertTrue(p.contains("e: something wrong"))
        assertTrue(p.contains("请检查我刚才生成的代码并给出修复方案"))
    }

    // ---------- 优先级二-4：Web 原生桥接 ----------
    @Test
    fun webShellInjectsAndroidBridge() {
        val files = WebViewShellProject.buildFiles("<html></html>", "测试", "com.example.test")
        val kt = files["app/src/main/java/com/example/test/MainActivity.kt"]!!
        assertTrue(kt.contains("addJavascriptInterface"))
        assertTrue(kt.contains("AndroidBridge"))
        assertTrue(kt.contains("\"AndroidBridge\""))
        assertTrue(kt.contains("allowFileAccessFromFileURLs = false"))
        assertTrue(kt.contains("javaScriptCanOpenWindowsAutomatically = false"))
        val bridge = files["app/src/main/java/com/example/test/AndroidBridge.kt"]!!
        assertTrue(bridge.contains("@JavascriptInterface"))
        assertTrue(bridge.contains("showToast"))
        assertTrue(bridge.contains("saveToLocal"))
        assertTrue(bridge.contains("vibrate"))
    }

    @Test
    fun webShellManifestHasVibratePermission() {
        val files = WebViewShellProject.buildFiles("<html></html>", "测试")
        val m = files["app/src/main/AndroidManifest.xml"]!!
        assertTrue(m.contains("android.permission.VIBRATE"))
        assertTrue(m.contains("android.permission.INTERNET"))
    }

    @Test
    fun webPromptDeclaresAndroidBridge() {
        val p = DevMode.WEB.prompt
        assertTrue(p.contains("window.AndroidBridge.showToast"))
        assertTrue(p.contains("saveToLocal"))
        assertTrue(p.contains("vibrate"))
    }

    // ---------- [v15.0.4] 优先级修复：Termux 悬浮窗权限授权 ----------
    @Test
    fun overlaySettingsIntentTargetsTermux() {
        assertEquals("android.settings.action.MANAGE_OVERLAY_PERMISSION", TermuxManager.OVERLAY_SETTINGS_ACTION)
        assertEquals("package:com.termux", TermuxManager.OVERLAY_SETTINGS_DATA)
        assertTrue(TermuxManager.OVERLAY_SETTINGS_DATA.contains(TermuxManager.TERMUX_PACKAGE))
    }

    // ---------- [v15.0.5] 公共目录中转桥 ----------
    @Test
    fun publicDownloadPathsPointToSharedDir() {
        assertEquals("/sdcard/Download/MiniLlamaBuild", PublicDownload.FS_DIR)
        assertEquals("Download/MiniLlamaBuild", PublicDownload.REL_DIR)
        assertEquals("/sdcard/Download/MiniLlamaBuild/project.zip", PublicDownload.fsPath(PublicDownload.ZIP_NAME))
        assertEquals("/sdcard/Download/MiniLlamaBuild/build_log.txt", PublicDownload.fsPath(PublicDownload.LOG_NAME))
        assertFalse(PublicDownload.FS_DIR.contains("Android/data"))
    }

    @Test
    fun publicDownloadZipPacksProjectFiles() {
        val tmp = File(System.getProperty("java.io.tmpdir"), "pdziptest_${System.nanoTime()}")
        tmp.mkdirs()
        try {
            File(tmp, "settings.gradle.kts").writeText("rootProject.name = \"x\"")
            File(tmp, "app").mkdirs()
            File(tmp, "app/build.gradle.kts").writeText("plugins {}")
            // [v15.0.11] 残留 build/ 中间产物必须被排除，否则污染 Termux 增量编译
            File(tmp, "app/build/intermediates/incremental/debug/mergeDebugResources/merged.dir/values").mkdirs()
            File(tmp, "app/build/intermediates/incremental/debug/mergeDebugResources/merged.dir/values/values.xml").writeText("<resources/>")
            val bytes = PublicDownload.zipDir(tmp)
            assertTrue(bytes.isNotEmpty())
            // ZIP 魔数 PK
            assertEquals(0x50, bytes[0].toInt() and 0xFF)
            assertEquals(0x4B, bytes[1].toInt() and 0xFF)
            // 解出条目名，断言 build/ 残留未被打包
            val names = java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { zis ->
                val ns = mutableListOf<String>()
                var e = zis.nextEntry
                while (e != null) { ns.add(e.name); e = zis.nextEntry }
                ns
            }
            assertTrue("源码必须被打进 ZIP", names.any { it == "app/build.gradle.kts" })
            assertFalse("build/ 中间产物不得打进 ZIP", names.any { it.contains("/build/") || it.startsWith("build/") })
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun buildInlineAvoidsAppPrivateDir() {
        val inline = TermuxScripts.buildApkInline("com.minillama.aichat")
        assertFalse(inline.contains("/sdcard/Android/data"))
        assertTrue(inline.contains(PublicDownload.FS_DIR))
        assertFalse(inline.lines().firstOrNull()?.startsWith("#!") ?: false)
    }
}
