package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [v12.18.2·H1] 质检：KotlinSourceMerger 分步产物合并。
 * 场景 = Kotlin 向导 4 步的真实产物形态：数据类（无 package）→ 视图类 → 方法片段
 * → MainActivity（带 package + import）。旧打包链只取最后一段，前面的类全丢。
 */
class KotlinSourceMergerTest {

    private val step1 = """
        // 笔记数据类
        data class Note(val id: Int, val title: String, val content: String)
    """.trimIndent()

    private val step2 = """
        // 笔记存储管理类
        class NoteStore {
            private val notes = mutableListOf<Note>()
            fun add(note: Note) { notes.add(note) }
            fun all(): List<Note> = notes.toList()
        }
    """.trimIndent()

    private val step3 = """
        // 业务方法片段（顶层 fun）
        fun onSave(store: NoteStore, note: Note) {
            store.add(note)
        }
    """.trimIndent()

    private val step4 = """
        package com.example.webapp

        import android.app.Activity
        import android.os.Bundle
        import android.widget.LinearLayout
        import android.widget.TextView

        class MainActivity : Activity() {
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                val store = NoteStore()
                val root = LinearLayout(this)
                root.addView(TextView(this).apply { text = store.all().size.toString() })
                setContentView(root)
            }
        }
    """.trimIndent()

    @Test
    fun merge_wizardFourSteps_singleFileWithAllDeclarations() {
        val merged = KotlinSourceMerger.merge(listOf(step1, step2, step3, step4))
        // package 只有一行，且取自带 package 的块
        assertEquals(1, Regex("""(?m)^package """).findAll(merged).count())
        assertTrue(merged.contains("package com.example.webapp"))
        // 四步的声明一个不少
        assertTrue(merged.contains("data class Note"))
        assertTrue(merged.contains("class NoteStore"))
        assertTrue(merged.contains("fun onSave"))
        assertTrue(merged.contains("class MainActivity : Activity()"))
        // import 聚齐且去重（step4 共 4 条：Activity/Bundle/LinearLayout/TextView）
        assertTrue(merged.contains("import android.app.Activity"))
        assertTrue(merged.contains("import android.widget.LinearLayout"))
        assertEquals(4, Regex("""(?m)^import """).findAll(merged).count())
        // import 必须在所有类声明之前（编译要求）
        val firstImport = merged.indexOf("import ")
        val firstDecl = merged.indexOf("data class Note")
        assertTrue(firstImport in 0 until firstDecl)
    }

    @Test
    fun merge_duplicateClassDropped() {
        // 模型在最后一步把前面的类又粘了一遍：同名类必须去重，否则重复声明编译失败
        val repeated = """
            package com.example.webapp

            import android.app.Activity
            import android.os.Bundle

            data class Note(val id: Int, val title: String, val content: String)

            class MainActivity : Activity() {
                override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(null) }
            }
        """.trimIndent()
        val merged = KotlinSourceMerger.merge(listOf(step1, step2, step3, repeated))
        assertEquals(1, Regex("""data\s+class\s+Note\b""").findAll(merged).count())
        assertEquals(1, Regex("""class\s+MainActivity\b""").findAll(merged).count())
    }

    @Test
    fun merge_importDeduped() {
        val a = "import android.widget.TextView\n\nclass A"
        val b = "import android.widget.TextView\nimport android.app.Activity\n\nclass B"
        val merged = KotlinSourceMerger.merge(listOf(a, b))
        assertEquals(2, Regex("""(?m)^import """).findAll(merged).count())
    }

    @Test
    fun merge_noPackageBlocks_keepsBlankPackage() {
        val merged = KotlinSourceMerger.merge(listOf(step1, step2))
        assertFalse(merged.contains("package "))
        assertTrue(merged.contains("data class Note"))
        assertTrue(merged.contains("class NoteStore"))
    }

    @Test
    fun merge_topLevelFunNotMergedIntoClass() {
        // 第 3 步的顶层 fun 保持顶层（端侧 kotlinc 允许顶层函数），不破坏类体
        val merged = KotlinSourceMerger.merge(listOf(step2, step3))
        val storeBody = merged.substringAfter("class NoteStore").substringBefore("fun onSave")
        assertFalse(storeBody.contains("fun onSave"))
        assertTrue(merged.contains("fun onSave"))
    }

    @Test
    fun merge_stringBracesNotConfused() {
        val code = """
            class A {
                val s = "字符串里有 { 和 } 不该干扰配平"
                fun go() { println(s) }
            }
        """.trimIndent()
        val merged = KotlinSourceMerger.merge(listOf(code))
        // 类体完整保留（花括号配平没被字符串内容打断）
        assertTrue(merged.contains("不该干扰配平"))
        assertTrue(merged.contains("fun go()"))
        assertEquals(1, Regex("""class\s+A\b""").findAll(merged).count())
    }

    @Test
    fun merge_columnZeroNestedFun_notTreatedAsTopLevel() {
        // 小模型可能把类内方法顶格写：不得把类体拦腰截断
        val code = """
            class A {
            fun go() { println(1) }
            fun stop() { println(2) }
            }
        """.trimIndent()
        val merged = KotlinSourceMerger.merge(listOf(code))
        assertTrue(merged.contains("fun go()"))
        assertTrue(merged.contains("fun stop()"))
        // 两个方法仍在类 A 体内（A 的类体闭合 } 在最后）
        val body = merged.substringAfter("class A").substringBeforeLast("}")
        assertTrue(body.contains("fun go()") && body.contains("fun stop()"))
        assertEquals(1, Regex("""class\s+A\b""").findAll(merged).count())
    }
}
