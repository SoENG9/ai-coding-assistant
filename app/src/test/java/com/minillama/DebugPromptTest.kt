package com.minillama

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [v12.27.0] 质检：排错子模式（Debug Mode）提示词单测。
 * 覆盖：模式可用性（闲聊必须绝对独立）/ 背景代码是否真的带上 / 围栏语言 / 空代码兜底。
 */
class DebugPromptTest {

    // ---------- systemFor / available ----------

    @Test
    fun systemFor_kotlin_isReviewerPrompt() {
        val sp = DebugPrompt.systemFor(DevMode.KOTLIN)
        assertTrue(sp.contains("排错专家"))
        assertTrue(sp.contains("完整"))
        // [v12.33.0] 必须要求「先定位（含具体函数/行号）再修复」，否则小模型直接猜、找不准
        assertTrue(sp.contains("定位"))
        assertTrue(sp.contains("行号"))
    }

    @Test
    fun systemFor_web_mentionsFrontend() {
        assertTrue(DebugPrompt.systemFor(DevMode.WEB).contains("前端"))
    }

    @Test
    fun systemFor_chat_isBlank_chatStaysIsolated() {
        // 闲聊模式绝对独立：没有排错提示词，不能被代码生成/排错 prompt 污染
        assertTrue(DebugPrompt.systemFor(DevMode.CHAT).isBlank())
        assertFalse(DebugPrompt.available(DevMode.CHAT))
        assertTrue(DebugPrompt.available(DevMode.KOTLIN))
        assertTrue(DebugPrompt.available(DevMode.WEB))
    }

    // ---------- build ----------

    @Test
    fun build_carriesBackgroundCodeAndErrorLog() {
        val code = "package com.example.webapp\nclass MainActivity : Activity() {}"
        val err = "error: unresolved reference: findViewById"
        val msg = DebugPrompt.build(DevMode.KOTLIN, code, err)

        assertTrue(msg.contains("【角色】"))
        assertTrue(msg.contains("【背景代码】"))
        assertTrue(msg.contains("```kotlin"))
        assertTrue(msg.contains(code))
        assertTrue(msg.contains("【问题描述】"))
        assertTrue(msg.contains(err))
        assertTrue(msg.contains("【要求】"))
    }

    @Test
    fun build_web_usesHtmlFenceAndFrontendRole() {
        val msg = DebugPrompt.build(DevMode.WEB, "<!DOCTYPE html><html></html>", "Uncaught TypeError")
        assertTrue(msg.contains("```html"))
        assertTrue(msg.contains("前端"))
        assertFalse(msg.contains("```kotlin"))
    }

    @Test
    fun build_withoutBackgroundCode_hasNoFenceButKeepsError() {
        val msg = DebugPrompt.build(DevMode.KOTLIN, null, "AGP: boom")
        // 没有代码时不要伪造空代码块（小模型会照抄空块），给一句说明即可
        assertFalse(msg.contains("```"))
        assertTrue(msg.contains("AGP: boom"))
        assertTrue(msg.contains("【背景代码】"))
    }

    @Test
    fun build_blankCodeTreatedAsMissing() {
        val msg = DebugPrompt.build(DevMode.WEB, "   \n ", "null is not a function")
        assertFalse(msg.contains("```"))
        assertTrue(msg.contains("null is not a function"))
    }

    @Test
    fun build_trimsErrorLogWhitespace() {
        val msg = DebugPrompt.build(DevMode.KOTLIN, "class A", "\n\n  FATAL EXCEPTION  \n\n")
        assertTrue(msg.contains("【问题描述】\nFATAL EXCEPTION"))
        assertFalse(msg.contains("FATAL EXCEPTION  \n"))
    }

    // ---------- [v12.33.0] 先定位后修复 + 自然语言现象定位 ----------

    @Test
    fun build_stackError_getsStackTraceHint() {
        val msg = DebugPrompt.build(DevMode.KOTLIN, "class A", "FATAL EXCEPTION: java.lang.NullPointerException")
        assertTrue(msg.contains("报错堆栈"))
        assertTrue(msg.contains("找到报错对应的行"))
    }

    @Test
    fun build_naturalLanguagePhenomenon_getsTranslationHint() {
        // 用户截图里的真实输入：这不是日志，是现象描述，必须引导模型先翻译成控件事件
        val msg = DebugPrompt.build(DevMode.WEB, "<html></html>", "软件里面，按下添加按钮，没有起效果")
        assertTrue(msg.contains("自然语言"))
        assertTrue(msg.contains("哪个控件"))
        assertTrue(msg.contains("先按【定位】"))
    }

    @Test
    fun systemPrompts_bothRequireLocateThenFix() {
        assertTrue(DebugPrompt.systemFor(DevMode.KOTLIN).contains("第一步【定位】"))
        assertTrue(DebugPrompt.systemFor(DevMode.WEB).contains("第一步【定位】"))
        assertTrue(DebugPrompt.systemFor(DevMode.KOTLIN).contains("第二步【修复】"))
        assertTrue(DebugPrompt.systemFor(DevMode.WEB).contains("第二步【修复】"))
    }

    // ---------- [v12.29.0] 排错模式与新需求的分流 ----------

    @Test
    fun looksLikeErrorLog_recognizesStackAndCompileErrors() {
        assertTrue(DebugPrompt.looksLikeErrorLog("Process: com.gen.abc, PID: 1234\njava.lang.NullPointerException: boom"))
        assertTrue(DebugPrompt.looksLikeErrorLog("e: file:///tmp/MainActivity.kt:12:5 Unresolved reference: View"))
        assertTrue(DebugPrompt.looksLikeErrorLog("Kotlin 编译失败：cannot find symbol"))
    }

    @Test
    fun looksLikeErrorLog_falseForPlainRequirement() {
        assertFalse(DebugPrompt.looksLikeErrorLog("制作一款计算器软件"))
    }

    @Test
    fun looksLikeNewRequest_detectsFreshRequirement() {
        // 截图里的串台：还开着「🐞 排错中」，却输入了一个全新的需求
        assertTrue(DebugPrompt.looksLikeNewRequest("【计算器】制作一款计算器软件"))
        assertTrue(DebugPrompt.looksLikeNewRequest("帮我做一个记事本"))
        assertFalse(DebugPrompt.looksLikeNewRequest("制作一个方法把这里改一下"))
    }

    @Test
    fun looksLikeNewRequest_falseForErrorLog() {
        assertFalse(DebugPrompt.looksLikeNewRequest("E/AndroidRuntime: FATAL EXCEPTION: main"))
        assertFalse(DebugPrompt.looksLikeNewRequest("layout 报错：Unresolved reference: R"))
    }

    // ---------- [v12.32.0] 排错/生成期间锁定模式切换 ----------

    @Test
    fun modeSwitchLocked_trueWhenDebugOn() {
        // 排错中即使没有在生成，也不许切模式（否则 debugOn 被清、本轮 debugTurn 仍在 → 串味）
        assertTrue(DevMode.modeSwitchLocked(debugOn = true, generating = false))
    }

    @Test
    fun modeSwitchLocked_trueWhenGenerating() {
        assertTrue(DevMode.modeSwitchLocked(debugOn = false, generating = true))
    }

    @Test
    fun modeSwitchLocked_falseWhenIdle() {
        assertFalse(DevMode.modeSwitchLocked(debugOn = false, generating = false))
    }
}
