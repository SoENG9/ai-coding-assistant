package com.minillama

/**
 * [v14.3.0] 云端 Kotlin → 端侧可编译的「机械兼容层」。
 *
 * 背景：端侧编译器 classpath 只有 android-stub.jar，既没有 androidx、也没有 aapt2 资源表。
 * 云端大模型即使被提示「别用 androidx」，仍高频写 AppCompatActivity / ComponentActivity /
 * androidx.annotation，于是「打包 APK」永远走降级分支——用户看到的就是「还是不能打包」。
 *
 * 这一层先做**确定安全**的等价替换（不调云端、不耗 token、毫秒级）：
 *   - AppCompatActivity / ComponentActivity → android.app.Activity
 *   - 删掉 androidx.annotation 的 import 与 @NonNull/@Nullable 等注解
 *   - 补 import android.app.Activity
 * 替换后仍然过不了的（Compose、RecyclerView、R 资源、缺主类）返回 blocker，
 * 交给 MainActivity 的「云端自动重写」兜底。
 */
object KotlinCompileCompat {

    data class Result(
        /** 机械替换后的源码（可直接进编译） */
        val code: String,
        /** 非空 = 端侧物理上编译不了，值是给用户看的原因 */
        val blocker: String?,
        /** 做过的替换，便于日志/提示 */
        val fixes: List<String> = emptyList()
    )

    /** 编译器认的主入口类名（与 OnDeviceApkBuilder patch 的 manifest 一致） */
    private val MAIN_CLASS = Regex("""class\s+MainActivity\b""")

    private val R_REF = Regex("""\bR\.(id|layout|string|drawable|color|dimen|style|menu|mipmap|anim|raw|plurals|array)\b""")

    /** Compose 的强特征：没有运行时，机械替换也救不回来 */
    private val COMPOSE_HINTS = listOf(
        "@Composable", "androidx.compose", "setContent {", "setContent{",
        "remember {", "remember{", "mutableStateOf", "Modifier."
    )

    private val ANNOTATION_TOKENS = listOf(
        "@NonNull", "@Nullable", "@StringRes", "@DrawableRes", "@ColorInt", "@ColorRes",
        "@IdRes", "@LayoutRes", "@MainThread", "@UiThread", "@WorkerThread", "@AnyThread",
        "@Keep", "@VisibleForTesting"
    )

    private val ACTIVITY_IMPORT = Regex("""(?m)^\s*import\s+android\.app\.Activity\s*$""")
    private val PACKAGE_LINE = Regex("""(?m)^package\s+[\w.]+[^\n]*$""")

    fun sanitize(source: String): Result {
        var code = stripFence(source)
        val fixes = mutableListOf<String>()

        // 1) AppCompatActivity / ComponentActivity → Activity（含全限定名）
        val appCompat = Regex("""androidx\.appcompat\.app\.AppCompatActivity|\bAppCompatActivity\b""")
        if (appCompat.containsMatchIn(code)) {
            code = code.replace(Regex("""(?m)^\s*import\s+androidx\.appcompat\.[^\n]*$"""), "")
            code = code.replace(appCompat, "Activity")
            fixes += "AppCompatActivity→Activity"
        }
        val componentActivity = Regex("""androidx\.activity\.ComponentActivity|\bComponentActivity\b""")
        if (componentActivity.containsMatchIn(code)) {
            code = code.replace(Regex("""(?m)^\s*import\s+androidx\.activity\.[^\n]*$"""), "")
            code = code.replace(componentActivity, "Activity")
            fixes += "ComponentActivity→Activity"
        }

        // 2) androidx.annotation：注解是编译期提示，端侧没有这个包，删 import 同时删注解用法
        if (code.contains("androidx.annotation")) {
            code = code.replace(Regex("""(?m)^\s*import\s+androidx\.annotation\.[^\n]*$"""), "")
            ANNOTATION_TOKENS.forEach { tok -> code = code.replace(tok, "") }
            fixes += "移除 androidx.annotation"
        }

        // 3) 用了 Activity 却没 import → 补一行（K2 不认同包简写）
        if (Regex(""":\s*Activity\s*\(\)""").containsMatchIn(code) && !ACTIVITY_IMPORT.containsMatchIn(code)) {
            val pkg = PACKAGE_LINE.find(code)
            code = if (pkg != null) {
                code.substring(0, pkg.range.last + 1) + "\n\nimport android.app.Activity" +
                    code.substring(pkg.range.last + 1)
            } else {
                "import android.app.Activity\n\n$code"
            }
            fixes += "补 import android.app.Activity"
        }

        // 4) 收拾连续空行（删 import 会留下空行）
        code = code.replace(Regex("""\n{3,}"""), "\n\n").trim()

        return Result(code = code, blocker = blockerOf(code), fixes = fixes)
    }

    /** 端侧能不能编译：返回 null 表示「结构上可以进 kotlinc」 */
    fun blockerOf(code: String): String? = when {
        COMPOSE_HINTS.any { code.contains(it) } ->
            "代码使用 Jetpack Compose（端侧没有 Compose 运行时）"
        R_REF.containsMatchIn(code) ->
            "代码引用了 R 资源（端侧编译无 aapt2 资源表）"
        code.contains("androidx.") ->
            "代码依赖 androidx 库（端侧编译器未链接该库）"
        !MAIN_CLASS.containsMatchIn(code) ->
            "代码缺少标准主入口 class MainActivity（端侧只认单文件主类）"
        else -> null
    }

    /** 去掉 ```kotlin 围栏，只留代码正文 */
    fun stripFence(src: String): String {
        var s = src.trim()
        if (!s.startsWith("```")) return s
        s = s.replaceFirst(Regex("^```[a-zA-Z0-9_+-]*\\s*\\n?"), "")
        s = s.replaceFirst(Regex("\\n?```\\s*$"), "")
        return s.trim()
    }
}
