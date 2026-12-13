package com.minillama

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [v12.18.1] 回归：Kotlin 入口契约（package com.example.webapp + class MainActivity）
 * 只对"完整可编译单文件"稿生效，不得打死向导分步的第 1~3 步。
 *
 * 真机证据（v12.18.0 截图）：Kotlin 向导做记事本，第 1 步只要求输出 data class，
 * 审查器却对每稿强制查包名+主类 → 必然 blocker → 3 稿全废 → 「自动拆解已中止：
 * 本步未通过审查」。
 */
class CodeReviewerContractTest {

    /** 模拟向导第 1 步输出：只有数据类，无 package、无 MainActivity —— 必须放行 */
    @Test
    fun wizardStep1_dataClass_noEntryContractBlockers() {
        val code = """
            ```kotlin
            // 笔记数据类：标题 + 内容 + 时间戳
            data class Note(val id: Int, val title: String, val content: String, val time: Long)
            ```
        """.trimIndent()
        val r = CodeReviewer.review(
            code, DevMode.KOTLIN,
            stepStage = 1,
            requiredSymbols = setOf("class")
        )
        assertTrue("向导第1步不应有 blocker：${r.hardIssues.joinToString { it.rule }}", r.hardIssues.isEmpty())
    }

    /** 模拟向导第 3 步输出：只有方法片段，无 package、无 MainActivity —— 必须放行 */
    @Test
    fun wizardStep3_funFragment_noEntryContractBlockers() {
        val code = """
            ```kotlin
            // 保存笔记：追加到列表尾部
            fun onSave(notes: MutableList<Note>, note: Note) {
                notes.add(note)
            }
            ```
        """.trimIndent()
        val r = CodeReviewer.review(
            code, DevMode.KOTLIN,
            stepStage = 3,
            requiredSymbols = setOf("fun")
        )
        assertTrue("向导第3步不应有 blocker：${r.hardIssues.joinToString { it.rule }}", r.hardIssues.isEmpty())
    }

    /** 向导最后一步（requiredSymbols 点名 MainActivity）：缺包名/主类仍必须打回 */
    @Test
    fun wizardFinalStep_missingContract_stillBlocked() {
        val code = """
            ```kotlin
            import android.app.Activity
            import android.os.Bundle

            class MainActivity : Activity() {
                override fun onCreate(savedInstanceState: Bundle?) {
                    super.onCreate(savedInstanceState)
                }
            }
            ```
        """.trimIndent()
        val r = CodeReviewer.review(
            code, DevMode.KOTLIN,
            stepStage = 4,
            requiredSymbols = setOf("MainActivity", "onCreate", "setContentView")
        )
        val rules = r.hardIssues.map { it.rule }
        assertTrue("最后一步缺包名必须打回", "缺少固定包名" in rules)
    }

    /** 非分步（一次性全文件）：缺包名/主类仍必须打回 —— 契约本身没有被削弱 */
    @Test
    fun singleShot_missingPackage_stillBlocked() {
        val code = """
            ```kotlin
            import android.app.Activity
            import android.os.Bundle
            import android.widget.TextView

            class MainActivity : Activity() {
                override fun onCreate(savedInstanceState: Bundle?) {
                    super.onCreate(savedInstanceState)
                    setContentView(TextView(this))
                }
            }
            ```
        """.trimIndent()
        val r = CodeReviewer.review(code, DevMode.KOTLIN)
        val rules = r.hardIssues.map { it.rule }
        assertTrue("非分步缺包名必须打回", "缺少固定包名" in rules)
    }

    /** 非分步带包名+主类的正常稿：应通过硬审查 */
    @Test
    fun singleShot_fullContract_passes() {
        val code = """
            ```kotlin
            package com.example.webapp

            import android.app.Activity
            import android.os.Bundle
            import android.widget.LinearLayout
            import android.widget.TextView

            class MainActivity : Activity() {
                override fun onCreate(savedInstanceState: Bundle?) {
                    super.onCreate(savedInstanceState)
                    val root = LinearLayout(this)
                    root.addView(TextView(this).apply { text = "记事本" })
                    setContentView(root)
                }
            }
            ```
        """.trimIndent()
        val r = CodeReviewer.review(code, DevMode.KOTLIN)
        assertTrue("完整契约稿应通过：${r.hardIssues.joinToString { it.rule }}", r.passedHard)
        assertFalse(r.hardIssues.any { it.rule == "缺少主类" })
    }

    /** [v14.6] R 资源/ ViewBinding 已解封（Termux 完整工程可编译），退为软提示不再打回 */
    @Test
    fun wizardStep_rReference_stillBlocked() {
        val code = """
            ```kotlin
            // 读取布局里的输入框
            fun bind() {
                val et = findViewById(R.id.input)
            }
            ```
        """.trimIndent()
        val r = CodeReviewer.review(
            code, DevMode.KOTLIN,
            stepStage = 3,
            requiredSymbols = setOf("fun")
        )
        val hard = r.hardIssues.map { it.rule }
        val soft = r.softIssues.map { it.rule }
        assertTrue("R 资源不应再是硬阻塞", "引用了 R 资源" !in hard)
        assertTrue("R 资源保留软提示", "引用了 R 资源" in soft)
    }

    // ---- [v12.21.1] 机械补 package 回归（真机实证：小模型漏写 package 行烧光 3 稿）----

    /** 完整单文件稿缺 package 行 → normalizeForReview 机械补上，审查直接通过，不再烧稿 */
    @Test
    fun missingPackage_mechanicallyFixedBeforeReview() {
        val code = """
            ```kotlin
            import android.app.Activity
            class MainActivity : Activity() {
                override fun onCreate(savedInstanceState: Bundle?) {
                    super.onCreate(savedInstanceState)
                }
            }
            ```
        """.trimIndent()
        val (fixed, n) = CodeReviewer.normalizeForReview(code)
        assertTrue("缺 package 行应被机械补上", fixed.contains("package com.example.webapp"))
        assertTrue("应记 1 处机械修正", n >= 1)
        val r = CodeReviewer.review(fixed, DevMode.KOTLIN)
        assertTrue("补上后应通过审查：${r.hardIssues}", r.passedHard)
    }

    /** 分步中间稿（无 MainActivity）不补 package——保持向导第 1~3 步的片段语义 */
    @Test
    fun stepSnippet_withoutMainActivity_notPrepended() {
        val code = """
            ```kotlin
            data class Note(val id: Int, val title: String)
            ```
        """.trimIndent()
        val (fixed, _) = CodeReviewer.normalizeForReview(code)
        assertFalse(fixed.contains("package com.example.webapp"))
    }

    /** WEB 模式的 JS 同名类不受误伤（lang 非 kotlin 不进补丁分支） */
    @Test
    fun webJsMainActivity_notPrepended() {
        val code = """
            ```javascript
            class MainActivity { constructor() {} }
            ```
        """.trimIndent()
        val (fixed, _) = CodeReviewer.normalizeForReview(code)
        assertFalse(fixed.contains("package com.example.webapp"))
    }

    /** 已写错包名（package com.example.other）不机械改写——仍由 critique 让模型自己改 */
    @Test
    fun wrongPackage_leftToCritique() {
        val code = """
            ```kotlin
            package com.example.other

            class MainActivity : Activity()
            ```
        """.trimIndent()
        val (fixed, n) = CodeReviewer.normalizeForReview(code)
        assertFalse("错包名不能被静默改写", fixed.contains("package com.example.webapp"))
        assertTrue(n == 0)
    }
}
