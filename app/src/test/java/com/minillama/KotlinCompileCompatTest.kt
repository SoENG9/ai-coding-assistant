package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [v14.3.0] 端侧 Kotlin 机械兼容层的单测（纯字符串，不依赖 Android） */
class KotlinCompileCompatTest {

    private val activityBody = "class MainActivity : %s() {\n" +
        "    override fun onCreate(savedInstanceState: Bundle?) {\n" +
        "        super.onCreate(savedInstanceState)\n" +
        "    }\n" +
        "}"

    private fun activityCode(superClass: String, extraImports: String = ""): String =
        "package com.example.webapp\n$extraImports\n" + activityBody.format(superClass)

    @Test
    fun appCompatRewrittenToActivity() {
        val src = activityCode(
            "AppCompatActivity",
            "import android.os.Bundle\nimport androidx.appcompat.app.AppCompatActivity\n"
        )
        val r = KotlinCompileCompat.sanitize(src)
        assertTrue(r.code.contains("class MainActivity : Activity()"))
        assertTrue(!r.code.contains("androidx.appcompat"))
        assertTrue(r.code.contains("import android.app.Activity"))
        assertNull(r.blocker)
        assertTrue(r.fixes.any { it.contains("AppCompatActivity") })
    }

    @Test
    fun componentActivityRewritten() {
        val src = activityCode("ComponentActivity", "import android.os.Bundle\n")
        val r = KotlinCompileCompat.sanitize(src)
        assertTrue(r.code.contains("class MainActivity : Activity()"))
        assertNull(r.blocker)
    }

    @Test
    fun annotationImportAndTokenRemoved() {
        val src = "package com.example.webapp\n" +
            "import android.os.Bundle\n" +
            "import androidx.annotation.NonNull\n\n" +
            "@NonNull\n" + activityBody.format("Activity")
        val r = KotlinCompileCompat.sanitize(src)
        assertTrue(!r.code.contains("androidx.annotation"))
        assertTrue(!r.code.contains("@NonNull"))
        assertNull(r.blocker)
    }

    @Test
    fun composeBlocked() {
        val src = "package com.example.webapp\n" +
            "import androidx.compose.runtime.Composable\n" +
            "class MainActivity : Activity() {\n" +
            "    @Composable fun Ui() { Text(\"hi\") }\n" +
            "}"
        val r = KotlinCompileCompat.sanitize(src)
        assertNotNull(r.blocker)
        assertTrue(r.blocker!!.contains("Compose"))
    }

    @Test
    fun resourceRefBlocked() {
        val src = activityCode("Activity", "import android.os.Bundle\n") +
            "\nfun x() = setContentView(R.layout.main)"
        val r = KotlinCompileCompat.sanitize(src)
        assertNotNull(r.blocker)
        assertTrue(r.blocker!!.contains("R 资源"))
    }

    @Test
    fun missingMainClassBlocked() {
        val src = "package com.example.webapp\nimport android.app.Activity\nclass NoteActivity : Activity() {}"
        val r = KotlinCompileCompat.sanitize(src)
        assertNotNull(r.blocker)
        assertTrue(r.blocker!!.contains("MainActivity"))
    }

    @Test
    fun stripFenceRemovesMarker() {
        assertEquals("fun a() = 1", KotlinCompileCompat.stripFence("```kotlin\nfun a() = 1\n```"))
    }

    @Test
    fun cleanCodeNoFixesNoBlocker() {
        val src = "package com.example.webapp\nimport android.app.Activity\nimport android.os.Bundle\n" +
            "class MainActivity : Activity() {\n    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState) }\n}"
        val r = KotlinCompileCompat.sanitize(src)
        assertTrue(r.fixes.isEmpty())
        assertNull(r.blocker)
    }
}
