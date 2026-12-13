package com.minillama

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [v15.0.34] 崩溃诊断弹窗只在「真崩溃」时弹出的判定契约。
 *
 * 背景：后台清理（进程被系统回收）后重开 App，CrashReporter 抓到系统 Killing 记录，
 * 旧版 showIfPresent 只要日志非空就弹满屏代码，用户误以为崩溃。
 * isRealCrash 是纯字符串判定（不依赖 Android），这里锁定它的分类边界。
 */
class CrashReportPopupTest {

    // ---------- 不该弹：正常重开 / 后台清理 ----------
    @Test
    fun appStartBreadcrumbAloneDoesNotPop() {
        val log = "[12-10 08:00:00.000] APP_START availMB=1200 low=false\n"
        assertFalse("仅有 APP_START 面包屑（正常冷启动）不得弹窗", CrashReporter.isRealCrash(log))
    }

    @Test
    fun killedBySystemDoesNotPop() {
        // 后台清理：系统 Killing 记录 + 退出 reason=2/4/10/11，都不是崩溃
        val log = """
            [12-10 08:00:00.000] APP_START availMB=300 low=true
            ========== SYSTEM LOGCAT (上次崩溃/被杀原因) ==========
            ActivityManager: Killing 12345:com.minillama.aichat/u0a123 (adj 900): to free memory
            lowmemorykiller: Kill 'com.minillama.aichat'
            ========== END SYSTEM LOGCAT ==========
            ========== PREVIOUS EXIT (系统记录的退出原因) ==========
            time=12-10 07:59:00.000 reason=4  (2=退出 3=被信号杀 4=低内存 5=崩溃 6=ANR 10/11=用户结束)
              description: cached
            ========== END PREVIOUS EXIT ==========
        """.trimIndent()
        assertFalse("后台清理（低内存被杀）不得弹窗", CrashReporter.isRealCrash(log))
        // reason=4 那行说明文字里含「5=崩溃 6=ANR」字样，不得误命中
        assertTrue("说明文字本身不含 reason=5/6", !log.contains("reason=5") && !log.contains("reason=6"))
    }

    @Test
    fun anrTraceDumpAloneDoesNotPop() {
        // ANR 取证信号（signal 3 / kDebuggerdNativeBacktrace）不是崩溃
        val log = """
            [12-10 08:00:00.000] APP_START
            ActivityManager: reacting to signal 3
            debuggerd: kDebuggerdNativeBacktrace for pid
        """.trimIndent()
        assertFalse("ANR 取证信号不得当崩溃弹窗", CrashReporter.isRealCrash(log))
    }

    // ---------- 该弹：真崩溃 ----------
    @Test
    fun javaCrashPops() {
        val log = "[12-10 08:00:00.000] APP_START\n========== JAVA CRASH ==========\njava.lang.RuntimeException: boom\n================"
        assertTrue("Java 崩溃必须弹窗", CrashReporter.isRealCrash(log))
    }

    @Test
    fun nativeCrashPops() {
        val log = "[12-10 08:00:00.000] APP_START\n========== NATIVE CRASH ==========\nsig=11 addr=0x0\nbacktrace..."
        assertTrue("native 崩溃必须弹窗", CrashReporter.isRealCrash(log))
    }

    @Test
    fun anrPops() {
        val log = "[12-10 08:00:00.000] APP_START\nInput dispatching timed out\nreason=6"
        assertTrue("真 ANR 必须弹窗", CrashReporter.isRealCrash(log))
    }

    @Test
    fun fatalSignalPops() {
        val log = "[12-10 08:00:00.000] APP_START\nF DEBUG: signal 11 (SIGSEGV), code 1 (SEGV_MAPERR)\ntombstone"
        assertTrue("致命信号必须弹窗", CrashReporter.isRealCrash(log))
    }

    // ---------- 弹窗前必须先过判定 ----------
    @Test
    fun showIfPresentGatesOnRealCrash() {
        val src = java.io.File("src/main/java/com/minillama/CrashReporter.kt").readText()
        assertTrue("showIfPresent 必须先做真崩溃判定", src.contains("if (!isRealCrash(content)) return false"))
        // 判定调用须在弹窗（AlertDialog.Builder）之前
        val gateIdx = src.indexOf("if (!isRealCrash(content)) return false")
        val dialogIdx = src.indexOf("AlertDialog.Builder")
        assertTrue("判定必须发生在弹窗构造之前", gateIdx >= 0 && gateIdx < dialogIdx)
    }
}
