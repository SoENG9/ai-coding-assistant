package com.minillama

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [v12.18.9·D1-复发修复] LanguageGuard 回归：
 * Web 模式目标是 HTML/JS，`class MainActivity` 是合法 JS 类语法，
 * 不得再作为违规特征把正确产物整稿清空（真机截图实测案例）。
 */
class LanguageGuardTest {

    @Test
    fun web_jsClassNamedMainActivity_isAllowed() {
        // 用户记事本代码的结尾正是这个形态：JS 主逻辑类
        val js = "<!DOCTYPE html>\n<html><body><script>\n" +
            "// 主逻辑类\nclass MainActivity {\n  constructor() {}\n}\n" +
            "</script></body></html>"
        assertNull(LanguageGuard.findForeignLanguage(js, DevMode.WEB))
        val guard = LanguageGuard.forMode(DevMode.WEB)
        assertNull(guard.check(js))
    }

    @Test
    fun web_androidLeakStillCaught() {
        assertNotNull(LanguageGuard.findForeignLanguage("import android.app.Activity", DevMode.WEB))
        assertNotNull(LanguageGuard.findForeignLanguage("extends AppCompatActivity", DevMode.WEB))
        assertNotNull(LanguageGuard.findForeignLanguage("fun onCreate(savedInstanceState)", DevMode.WEB))
    }

    @Test
    fun web_pythonLeakStillCaught() {
        assertNotNull(LanguageGuard.findForeignLanguage("import pygame", DevMode.WEB))
        assertNotNull(LanguageGuard.findForeignLanguage("def main():", DevMode.WEB))
    }

    @Test
    fun chat_codeNowAllowed() {
        // [v12.26.1] 闲聊模式放宽：用户要求写/改代码时可输出完整 Kotlin/HTML 代码块，
        // 故 CHAT 不再扫描任何禁用语言特征（class MainActivity / ``` 均放行）。
        assertNull(LanguageGuard.findForeignLanguage("class MainActivity", DevMode.CHAT))
        assertNull(LanguageGuard.findForeignLanguage("```kotlin", DevMode.CHAT))
    }

    // ---- [v12.21.0] KOTLIN 分支回归：修复 filterNot 把 printf( 误放行 ----

    @Test
    fun kotlin_cPrintfStillCaught() {
        // [v12.21.0] 修复前：filterNot { it == "printf(" } 让 C 的 printf 混进 Kotlin 模式
        assertNotNull(LanguageGuard.findForeignLanguage("printf(\"%d\", n);", DevMode.KOTLIN))
        assertNotNull(LanguageGuard.findForeignLanguage("#include <stdio.h>", DevMode.KOTLIN))
    }

    @Test
    fun kotlin_pythonPrintStillCaught() {
        assertNotNull(LanguageGuard.findForeignLanguage("print(\"hello\")", DevMode.KOTLIN))
    }

    @Test
    fun kotlin_printlnAllowed() {
        // println( 是合法 Kotlin 调用："println(" 不含子串 "print("（print 后是 l 不是括号）
        assertNull(LanguageGuard.findForeignLanguage("println(\"hello\")", DevMode.KOTLIN))
        assertNull(LanguageGuard.findForeignLanguage(
            "fun main() {\n    println(\"hi\")\n}", DevMode.KOTLIN))
    }
}
