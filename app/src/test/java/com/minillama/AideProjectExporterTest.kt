package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

/** [v14.4.0] 极简 AIDE 工程导出器的单测（纯函数，不依赖 Android） */
class AideProjectExporterTest {

    private val compatCode = """
        package com.example.notes

        import android.os.Bundle
        import android.widget.Button
        import android.widget.TextView
        import androidx.appcompat.app.AppCompatActivity

        class MainActivity : AppCompatActivity() {
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                setContentView(R.layout.activity_main)
                val btn = findViewById<Button>(R.id.btn)
                val tv = findViewById<TextView>(R.id.title)
                btn.setOnClickListener { tv.text = "hi" }
            }
        }
    """.trimIndent()

    private fun entries(bytes: ByteArray): Map<String, String> {
        val map = linkedMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                map[e.name] = zis.readBytes().toString(Charsets.UTF_8)
                zis.closeEntry()
                e = zis.nextEntry
            }
        }
        return map
    }

    @Test
    fun packageAndMainClassDetected() {
        assertEquals("com.example.notes", AideProjectExporter.detectPackage(compatCode))
        assertEquals("com.example.webapp", AideProjectExporter.detectPackage("class MainActivity : Activity()"))
        assertEquals("MainActivity", AideProjectExporter.detectMainClass(compatCode))
        assertEquals("NoteActivity", AideProjectExporter.detectMainClass("class NoteActivity : Activity() {}"))
    }

    @Test
    fun projectContainsGradleManifestAndSource() {
        val r = AideProjectExporter.export(compatCode, "记事本")
        val files = entries(r.bytes)
        assertTrue(files.keys.all { it.startsWith(r.projectDir + "/") })
        assertTrue(files.containsKey("${r.projectDir}/app/build.gradle"))
        assertTrue(files.containsKey("${r.projectDir}/build.gradle"))
        assertTrue(files.containsKey("${r.projectDir}/settings.gradle"))
        assertTrue(files.containsKey("${r.projectDir}/app/src/main/AndroidManifest.xml"))
        assertTrue(files.containsKey("${r.projectDir}/app/src/main/java/com/example/notes/MainActivity.kt"))
        assertTrue(files.containsKey("${r.projectDir}/app/src/main/res/values/styles.xml"))
        assertTrue(files.containsKey("${r.projectDir}/README-AIDE.txt"))
    }

    @Test
    fun gradleCarriesPackageAndAppcompatDep() {
        val r = AideProjectExporter.export(compatCode, "记事本")
        val app = entries(r.bytes)["${r.projectDir}/app/build.gradle"]!!
        assertTrue(app.contains("namespace 'com.example.notes'"))
        assertTrue(app.contains("applicationId \"com.example.notes\""))
        assertTrue(app.contains("kotlin-android"))
        assertTrue(app.contains("androidx.appcompat:appcompat"))
        assertTrue(r.deps.any { it.contains("appcompat") })
    }

    @Test
    fun manifestRegistersLauncher() {
        val r = AideProjectExporter.export(compatCode, "记事本")
        val m = entries(r.bytes)["${r.projectDir}/app/src/main/AndroidManifest.xml"]!!
        assertTrue(m.contains("android:name=\".MainActivity\""))
        assertTrue(m.contains("android.intent.category.LAUNCHER"))
        assertTrue(m.contains("package=\"com.example.notes\""))
    }

    @Test
    fun missingResourcesAreStubbed() {
        val r = AideProjectExporter.export(compatCode, "记事本")
        val files = entries(r.bytes)
        val layout = files["${r.projectDir}/app/src/main/res/layout/activity_main.xml"]!!
        assertTrue(layout.contains("@+id/btn"))
        assertTrue(layout.contains("@+id/title"))
        // findViewById<Button> 推出 Button 标签，而不是一律 View
        assertTrue(layout.contains("<Button"))
        assertTrue(layout.contains("<TextView"))
        assertTrue(layout.contains("android:id=\"@+id/btn\""))
    }

    @Test
    fun composeFlagAddsDepsAndWarning() {
        val composeCode = """
            package com.example.demo
            import androidx.compose.runtime.Composable
            class MainActivity : androidx.activity.ComponentActivity() {
                @Composable fun Ui() { }
            }
        """.trimIndent()
        val r = AideProjectExporter.export(composeCode, "Demo")
        val files = entries(r.bytes)
        val app = files["${r.projectDir}/app/build.gradle"]!!
        assertTrue(app.contains("compose true"))
        assertTrue(app.contains("compose-bom"))
        assertTrue(files["${r.projectDir}/README-AIDE.txt"]!!.contains("AIDE 不支持 Compose"))
    }

    @Test
    fun colorsAndStringsStubbed() {
        val code = """
            package com.example.c
            import android.app.Activity
            class MainActivity : Activity() {
                val a = R.string.hello
                val b = R.color.brand
                val c = R.drawable.logo
            }
        """.trimIndent()
        val r = AideProjectExporter.export(code, "C")
        val files = entries(r.bytes)
        assertTrue(files["${r.projectDir}/app/src/main/res/values/strings.xml"]!!.contains("name=\"hello\""))
        assertTrue(files["${r.projectDir}/app/src/main/res/values/colors.xml"]!!.contains("name=\"brand\""))
        assertTrue(files.containsKey("${r.projectDir}/app/src/main/res/drawable/logo.xml"))
    }

    @Test
    fun generatedXmlIsWellFormed() {
        val r = AideProjectExporter.export(compatCode, "记事本 & <Test>")
        val files = entries(r.bytes)
        listOf(
            "${r.projectDir}/app/src/main/AndroidManifest.xml",
            "${r.projectDir}/app/src/main/res/layout/activity_main.xml",
            "${r.projectDir}/app/src/main/res/values/styles.xml",
            "${r.projectDir}/app/src/main/res/values/strings.xml"
        ).forEach { path ->
            val xml = files[path] ?: error("缺少 $path")
            val f = javax.xml.parsers.DocumentBuilderFactory.newInstance()
            f.isNamespaceAware = false
            f.newDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))
        }
        // 应用名里的 & 与尖括号必须被转义，否则 strings.xml 直接编不过
        val strings = files["${r.projectDir}/app/src/main/res/values/strings.xml"]!!
        assertTrue(strings.contains("&amp;"))
        assertTrue(strings.contains("&lt;Test&gt;"))
    }

    @Test
    fun kotlinPromptEncouragesModernAndroid() {
        val p = DevMode.KOTLIN.prompt
        val brief = DevMode.KOTLIN.briefPrompt
        assertTrue(p.contains("AppCompatActivity"))
        assertTrue(p.contains("ViewBinding"))
        assertTrue(p.contains("R 资源"))
        assertTrue(!p.contains("严禁一切 androidx"))
        assertTrue(!p.contains("View.generateViewId"))
        assertTrue(brief.contains("不要为端侧编译器做降级"))
    }
}
