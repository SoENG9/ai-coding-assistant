package com.minillama

/**
 * 提示词泄露清洗器（v4.2 拦截网第 5 道：防指令污染）。
 *
 * 1.5B 模型偶尔会把 System Prompt / Few-Shot 里的规则原话当成代码注释输出，
 * 例如「// 不能出现未定义的变量」「// 循环在本线程内」；注释还会被折行，
 * 残句（如「内，不阻塞 UI 线程」）单独成行。本清洗器做两层处理：
 *   ① 行内注释命中规则短语 → 掐掉 // 及其后内容，保留前面的代码；
 *   ② 整行（含被折行的规则残句）命中规则短语 → 整行删除。
 */
object PromptLeakSanitizer {

    /** System Prompt / Few-Shot / 分步指令中的规则原话片段 */
    private val leakPhrases = listOf(
        // Android 铁律
        "严禁使用 kotlinx", "控件必须用 ViewBinding", "禁止使用废弃 API",
        "严禁在主线程中使用", "游戏循环必须使用独立", "必须使用 postInvalidate() 或 runOnUiThread()",
        "代码必须包含完整", "不能出现未定义", "不可出现未定义", "禁止输出 HTML",
        "铁律", "禁止使用", "禁止输出", "必须遵守",
        // Few-Shot 范例注释（模型照抄的重灾区）
        "循环在本线程", "不阻塞 UI", "子线程刷新只能用", "只负责绘制，不写",
        "必须是独立 Thread", "退出时停止", "调用子线程的循环",
        // Web 规则
        "禁止出现任何 Android", "不得出现 class MainActivity", "禁止空转", "此处省略",
        "动画用 requestAnimationFrame",
        // 分步指令回显
        "第1步（数据层）", "第2步（渲染层）", "第3步（界面层）",
        "只生成实体类", "不要写 UI", "不要写 Activity", "只输出一个",
        "把第 2 步的自定义 View 加入布局", "不要写整个 App", "强制拆解",
        // 审查意见回显
        "· 【", "【拦截】", "审查未通过", "请重新生成",
        // System Prompt 指令回显（v4.5：截图里模型把"输出格式："当标题吐出来）
        "输出格式：", "下面是符合上述规范的标准范例", "参考结构（模仿它", "最高权重指令",
        "【绝对禁止】"
    )

    /**
     * 清洗一段模型输出：删除嵌入的提示词规则原话。
     * 对正常代码零影响（只动含规则短语的注释行/残句行）。
     */
    fun clean(src: String): String = src.lines().mapNotNull { line ->
        val hash = line.indexOf("//")
        if (hash >= 0 && leakPhrases.any { line.substring(hash).contains(it) }) {
            // 行内注释含规则原话 → 只保留注释前的代码
            line.substring(0, hash).trimEnd().ifEmpty { null }
        } else if (leakPhrases.any { line.contains(it) }) {
            // 整行是规则原话或折行残句 → 删除
            null
        } else {
            line
        }
    }.joinToString("\n")

    // ===== v4.9.9 / v6.4：幻觉 import 清理 =====
    /**
     * 匹配一行 import 语句，捕获完整包名。
     * v6.4：原正则 `([\w.]+)` 不认 `xxx.*` 通配 import，导致截图里
     * `import kotlinx.android.synthetic.main.game_view.*` 整行 matchEntire 失败、
     * 原样保留进代码（废弃 API 就这么漏进了成品）。现同时支持通配与行尾分号。
     */
    private val reImportLine = Regex("""^\s*import\s+([\w.]+(?:\.\*)?)(?:\s+as\s+\w+)?\s*;?\s*$""")

    /**
     * Kotlin 标准库真实存在的顶层子包。`kotlin.Xxx...` 的 Xxx 必须在此，
     * 否则视为 1.5B 凭空捏造的包（截图里的 kotlin.data.reactive）删除。
     * 注：顶层类（kotlin.String / kotlin.Int 等）不走子包，单独放行。
     */
    private val kotlinStdlibPackages = setOf(
        "collections", "comparisons", "io", "math", "ranges", "sequences", "text",
        "coroutines", "concurrent", "system", "properties", "reflect", "annotation",
        "experimental", "jvm", "native", "time", "uuid", "enums"
    )

    /** 明确不存在的幻觉包前缀（命中即删，兜住非 kotlin. 开头的捏造） */
    private val hallucinatedPrefixes = listOf(
        "kotlin.data", "kotlin.reactive", "kotlin.rx", "kotlin.flow", "kotlin.rxjava",
        "java.reactive", "android.reactive",
        // v6.4：项目铁律明令禁止的废弃 API。以前只在审查器里报 blocker 打回，
        // 小模型 3 稿都改不掉；直接在清洗层删掉这一行，剩下的代码反而能编译。
        "kotlinx.android.synthetic"
    )

    /**
     * [v6.8] 幻觉路径纠正表：2.6B 把 Android 类的包名张冠李戴（截图里的
     * `import android.webkit.MotionEvent`，正确是 android.view.MotionEvent）。
     * 这类 import 编译报 Unresolved reference，但类名是对的，改成正确路径即可救活代码。
     * 只收明确、唯一的纠正项，避免猜错。
     */
    private val importCorrections = mapOf(
        "android.webkit.MotionEvent" to "android.view.MotionEvent",
        "android.webkit.View" to "android.view.View",
        "android.webkit.Canvas" to "android.graphics.Canvas",
        "android.webkit.Color" to "android.graphics.Color",
        "android.webkit.Paint" to "android.graphics.Paint",
        // [v6.9] 截图真机：2.6B 高频把 android.graphics 下的绘图类写成 android.util.*
        // （android.util 下只有 Log/SparseArray 等，没有 Paint/Color/Canvas）。
        "android.util.Paint" to "android.graphics.Paint",
        "android.util.Color" to "android.graphics.Color",
        "android.util.Canvas" to "android.graphics.Canvas",
        "android.util.Path" to "android.graphics.Path",
        "android.util.Rect" to "android.graphics.Rect",
        "android.util.Typeface" to "android.graphics.Typeface",
        "android.view.Point" to "android.graphics.Point",
        "android.graphics.SurfaceView" to "android.view.SurfaceView",
        "android.graphics.SurfaceHolder" to "android.view.SurfaceHolder",
        "android.view.Canvas" to "android.graphics.Canvas",
        "android.view.Color" to "android.graphics.Color",
        "android.view.MotionEventCompat" to "android.view.MotionEvent"
    )

    /**
     * [v6.8] 与游戏/动画实现无关的重型依赖包：2.6B 幻觉出来（如 constraintlayout、
     * webkit.WebViewClient），本任务用不到，直接删行避免 Unresolved reference。
     * 保守起见只列明确不会出现在 SurfaceView 游戏里的包根。
     */
    private val irrelevantImportPrefixes = listOf(
        "androidx.constraintlayout", "androidx.recyclerview", "androidx.fragment",
        "android.webkit.WebView", "android.webkit.WebViewClient", "android.webkit.WebSettings",
        "androidx.room", "androidx.lifecycle", "androidx.navigation"
    )

    /**
     * Kotlin 会自动映射 java.lang 的这些类型，显式 import 不但多余，还可能与
     * Kotlin 内置类型冲突（截图里的 `import java.lang.Float;`）。
     */
    private val redundantJavaLang = setOf(
        "String", "CharSequence", "Integer", "Long", "Float", "Double", "Short", "Byte",
        "Boolean", "Character", "Object", "Number", "Math", "System", "Thread",
        "Exception", "RuntimeException", "Throwable", "Comparable", "Iterable"
    )

    /**
     * 删除模型幻觉出的不存在的 import，避免直接编译报 Unresolved reference。
     * 策略保守：只对 kotlin.* 做严格白名单校验，其余根包（java/android/androidx/
     * kotlinx/com/org 等合法第三方）一律保留，避免误删真实依赖。
     * @return 清洗后的文本
     */
    fun cleanHallucinatedImports(src: String): String = src.lines().mapNotNull { line ->
        val m = reImportLine.matchEntire(line)
        if (m == null) {
            line // 非 import 行原样保留
        } else {
            val pkg = m.groupValues[1]
            // [v6.8] 先做路径纠正：幻觉包名但类名正确 → 换成正确路径保留，而不是删除
            val corrected = importCorrections[pkg]
            if (corrected != null) return@mapNotNull "import $corrected"
            val hallucinated = when {
                hallucinatedPrefixes.any { pkg == it || pkg.startsWith("$it.") } -> true
                // [v6.8] 与本任务无关的重型依赖，删行
                irrelevantImportPrefixes.any { pkg == it || pkg.startsWith("$it.") } -> true
                pkg == "java.lang.*" -> true
                pkg.startsWith("java.lang.") &&
                    pkg.substringAfterLast('.') in redundantJavaLang -> true
                pkg == "kotlin" -> false // 裸 kotlin 包，合法
                pkg.startsWith("kotlin.") -> {
                    val second = pkg.substringAfter("kotlin.").substringBefore(".")
                    // 第二段大写开头 = 顶层类（kotlin.String / kotlin.Int），合法放行；
                    // 小写段必须命中标准库子包白名单，否则视为捏造（kotlin.data.reactive）。
                    if (second.firstOrNull()?.isUpperCase() == true) false
                    else second !in kotlinStdlibPackages
                }
                else -> false
            }
            // v6.4：模型爱照抄 Java 写法给 import 加行尾分号，Kotlin 里合法但刺眼，抹掉
            if (hallucinated) null else line.trimEnd().removeSuffix(";")
        }
    }.joinToString("\n")
}
