package com.minillama

/**
 * 语言硬隔离拦截器（v4.3 拦截网第 6 道）。
 *
 * 现象：Android 模式下模型输出了 Python 的 Pygame 代码。1.5B 模型在流式输出
 * 开头就暴露语言特征（import pygame / #include / print( ...），此时立即断流，
 * 只浪费两三个 token，然后带着修正指令打回重写，避免整段错误语言刷屏。
 *
 * 检测窗口：**流式输出全程逐 token 扫描**（v4.4 修复——此前只查前 24 字符，
 * 但模型先写了一句中文废话，"import pygame" 出现在后面就直接漏过去了）。
 *
 * [v12.5 关键修复] Java 模式此前把「正确 Java 代码特征」（package com.example.webapp /
 * public class MainActivity / import android.app.Activity）误配成违规特征，
 * 导致模型一写出正确 Java 就被判"错误语言"、连续 3 稿打回后停止重试。
 * 现在各模式的 patterns 统一表示「该模式禁止的语言特征」，由 [forbiddenPatterns] 集中定义：
 *   - Android 模式禁止 Python/C/HTML/Java（Kotlin 是本模式目标语言）
 *   - Web 模式禁止 Python/C/Android/Kotlin/Java（HTML 是目标语言）
 *   - Java 模式禁止 Python/C/HTML/Kotlin（Java 是目标语言）
 *   - Chat 模式禁止一切代码特征
 */
object LanguageGuard {

    /** 一条语言违规：命中的特征 + 打回重写时发给模型的修正指令 */
    data class Violation(val found: String, val correction: String)

    /** Python / C 特征：所有代码模式都禁止 */
    private val pythonCFeatures = listOf(
        "import pygame", "pygame", "#include", "print(", "printf(",
        "def main", "def __init__", "def ", "<stdio.h>", "import sys", "import os",
        "import random", "import time", "sys.path", "```python", "python 代码",
        "import tkinter", "from pygame"
    )

    /** HTML 特征：只有 Web 模式允许，其余模式禁止 */
    private val htmlFeatures = listOf("<!DOCTYPE html", "<html", "```html", "<script>")

    /** Java 语法特征：只有 Java 模式允许，其余代码模式禁止 */
    private val javaFeatures = listOf(
        "extends ", "public static", "protected void", "public void",
        "private void", "void main(", "void oncreate(", "system.out.println", "math.random"
    )

    /** Kotlin 语法特征：只有 Android 模式允许，其余模式禁止 */
    private val kotlinFeatures = listOf(
        "fun main", "data class", "@Composable", "import kotlin", "import androidx",
        "override fun", "companion object", "lateinit var", "```kotlin"
    )

    /** Android SDK / Kotlin 典型特征：Web 与 Chat 模式禁止 */
    private val androidFeatures = listOf(
        "import android", "fun onCreate", "class MainActivity",
        "AppCompatActivity", "System.out", "TextView(", "findViewById"
    )

    /**
     * [v12.9] 裸 ESM import 特征：Web 模式禁止（浏览器没有构建系统，裸 import 直接报错）。
     * React/Vue 必须通过 CDN <script src> 引入；只有走 CDN 才允许。
     */
    private val bareEsmImportFeatures = listOf(
        "import react", "import vue", "from 'react'", "from \"react\"",
        "from 'vue'", "from \"vue\"", "from 'react-dom'", "from \"react-dom\""
    )

    /** 各模式禁止的语言特征（集中定义，Guard 与后处理闸共用，杜绝自相矛盾） */
    private fun forbiddenPatterns(mode: DevMode): List<String> = when (mode) {
        // Kotlin 原生模式：目标语言是 Kotlin，禁 Java/HTML/Python/C。
        // [v12.21.0] 修复：旧代码把 "print(" 和 "printf(" 都滤除了，导致 C 的 printf()
        // 在 Kotlin 模式被放行。实测 "println(" 不含子串 "print("（print 后是 l 不是 '('），
        // 原注释的误伤担忧不成立——print(/printf( 均可安全拦截。
        DevMode.KOTLIN -> (pythonCFeatures + htmlFeatures + javaFeatures).distinct()
        // [v12.18.9·D1-复发修复] WEB 目标语言是 HTML/JS，`class MainActivity` 在 JS 里是合法
        // 类语法（真机截图实测：向导残留的「入口类 MainActivity」约束让模型照写出 JS 类名，
        // 该特征把正确产物整稿清空、无限重写）。WEB 模式移除此特征，Android 泄漏仍由
        // "import android" / "AppCompatActivity" / "fun onCreate" 等其余特征兜住。
        DevMode.WEB -> (pythonCFeatures + kotlinFeatures + androidFeatures +
            javaFeatures + bareEsmImportFeatures)
            .filterNot { it == "class MainActivity" }.distinct()
        // [v12.26.1] 闲聊模式允许输出代码块（用户要求写/改代码时给 Kotlin/HTML 完整代码），
        // 因此不再把 ``` 与任何语言特征当违规——CHAT 是全语言放行的自由对话模式。
        DevMode.CHAT -> emptyList()
    }

    /**
     * 取当前模式对应的守卫；非代码意图返回 null（闲聊用 chatGuard）。
     *
     * v4.7 关键修正：重写指令一律用【正面锚定】，绝不再出现"禁止 Python/Java/Pygame"这类词。
     * 原因：1.5B 对否定词无抵抗力，「Python」这个 token 本身就会激活 Python 语言模式，
     * 越说"禁止 Python"它越吐 def/import——实测连续 3 稿都吐 def 就是这么来的。
     * 正面做法是直接给出目标语言的第一行代码，让模型锚定到正确轨道。
     */
    fun forMode(mode: DevMode): Guard = when (mode) {
        DevMode.KOTLIN -> Guard("Kotlin 原生", forbiddenPatterns(mode),
            // [v12.18.2·M1] 不再写死"第一行 package…class MainActivity"：分步中间步收到会与
            // "只写本步片段"自相矛盾（briefPrompt 同源问题）。改为与分步兼容的中性锚定。
            "请继续上面的需求，用 Kotlin 语言重写当前要求的代码（分步中间步骤只写本步要求的类或方法；最后一步的主入口才需要 package com.example.webapp 与 class MainActivity : Activity()）。直接输出 ```kotlin 代码块，代码块之外不要写任何解释，禁止 R 与 ViewBinding，UI 用纯代码创建。")
        DevMode.WEB -> Guard("单文件 HTML", forbiddenPatterns(mode),
            "请继续上面的需求，输出单文件 HTML。第一行写 <!DOCTYPE html>，随后是 <html><head><style>...</style></head><body>。直接输出 ```html 代码块，代码块之外不要写任何解释。所有代码必须写在同一个 <html> 标签内；禁止引用任何外部 CDN 库，全部用原生 JavaScript 实现。")
        DevMode.CHAT -> chatGuard()
    }

    /**
     * 后处理质量闸的兜底扫描：按模式找「错误语言」特征。
     * @param mode 当前开发模式；必须传入，否则会拿别模式的禁用特征自我误伤。
     */
    fun findForeignLanguage(text: String, mode: DevMode = DevMode.KOTLIN): String? =
        forbiddenPatterns(mode).firstOrNull { text.contains(it, ignoreCase = true) }

    /** [v12.26.1] 闲聊/问候轮守卫：默认自然语言；用户要求写/改代码时允许完整代码块，故不扫描禁用特征 */
    fun chatGuard(): Guard = Guard("中文自然回复（可含代码块）", forbiddenPatterns(DevMode.CHAT),
        "请用中文自然回答用户的问题；若用户明确要求写代码，给出完整代码块。")

    data class Guard(val expect: String, private val patterns: List<String>, val correction: String) {
        /** 在输出开头片段里找错误语言特征，命中返回违规，未命中返回 null */
        fun check(head: String): Violation? =
            patterns.firstOrNull { head.contains(it, ignoreCase = true) }
                ?.let { Violation(it, correction) }
    }
}
