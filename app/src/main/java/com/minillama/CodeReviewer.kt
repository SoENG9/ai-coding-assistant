package com.minillama

/**
 * [v7.1] D：结构性 warning 规则名集合。这些平时是 warning（小模型反复改不好），
 * 但在分步增量步骤里若放过，会写进账本骨架污染后续步骤，故需升级为 blocker。
 * 放顶层供 ReviewResult 与 CodeReviewer 共同引用。
 */
private val STRUCTURAL_WARNING_RULES_TOP = setOf(
    "主线程阻塞", "Activity 与 View 混淆", "非 View 类用 View API", "缺少 onCreate", "View 未挂载"
)

/**
 * 生成后静态审查（拦截网第 3 道）。
 *
 * 原则：**只判定、不注入**。绝不在模型代码里用正则插入 findViewById 之类会改变语义的代码；
 * 发现问题就把整段代码打回，让模型重写。唯一例外是 `invalidate() -> postInvalidate()`
 * 这类等价 API 改名，且只在最后一稿仍不通过时兜底执行（见 [applyMechanicalFixes]）。
 */
data class CodeIssue(
    val rule: String,
    val detail: String,
    /** true = 属于等价改名类问题，可由 [CodeReviewer.applyMechanicalFixes] 兜底修正 */
    val mechanical: Boolean = false,
    /**
     * v4.9.7：是否致命。true=必须打回重写；false=仅警告、放过并提示。
     * 1.5B 小模型对"空方法体/未定义方法"等结构性瑕疵反复改不好，强行打回只会
     * 越改越差、critique 越堆越长。把这些降为 warning，让用户直接拿到代码自行核对。
     */
    val blocker: Boolean = true
)

data class ReviewResult(val issues: List<CodeIssue>) {
    /** 致命问题（含可机械修正的除外）清零即通过；warning 不阻挡 */
    val passedHard: Boolean get() = issues.none { it.blocker && !it.mechanical }
    /** 需要打回给模型重写的致命问题 */
    val hardIssues: List<CodeIssue> get() = issues.filter { it.blocker && !it.mechanical }
    /** 放过但提示用户自行核对的警告 */
    val softIssues: List<CodeIssue> get() = issues.filter { !it.blocker || it.mechanical }

    /**
     * [v7.1] D：污染度管理——把结构性 warning 升级为 blocker。
     * 增量步骤会写进账本骨架，若带病通过会污染后续所有步骤，故此类 warning 必须打回。
     */
    fun escalateStructural(): ReviewResult = copy(
        issues = issues.map { issue ->
            if (!issue.blocker && issue.rule in STRUCTURAL_WARNING_RULES_TOP)
                issue.copy(blocker = true)
            else issue
        }
    )
}

object CodeReviewer {

    private val RE_KOTLINX = Regex("""kotlinx\s*\.\s*android\s*\.\s*synthetic""")
    /**
     * [v6.6] SurfaceHolder.Callback 的回调只有 surfaceCreated / surfaceChanged /
     * surfaceDestroyed。模型常写成 onSurfaceCreated(...)，Kotlin 会报
     * "overrides nothing" 直接编译失败，必须按 blocker 拦下。
     */
    private val RE_BAD_SURFACE_OVERRIDE = Regex(
        """override\s+fun\s+(onSurfaceCreated|onSurfaceChanged|onSurfaceDestroyed)\s*\("""
    )
    /**
     * [v8.0] lateinit 字段声明。声明后从未赋值的字段一旦被读取就会抛
     * UninitializedPropertyAccessException，渲染线程直接崩溃（App 闪退）。
     * 截图 65656 里 snake/direction 正是这种"声明了却没赋值"的定时炸弹。
     */
    private val RE_LATEINIT_DECL = Regex("""\blateinit\s+var\s+(\w+)\s*:""")
    private val RE_WHILE_TRUE = Regex("""while\s*\(\s*true\s*\)""")
    private val RE_SLEEP = Regex("""Thread\s*\.\s*sleep""")
    private val RE_THREAD_NEW = Regex("""\bThread\s*[({]|\bthread\s*\{|AsyncTask|Executors\.""")
    private val RE_ASYNC = Regex(
        """\bThread\s*\(|\bthread\s*\{|Runnable\s*\{|\bHandler\s*\(|\blaunch\s*\(|lifecycleScope|CoroutineScope|Executors\."""
    )
    private val RE_UI_ENTRY = Regex("""\boverride\s+fun\s+(onCreate|onDraw|onResume|onStart)\s*\(""")
    private val RE_POINT_USE = Regex("""\bPoint\b""")
    private val RE_POINT_DEF = Regex(
        """data\s+class\s+Point\b|class\s+Point\b|import\s+android\.graphics\.Point\b"""
    )
    // [v6.7] Point 构造参数个数校验：data class 只声明 2 个参数，却写 Point(100, 50, 150)
    private val RE_POINT_DECL = Regex("""data\s+class\s+Point\s*\(([^)]*)\)""")
    private val RE_POINT_CALL = Regex("""(?<![A-Za-z0-9_])Point\s*\(([^)]*)\)""")
    // [v6.7] 属性声明里的类型必须在本稿/前几步定义过，或属于 SDK/标准库
    private val RE_PROP_TYPE = Regex("""\b(?:var|val)\s+[A-Za-z_]\w*\s*:\s*([A-Z]\w*)""")
    private val RE_OVERRIDE_ON_CREATE = Regex("""override\s+fun\s+onCreate\s*\(""")
    private val KNOWN_TYPES = setOf(
        "String", "CharSequence", "Int", "Long", "Short", "Byte", "Float", "Double",
        "Boolean", "Char", "Unit", "Any", "Nothing", "Number", "List", "MutableList",
        "ArrayList", "Map", "MutableMap", "HashMap", "Set", "MutableSet", "HashSet",
        "Array", "IntArray", "FloatArray", "BooleanArray", "Pair", "Triple", "Thread",
        "Runnable", "Exception", "RuntimeException", "Throwable", "Context", "Activity",
        "AppCompatActivity", "View", "ViewGroup", "SurfaceView", "SurfaceHolder", "Canvas",
        "Paint", "Color", "Point", "PointF", "Rect", "RectF", "Bitmap", "MotionEvent",
        "Bundle", "Handler", "Looper", "Message", "Random", "StringBuilder", "TextPaint",
        "Typeface", "Path", "Matrix", "System", "Math", "Build", "Intent", "Executors",
        "AtomicBoolean", "AtomicInteger", "CoroutineScope", "Job", "Flow", "StateFlow",
        "MutableStateFlow", "ViewBinding", "LayoutInflater", "TypedArray", "Resources",
        "DisplayMetrics", "Choreographer", "CountDownTimer", "Locale", "Date", "Calendar",
        "File", "URL", "Socket", "JSONObject", "JSONArray", "InputStream", "OutputStream",
        "BufferedReader", "HttpURLConnection", "MediaPlayer", "SoundPool", "Sensor",
        "SensorEvent", "SensorManager", "Vibrator", "SharedPreferences", "Editor", "Dialog",
        "AlertDialog", "Toast", "TextView", "Button", "ImageView", "LinearLayout",
        "FrameLayout", "RelativeLayout", "ConstraintLayout", "RecyclerView", "Adapter",
        "ViewHolder", "LayoutParams", "Runnable", "Callable", "Future", "Timer", "TimerTask"
    )
    // v4.6：Activity 类体必须自带 onCreate；Activity 内不得出现 View 专属代码
    private val RE_ACTIVITY_DECL = Regex(
        """class\s+\w+\s*:\s*[^\{\n]*(?:AppCompat|Fragment)?Activity[^\{\n]*\{""",
        RegexOption.IGNORE_CASE
    )
    private val RE_ON_CREATE = Regex("""\bfun\s+onCreate\s*\(""")
    private val RE_PAINT_NEW = Regex("""\bPaint\s*\(""")
    private val RE_VIEW_CODE = Regex("""postInvalidate\s*\(|invalidate\s*\(|\bPaint\s*\(|onDraw\s*\(""")
    private val RE_INVALIDATE = Regex("""(?<![A-Za-z_])invalidate\s*\(\s*\)""")
    // Activity 里 new 出来的自定义 View（GameView(this) / SnakeView(context)）
    private val RE_VIEW_NEW = Regex("""\b([A-Z]\w*View)\s*\(\s*(?:this|context|applicationContext)\b""")
    private val RE_ADD_VIEW = Regex("""addView\s*\(|setContentView\s*\(""")

    private val RE_ANDROID_TRACE = Regex(
        """class\s+MainActivity|import\s+androidx|AppCompatActivity|fun\s+onCreate|LinearLayout|android\.view\.View"""
    )
    /**
     * v4.5：Java 语法混入 Kotlin 代码块。
     * [v6.8] 移除 @Override：Kotlin 里 @Override 只是冗余注解，编译能通过，
     * 2.6B 高频混用 @Volatile/@Override，判 blocker 会让每一稿都被打回。
     * 改由 applyMechanicalFixes 机械去掉（见 RE_JAVA_ANNOTATION）。
     */
    private val RE_JAVA_SYNTAX = Regex(
        """\bextends\s+\w+|\bpublic\s+static\b|\b(public|protected|private)\s+void\b|""" +
        """\bvoid\s+(onCreate|main|draw|run|start|stop)\s*\(|System\s*\.\s*out\s*\.|""" +
        """\bnew\s+[A-Z]\w*\s*\(|Math\s*\.\s*random""",
        RegexOption.IGNORE_CASE
    )
    /** [v6.8] Java 冗余注解，机械去掉即可（Kotlin 用 override 关键字，不需要 @Override） */
    private val RE_JAVA_ANNOTATION = Regex("""^\s*@Override\s*$""", RegexOption.MULTILINE)

    // ---- [v7.1] 跑偏硬闸 B：增量步骤只允许输出一个方法片段 ----
    /** 完整类声明（含 data/enum 前缀），用于抓"模型擅自重写整个类/改类名" */
    private val RE_CLASS_DECL_ANY = Regex(
        """\b(?:(?:data|enum|sealed|open|abstract|inner)\s+)?class\s+([A-Z]\w*)"""
    )
    /** 多余 package 声明（方法片段里不该出现） */
    private val RE_PACKAGE_DECL = Regex("""^\s*package\s+[\w.]+""", RegexOption.MULTILINE)
    /** 占位/框架结构字样——模型写不出真代码时的托词，必须拦截（截图第 6 步"保留的框架结构"） */
    private val RE_PLACEHOLDER_DRIFT = Regex(
        """占位|请在此处实现|框架结构|保留的框架|此处省略|代码省略|省略具体|代码示例|placeholder|TODO|FIXME""",
        RegexOption.IGNORE_CASE
    )
    /** 英文行注释（语言串台信号），≥2 行判定 */
    private val RE_ENGLISH_LINE_COMMENT = Regex("""^\s*//\s*[A-Za-z]""", RegexOption.MULTILINE)
    /** 继承纯 View（非 SurfaceView）——GameView 必须用 SurfaceView 才能 lockCanvas */
    private val RE_PLAIN_VIEW_PARENT = Regex("""::?\s*[^\{\n]*\bView\b""")


    // ---- v4.8 截图废码四类漏网 ----
    /** 类声明（含继承）→ 用于判断"用了 View 专属 API 的类到底是不是 View 子类" */
    private val RE_CLASS_DECL = Regex(
        """\bclass\s+(\w+)\s*(?:\([^)]*\))?\s*(?::\s*([^\{\n]+))?\{""",
        RegexOption.IGNORE_CASE
    )
    /**
     * v4.9.8：宽松类型声明名提取——不要求类体紧跟 `{`。
     * RE_CLASS_DECL 必须匹配到 `{` 才算数，单行 `data class Point(val x:Int, val y:Int)`
     * 没有 `{` 就漏掉，导致 Point(...) 构造调用被误判"未定义方法"。
     * 这里只提取名字，专供白名单用，不参与类体配对。
     */
    private val RE_TYPE_DECL = Regex(
        """\b(?:(?:data|enum|sealed|open|abstract|inner)\s+)?(?:class|object|interface)\s+(\w+)""",
        RegexOption.IGNORE_CASE
    )
    /** 继承链/参数列表里的大写标识符（SurfaceView / SurfaceHolder.Callback 等已知类型） */
    private val RE_TYPE_TOKEN = Regex("""\b[A-Z]\w*\b""")
    /** View 子类判定：继承链里出现 View / SurfaceView / TextView 等 */
    private val RE_VIEW_SUBCLASS = Regex(
        """\b(AppCompat)?(View|SurfaceView|TextureView|TextView|ImageView|Button|FrameLayout|LinearLayout|RelativeLayout|ConstraintLayout|ViewGroup)\b""",
        RegexOption.IGNORE_CASE
    )
    /** 方法声明：fun name( */
    private val RE_FUN_DECL = Regex("""\bfun\s+(\w+)\s*\(""")
    /** 方法调用：name(  （排除 Kotlin 关键字与常见系统 API） */
    private val RE_FUN_CALL = Regex("""(?<![.\w])(\w+)\s*\(""")
    /** import 语句：提取导入的简单类名（末段），如 import android.graphics.Canvas → Canvas */
    private val RE_IMPORT = Regex("""^\s*import\s+([\w.]+)""", RegexOption.MULTILINE)
    /**
     * v4.9.9：SDK 内置类白名单（java.* / kotlin.* / android.* / androidx.*）。
     * 这些是平台自带类，构造调用 Xxx(...) 不能算"未定义方法"。
     * 覆盖截图里被误报的 IllegalArgumentException / Activity / Canvas。
     */
    private val SDK_BUILTIN_CLASSES = setOf(
        // java.lang / java.util / java.io
        "IllegalArgumentException", "IllegalStateException", "NullPointerException",
        "IndexOutOfBoundsException", "RuntimeException", "Exception", "Throwable", "Error",
        "StringBuilder", "StringBuffer", "Integer", "Boolean", "Double", "Float", "Long",
        "Character", "Object", "Thread", "Runnable", "System", "Math", "String", "Array",
        "ArrayList", "HashMap", "HashSet", "LinkedList", "TreeMap", "List", "Map", "Set",
        "Collections", "Arrays", "Objects", "Optional", "Random", "Timer", "Locale", "Date",
        "Calendar", "UUID", "Base64", "Comparator", "Iterator", "Properties",
        // kotlin 标准库
        "Pair", "Triple", "Unit", "Any", "Nothing", "Int", "Char", "Byte", "Short",
        "MutableList", "MutableMap", "MutableSet", "Sequence", "Lazy", "Result",
        "kotlinx", "coroutines", "Dispatchers", "CoroutineScope", "launch", "async",
        // android.* / androidx.*
        "Activity", "AppCompatActivity", "Context", "Application", "View", "ViewGroup",
        "SurfaceView", "TextureView", "ImageView", "TextView", "Button", "EditText",
        "FrameLayout", "LinearLayout", "RelativeLayout", "ConstraintLayout", "RecyclerView",
        "Canvas", "Paint", "Color", "Path", "Rect", "RectF", "Point", "PointF", "Matrix",
        "Bitmap", "BitmapFactory", "Drawable", "SurfaceHolder", "MotionEvent", "VelocityTracker",
        "GestureDetector", "ScaleGestureDetector", "Handler", "Looper", "Message", "Bundle",
        "Intent", "Log", "Toast", "AlertDialog", "Window", "WindowManager", "DisplayMetrics",
        "Resources", "Configuration", "Uri", "Parcelable", "Parcel", "IBinder", "Service",
        "BroadcastReceiver", "ContentProvider", "Fragment", "FragmentActivity", "ViewModel",
        "LiveData", "MutableLiveData", "LifecycleOwner", "LayoutInflater", "ViewStub",
        "MenuItem", "Menu", "MenuInflater", "SharedPreferences", "TimerTask", "CountDownTimer",
        "ValueAnimator", "ObjectAnimator", "AnimatorSet", "Interpolator", "DecelerateInterpolator",
        // 常见被 override 的 View / 生命周期方法（声明处虽会被 RE_FUN_DECL 捕获，双保险防误报）
        "draw", "onDraw", "onMeasure", "onLayout", "onSizeChanged", "onTouchEvent",
        "surfaceCreated", "surfaceChanged", "surfaceDestroyed", "onBindViewHolder"
    )
    /** 仅含注释/空行的方法体（startGame() { // 启动游戏循环 }） */
    // 注意：末尾 } 必须写成 \}，否则 Android ICU 正则引擎（PatternNative，API 28+）
    // 在 <clinit> 编译时会抛 PatternSyntaxException → ExceptionInInitializerError → 闪退。
    // OpenJDK 的 java.util.regex 对裸 } 宽容，本地单测发现不了，只有真机才会崩。
    private val RE_EMPTY_BODY = Regex("""\{[^{}]*\}""")
    /** 代码块语言标记与内容串台：```html 里却是 Android manifest / Kotlin */
    private val RE_ANDROID_MANIFEST = Regex("""<\s*(?:application|activity|manifest)\b""", RegexOption.IGNORE_CASE)

    // ---- v5.3 编译错误级检测（Pair 传参 / 未定义变量）----
    /** data class 声明（捕获类名与参数列表），供 Pair 传参检测 */
    private val RE_DATA_CLASS_FULL = Regex("""\bdata\s+class\s+(\w+)\s*\(([^)]*)\)""")
    private val RE_PAIR_ARG = Regex("""\s+to\s+""")
    /** 简单词元扫描 */
    private val RE_WORD = Regex("""\w+""")
    /** 取某位置之前的最后一个单词 */
    private val RE_TAIL_WORD = Regex("""(\w+)\s*$""")
    /** val/var 声明名 */
    private val RE_VAR_DECL = Regex("""\b(?:val|var)\s+(\w+)""")
    /** 字符串字面量 / 注释（检测前剥离，防止把字符串和注释里的词当变量） */
    private val RE_STR_LIT = Regex("\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"")
    private val RE_LINE_COMMENT = Regex("""//[^\n]*""")
    private val RE_BLOCK_COMMENT = Regex("""/\*[\s\S]*?\*/""")
    /** 声明关键字：其后紧跟的标识符是"名字"而非"使用" */
    private val DECL_KEYWORDS = setOf(
        "val", "var", "fun", "class", "object", "interface", "package", "import", "catch", "for"
    )
    /** 隐式接收者（this.xxx）的常用属性——View/Activity 内裸写不算未定义 */
    private val IMPLICIT_MEMBERS = setOf(
        "context", "resources", "intent", "application", "applicationContext", "packageName",
        "holder", "surfaceHolder", "width", "height", "tag", "alpha", "id", "text", "parent",
        "rootView", "layoutParams", "measuredWidth", "measuredHeight", "visibility",
        "contentResolver", "layoutInflater", "windowManager", "window", "isShowing", "field",
        "it", "length", "size", "isEmpty", "isNotEmpty", "paint", "canvas",
        "isFocused", "hasFocus", "isAttachedToWindow", "windowToken"
    )
    /**
     * 永远不可能是变量的词——v5.5.1 对照 Kotlin 完整关键字清单补全。
     * 之前漏掉 finally/until/downTo/step 等导致"未定义变量：使用了 finally、until..."误报。
     * 含：硬关键字 + 软关键字 + 修饰符关键字 + 区间关键字。
     * 注意：刻意不加 file/param/property/receiver/delegate（它们同时也是常见变量名，
     * 真未声明时应该报）。
     */
    private val NON_VAR_WORDS = setOf(
        // 硬关键字
        "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if",
        "in", "interface", "is", "null", "object", "package", "return", "super", "this",
        "throw", "true", "try", "typealias", "typeof", "val", "var", "when", "while",
        // 软关键字
        "by", "catch", "constructor", "field", "finally", "get", "import", "init", "set",
        "where", "it",
        // 修饰符关键字
        "abstract", "actual", "annotation", "companion", "const", "crossinline", "data",
        "expect", "external", "final", "infix", "inline", "inner", "internal", "lateinit",
        "noinline", "open", "operator", "out", "override", "private", "protected", "public",
        "reified", "sealed", "suspend", "tailrec", "vararg", "enum",
        // 区间/循环辅助关键字（0 until n / n downTo 0 / step 2）
        "until", "downTo", "step",
        // v5.8：全限定名的包根——android.graphics.RectF(...) 里的 android、java.util.X 里的 java
        // 都会被逐词扫描当成"未定义变量"（v5.7 真机截图实证）。它们后面跟的是 .，不是使用。
        "android", "androidx", "java", "javax", "kotlin", "kotlinx", "com", "org", "net",
        "io", "sun", "cn", "me", "dev"
    )

    /**
     * 审查一段模型输出。按开发模式走不同的检查集，避免"拿 Android 规则审 HTML"式的误判。
     * @param text 完整回复（含解释文字）
     * @param mode 当前开发模式（Android / Web / 聊天）
     */
    fun review(
        text: String,
        mode: DevMode = DevMode.KOTLIN,
        truncated: Boolean = false,
        userRequest: String = ""
    ): ReviewResult = review(text, mode, truncated, assumePointDefined = false, userRequest = userRequest)

    /**
     * [v7.1] B：细步跑偏检查入口。
     * @param rawSnippet 增量步骤"合成前"的本步原始输出。跑偏证据（class SnakeView : View、
     *   package、英文注释、占位托词）会在 mergeIncrementalStep 合成完整骨架的过程中被丢弃，
     *   所以必须拿原始片段单独审。非增量步骤传空字符串即可。
     * @param expectedClass 本步期望的类名（GameView / MainActivity）；空=不检查类名。
     */
    private fun driftCheck(
        rawSnippet: String,
        expectedClass: String,
        issues: MutableList<CodeIssue>
    ) {
        if (rawSnippet.isBlank()) return

        // 从原始输出里取代码（围栏内优先）
        val blocks = CodeBlockParser.parse(rawSnippet)
        val rawCode = if (blocks.isNotEmpty()) blocks.joinToString("\n") { it.code }
                      else rawSnippet.replace(Regex("^\\s*```[\\w+#.-]*\\s*"), "").replace(Regex("```\\s*$"), "")

        // expectedClass 为空 = 非分步全文件模式：允许 GameView+MainActivity 等多个类，
        // 跳过"新建/改名类""多余 package"（这些在非分步里是合法的），只跑通用跑偏检查。
        val fullFileMode = expectedClass.isBlank()

        // B/C：模型擅自新建/改名的类——截图第 7 步 class SnakeView : View 正是此类。
        // Point/Direction 是本任务合法的数据类，聚合步骤允许出现，排除掉。
        // [v7.5] 非分步全文件模式跳过（类名自由，由 A2 结构硬闸把关）。
        if (!fullFileMode) {
            val allowedClasses = setOf(expectedClass, "Point", "Direction", "MainActivity", "GameView")
            val declared = RE_CLASS_DECL_ANY.findAll(rawCode)
                .map { it.groupValues[1] }.toSet() - allowedClasses
            if (declared.isNotEmpty()) {
                issues += CodeIssue(
                    "本步新建/改名类",
                    "本步只允许输出「$expectedClass」的一个方法片段，你却声明了新类 ${declared.joinToString("、")}。" +
                        "不要 new 类、不要写 class 声明、不要改写父类，只输出一个 override fun / private fun 方法，App 会自动并入已有骨架。"
                )
            }
        }

        // B：把 GameView 换成普通 View（lockCanvas/unlockCanvasAndPost 会不存在）
        // [v7.5] 非分步若用了 SurfaceView 就不算换类；只看"有 lockCanvas 却无 SurfaceView"的硬伤。
        if (!fullFileMode && expectedClass == "GameView" && RE_PLAIN_VIEW_PARENT.containsMatchIn(rawCode) &&
            !rawCode.contains("SurfaceView", ignoreCase = true)
        ) {
            issues += CodeIssue(
                "擅改父类为 View",
                "GameView 必须继承 SurfaceView 并实现 SurfaceHolder.Callback，不能用普通 View——" +
                    "普通 View 没有 lockCanvas()/unlockCanvasAndPost()，渲染循环会编译失败。请沿用骨架里的 SurfaceView。"
            )
        }

        // B：方法片段里不应出现 package 声明（非分步全文件模式允许 package）
        if (!fullFileMode && RE_PACKAGE_DECL.containsMatchIn(rawCode)) {
            issues += CodeIssue(
                "本步多余 package",
                "本步只输出一个方法片段，不要写 package 声明，也不要写 import——这些在骨架里已存在。"
            )
        }

        // B：占位/框架托词——"为满足步骤要求保留的框架结构，实际需在此处实现……"
        if (RE_PLACEHOLDER_DRIFT.containsMatchIn(rawCode)) {
            issues += CodeIssue(
                "本步占位未实现",
                "本步出现了「占位/框架结构/此处省略/代码示例」等字样，说明没写真实实现。" +
                    "请写出能真正运行的 Kotlin 语句，不要只留框架或说明文字。"
            )
        }

        // B：英文注释串台（≥2 行）
        val enComments = RE_ENGLISH_LINE_COMMENT.findAll(rawCode).count()
        if (enComments >= 2) {
            issues += CodeIssue(
                "代码注释串台",
                "本步出现 $enComments 行英文注释，请用中文注释或删掉注释，只保留 Kotlin 代码。"
            )
        }
    }

    /**
     * [v7.5] A2：非分步（stepStage==0）的完整文件结构硬闸。
     * 图65636：分步关时，一份只有残缺 move/indexOf/onTouch、缺类声明与生命周期的
     * 代码片段竟"审查通过"。分步模式的完整性由 stepCompletenessCheck 逐步把关，
     * 非分步没有这道闸，必须在这里补：当代码意图明显是"自定义 SurfaceView 游戏"
     * （出现 SurfaceView/lockCanvas/Canvas 绘制之一）时，要求核心结构齐全，缺一 blocker。
     * 只针对游戏类意图，纯工具/算法/Activity 片段不强制，避免误伤其它需求。
     */
    private fun fullFileStructureCheck(code: String, issues: MutableList<CodeIssue>, userRequest: String = "") {
        // [v12.3] 关键修复：这道闸的本意是拦「残缺的游戏代码」，不是把任何用 Canvas 的代码都当游戏。
        // 必须以用户原始需求为准——只有明确要游戏/动画时才套 SurfaceView 骨架。
        // 记事本/计算器/自绘 UI 等需求即便用了 Canvas，也不该被误判成游戏骨架不完整。
        // userRequest 为空时（兼容旧调用）退回到强特征判断：必须同时出现 SurfaceView 类声明
        // 与渲染循环，才认为是游戏，避免单凭一个 Canvas 单词误伤。
        val explicitGame = IntentRouter.isGameRequest(userRequest)
        if (userRequest.isNotBlank() && !explicitGame) return  // 明确不是游戏需求 → 跳过
        val hasSurfaceViewClass = Regex("""class\s+\w+\s*:\s*[^\{\n]*SurfaceView""", RegexOption.IGNORE_CASE)
            .containsMatchIn(code)
        val hasRenderLoop = code.contains("lockCanvas", ignoreCase = true) ||
            Regex("""fun\s+run\s*\(|while\s*\(""").containsMatchIn(code)
        val gameIntent = if (explicitGame)
            (hasSurfaceViewClass || code.contains("SurfaceView", ignoreCase = true))
        else
            (hasSurfaceViewClass && hasRenderLoop)
        if (!gameIntent) return  // 非游戏类需求（工具类/算法/纯 Activity/自绘 UI）不强制完整骨架

        val hasViewClass = Regex("""class\s+\w+\s*:\s*[^\{\n]*SurfaceView""", RegexOption.IGNORE_CASE)
            .containsMatchIn(code)
        val hasCallback = code.contains("addCallback", ignoreCase = true)
        val hasCreated = Regex("""fun\s+surfaceCreated\s*\(""").containsMatchIn(code)
        val hasDestroyed = Regex("""fun\s+surfaceDestroyed\s*\(""").containsMatchIn(code)
        val hasLoop = Regex("""fun\s+run\s*\(|while\s*\(|fun\s+onDraw\s*\(""").containsMatchIn(code)
        val hasDraw = Regex("""fun\s+draw\s*\(|drawRect\s*\(|drawCircle\s*\(|drawText\s*\(|onDraw\s*\(""")
            .containsMatchIn(code)

        val missing = mutableListOf<String>()
        if (!hasViewClass) missing += "继承 SurfaceView 的 GameView 类声明"
        if (!hasCallback) missing += "init 块里的 holder.addCallback(this)"
        if (!hasCreated) missing += "surfaceCreated() 生命周期回调"
        if (!hasDestroyed) missing += "surfaceDestroyed() 生命周期回调"
        if (!hasLoop) missing += "run()/while 渲染循环或 onDraw()"
        if (!hasDraw) missing += "drawRect/drawCircle 等实际绘制代码"

        if (missing.isNotEmpty()) {
            issues += CodeIssue(
                "游戏骨架不完整",
                "这份代码看起来是自定义 SurfaceView 游戏，但缺少核心结构：${missing.joinToString("、")}。" +
                    "一次生成整份游戏时，必须包含完整的 GameView 类（继承 SurfaceView + 实现 SurfaceHolder.Callback）、" +
                    "init 里 addCallback、surfaceCreated/surfaceDestroyed 回调、run() 渲染循环和 draw 绘制。" +
                    "建议打开顶部的「分步」开关，用 4 步档逐段生成，成功率更高。"
            )
        }
    }

    /**
     * [v12.5] 反向拦截：非游戏需求却输出了贪吃蛇/游戏代码（用户要记事本，模型吐 Snake/Food）。
     *
     * v12.3 的修复只保证了「记事本代码别被误判成游戏骨架不完整」，副作用是真正的
     * 游戏代码也跳过了全部游戏相关检查、畅通无阻。这里补上缺失的反向闸：
     * 用户明确不是游戏需求时，代码里若出现下列三类强特征中的至少两类，判 blocker 打回：
     *   ① 游戏专属类声明（只认 class 声明，模型在注释里复述禁令不算）
     *   ② SurfaceView + lockCanvas 渲染循环（普通自绘 UI 用 View.onDraw，不这么写）
     *   ③ SurfaceHolder 回调 / while(running) 渲染线程
     * 保守取 ≥2 类，避免把「自绘 UI」「手写板」等正常需求误伤。
     */
    private fun nonGameButGameCodeCheck(code: String, userRequest: String, issues: MutableList<CodeIssue>) {
        if (IntentRouter.isGameRequest(userRequest)) return

        val gameClass = Regex(
            """\b(?:data\s+)?class\s+(snake|food|apple|gameview|ground|brick|tetris|flappy|gameover|eatfood|randfood)\b""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(code)

        val surfaceRender = code.contains("SurfaceView", ignoreCase = true) &&
            code.contains("lockCanvas", ignoreCase = true)

        val gameLoop = code.contains("SurfaceHolder", ignoreCase = true) ||
            code.contains("addCallback", ignoreCase = true) ||
            Regex("""while\s*\(\s*running\s*\)""", RegexOption.IGNORE_CASE).containsMatchIn(code)

        if (listOf(gameClass, surfaceRender, gameLoop).count { it } >= 2) {
            issues += CodeIssue(
                "需求与代码不符（输出了游戏代码）",
                "用户要的是「${userRequest.take(40)}」，但代码里出现了贪吃蛇/游戏专属结构" +
                    "（Snake/Food/GameView 类声明、SurfaceView+lockCanvas 渲染循环、SurfaceHolder 回调等）。" +
                    "请丢弃游戏模板，严格按用户需求重写：记事本/计算器/列表等常规软件用 EditText、TextView、" +
                    "Button、LinearLayout、RecyclerView、SharedPreferences 实现，在 onCreate 里 setContentView；" +
                    "绝对不要写 SurfaceView、lockCanvas、GameView、Snake、Food 等游戏代码。",
                blocker = true
            )
        }
    }

    /** @param assumePointDefined 分步生成第 2/3 步：Point 由第 1 步提供，不再要求本稿重复定义 */
    /** @param priorCode 分步前几步已通过的代码——其中的类型/函数/变量声明视为已知，防跨文件误报 */
    /** @param stepStage 分步当前步号（1/2/3）；0=非分步。用于"本步内容完整性"检查——
     *  [v6.8] 此前审查器只查"有没有错"，不查"本步做没做完"，导致第 2 步只吐空壳类
     *  （零个方法）也显示"审查通过"，而认真写方法却有微小瑕疵的稿被判失败。空壳必须拦。 */
    fun review(
        text: String,
        mode: DevMode = DevMode.KOTLIN,
        truncated: Boolean = false,
        assumePointDefined: Boolean = false,
        priorCode: String = "",
        stepStage: Int = 0,
        /** [v7.0] 当前步骤必须出现的符号（来自 StepSpec.required）；空=沿用 1/2/3 步内置规则 */
        requiredSymbols: Set<String> = emptySet(),
        /** [v7.1] 增量步骤合成前的原始输出，用于跑偏硬闸（B）；非增量步传空 */
        rawSnippet: String = "",
        /** [v7.1] 本步期望类名，供跑偏硬闸比对；空=不检查 */
        expectedClass: String = "",
        /** [v12.3] 用户原始需求文本。仅当明确是游戏/动画需求时才跑 SurfaceView 游戏骨架检查，
         *  防止「记事本/软件」等需求因代码里出现 Canvas 就被误判成游戏骨架不完整。 */
        userRequest: String = ""
    ): ReviewResult {
        val blocks = CodeBlockParser.parse(text)
        // 只审代码块，避免把解释文字里的 "invalidate()" 之类误判成代码问题
        // [v6.4] 奇数个围栏时，最后一个 ``` 之后的尾段代码原先被 parse 整个丢掉：
        // 截图里 Data.kt 闭合、GameView.kt 被截断，审查器只看到干净的 Data.kt，
        // 于是 kotlinx.android.synthetic / 空方法体 / 未定义 Direction 全都没人管，
        // 3 稿只报一句「围栏未闭合」原地打转。现在把残段也并入内容检查范围。
        val tailCode = extractUnclosedTail(text)
        val code = (blocks.map { it.code } + listOfNotNull(tailCode)).joinToString("\n")
        val issues = mutableListOf<CodeIssue>()

        // ---- 结构完整性（v3.8 新增，v3.7 的最大漏洞：空输出被判定"审查通过"）----
        if (truncated) {
            // [v6.9] native 报非正常结束，但代码花括号已配平 = 内容其实写完了
            // （模型只是没吐 EOG 或末尾少个围栏）。这种情况放行并温和提示，
            // 不再当致命错误打回——打回只会让 3 稿浪费在同样的内容上。
            val structurallyComplete = code.isNotBlank() && isCodeStructurallyComplete(code)
            issues += CodeIssue(
                "输出截断",
                if (structurallyComplete)
                    "生成结束时状态不完美，但代码结构已完整，可直接使用（如有疑虑请自行核对末尾）"
                else
                    "生成没有正常遇到结束符（预算用尽或解码中断），这份内容不完整，需重新生成",
                blocker = !structurallyComplete
            )
        }
        if (code.isBlank()) {
            issues += CodeIssue(
                "无完整代码块",
                "输出里没有成对的 ``` 代码块（模型可能刚开头就停了）"
            )
        } else {
            val body = code.trim()
            if (body.length < 20) {
                issues += CodeIssue("输出过短", "代码只有 ${body.length} 个字符，明显不完整")
            }
            if (!hasModeKeyword(body, mode)) {
                issues += CodeIssue("缺少关键结构", "代码里没有出现 ${modeKeywordHint(mode)}")
            }
        }
        // 围栏数量必须是偶数，否则最后一段代码被截断。
        // v6.4：detail 不再写 "``` 出现 3 次"——三个反引号在气泡里渲染成一团符号，
        // 普通用户完全看不懂，改用自然语言描述现象。
        val fences = Regex("```").findAll(text).count()
        if (fences % 2 != 0) {
            // [v6.9] 只有"真的写一半断了"（花括号不配平）才算未写完。
            // 若结构已配平（调用方通常已先 normalizeForReview 补过围栏，这里仍兜底判断），
            // 只差一个结束标记属纯格式问题，降级为 warning，不再浪费一稿打回重写。
            val unclosedTail = extractUnclosedTail(text)
            val structurallyComplete = unclosedTail != null &&
                isCodeStructurallyComplete(unclosedTail)
            issues += CodeIssue(
                "代码块未写完",
                if (structurallyComplete)
                    "代码结构其实已写完，只是缺一个结束标记 ```（已自动补齐，可直接用）"
                else
                    "最后一段代码没写完就中断了（缺少代码块结束标记），内容不完整，请重新生成完整代码",
                blocker = !structurallyComplete
            )
        }

        // v4.8：代码块语言标记与内容串台——截图里把 Android 的 <activity> manifest
        // 塞进 ```html 代码块。按解析出的 lang 与内容特征交叉校验。
        blocks.forEach { block ->
            val lang = block.language.lowercase()
            val c = block.code
            when (mode) {
                DevMode.KOTLIN -> {
                    if ((lang == "html" || lang == "javascript" || lang == "js") &&
                        (RE_ANDROID_MANIFEST.containsMatchIn(c) || c.contains("import android", ignoreCase = true))) {
                        issues += CodeIssue(
                            "代码块标记错",
                            "一个标着 ```$lang 的代码块里却是 Android 的 Activity/AndroidManifest 内容。请把 Android 代码放进 ```kotlin，不要用 html 标记"
                        )
                    }
                }
                DevMode.WEB -> {
                    if (lang == "kotlin" || lang == "kt" || c.contains("import android", ignoreCase = true)) {
                        issues += CodeIssue("代码块标记错", "Web 模式里出现了标着 ```$lang 的 Android/Kotlin 代码块")
                    }
                }
                DevMode.CHAT -> { /* 聊天模式不做代码标记校验 */ }
            }
        }

        // ---- 模式专属语法检查（只在有代码时做）----
        if (code.isNotBlank()) {
            when (mode) {
                DevMode.KOTLIN -> {
                    // 语法正确性由端侧 kotlinc 真编译兜底，这里只查契约（包名/主类/R 资源禁用），
                    // Kotlin 静态规则不跑避免误报；另查 lateinit 声明未赋值（运行时必崩）。
                    // [v12.18.1] 入口契约（package + MainActivity）只对"本稿就应是完整可编译
                    // 单文件"的稿生效：非分步全文件（stepStage==0）或分步最后一步
                    // （requiredSymbols 点名 MainActivity）。向导 4 步的第 1~3 步按设计只输出
                    // 数据类/视图类/方法片段，且步骤指令明确"不要写任何 Activity"——旧版对
                    // 每稿都查包名+主类，必然 blocker，Kotlin 向导每步都"直接审查未通过"、
                    // 自动拆解中止（真机截图 v12.18.0 实证：第 1 步 data class Note 被
                    // 「缺少固定包名+缺少主类」打死 3 稿）。
                    val enforceEntryContract = stepStage == 0 ||
                        requiredSymbols.any { it.equals("MainActivity", ignoreCase = true) }
                    if (enforceEntryContract) {
                        if (!code.contains("package com.example.webapp")) {
                            issues += CodeIssue("缺少固定包名", "Kotlin 模式必须用 package com.example.webapp（对齐端侧编译壳）")
                        }
                        if (!Regex("""class\s+MainActivity\b""").containsMatchIn(code)) {
                            issues += CodeIssue("缺少主类", "必须定义 class MainActivity : Activity()")
                        }
                    }
                    // [v14.6] 反向约束废弃：代码交给 Termux 完整 Android 工程编译（有 aapt2 资源表、
                    // 有 viewBinding），R 资源与 ViewBinding 都合法。保留规则名作为软提示，但不再阻塞打回。
                    if (Regex("""\bR\.(id|layout|string|drawable)\b""").containsMatchIn(code)) {
                        issues += CodeIssue("引用了 R 资源", "Termux 完整工程会自动补资源桩，R 引用可用", blocker = false)
                    }
                    if (code.contains("ViewBinding")) {
                        issues += CodeIssue("引用了 ViewBinding", "Termux 完整工程已开启 viewBinding，可用", blocker = false)
                    }
                    lateinitUninitializedCheck(code, issues)
                }
                DevMode.WEB -> webChecks(code, issues)
                DevMode.CHAT -> { /* 聊天模式不审代码 */ }
            }
        }

        // [v7.5] A1：跑偏硬闸扩展到非分步模式。
        // 细步：审"合成前的原始片段"；非分步：直接审完整输出（rawSnippet 此时=text）。
        // expectedClass 为空（非分步）时 driftCheck 只跑通用的占位/英文注释检查，
        // 跳过类名/父类检查（非分步本来就允许 GameView + MainActivity 等多个类）。
        if (mode == DevMode.KOTLIN && rawSnippet.isNotBlank()) {
            driftCheck(rawSnippet, expectedClass, issues)
        }

        // [v7.5] A2：非分步结构完整性硬闸。
        // 图65636 证据：分步关时一份只有残缺 move/indexOf/onTouch、缺类声明/生命周期/
        // 渲染循环/数据类的代码竟"审查通过"。分步模式由 stepCompletenessCheck 守完整性，
        // 非分步必须自己补一道：声明了 SurfaceView 游戏类却缺核心结构 → blocker。
        if (stepStage == 0 && mode == DevMode.KOTLIN && code.isNotBlank()) {
            fullFileStructureCheck(code, issues, userRequest)
            // [v12.5] 反向闸：非游戏需求（记事本/软件/工具）却吐出贪吃蛇代码 → 整稿打回
            if (userRequest.isNotBlank()) nonGameButGameCodeCheck(code, userRequest, issues)
        }

        // [v6.8] 步骤内容完整性：本步该写的东西写了没有。
        // 与"有没有错"互补——空壳类没有语法错误，但没完成本步任务，必须拦。
        if (stepStage > 0 && mode == DevMode.KOTLIN && code.isNotBlank()) {
            stepCompletenessCheck(code, stepStage, issues, requiredSymbols)
        }
        return ReviewResult(issues)
    }

    /**
     * [v6.8] 分步内容完整性检查：第 2 步必须把 GameView 的 6 个方法写全，
     * 第 1 步只写骨架、第 3 步只挂 Activity。防止"零方法的空壳类审查通过"。
     * 这里只在明确是分步（stepStage>0）时跑，避免误伤一次性完整生成。
     */
    private fun stepCompletenessCheck(
        code: String, stepStage: Int, issues: MutableList<CodeIssue>,
        requiredSymbols: Set<String> = emptySet()
    ) {
        // [v7.2] 方案3：骨架步禁止项检查（warning 兜底，不阻塞）。
        // specSkeleton 要求骨架只写 import + 类型定义 + 类头 + 字段，不该有 init/fun。
        // 放在 requiredSymbols 分支之前——8 步档骨架步 requiredSymbols 非空会提前 return。
        // 方案2已机械剥离 init，这里再兜一层 fun 方法，避免"无声通过"。
        if (stepStage == 1 && code.isNotBlank()) {
            if (Regex("""\binit\s*\{""").containsMatchIn(code)) {
                issues += CodeIssue(
                    "骨架含多余init", "第1步只写类头与字段，不要写 init 块——init 由第2步负责",
                    blocker = false
                )
            }
            if (Regex("""\bfun\s+\w+\s*\(""").containsMatchIn(code)) {
                issues += CodeIssue(
                    "骨架含多余方法", "第1步只写类头与字段，不要写 fun 方法——方法由后续步骤逐个添加",
                    blocker = false
                )
            }
        }
        // [v7.0] 细粒度分步：步骤数可变（3/8/20），用本步声明的必须符号检查，
        // 不再写死 1/2/3 步。符号用"包含匹配"（忽略大小写），容忍模型少个空格。
        if (requiredSymbols.isNotEmpty()) {
            val lower = code.lowercase()
            val missing = requiredSymbols.filterNot { lower.contains(it.lowercase()) }
            if (missing.isNotEmpty()) {
                issues += CodeIssue(
                    "第${stepStage}步内容缺失",
                    "本步必须写出：${missing.joinToString("、")}。当前代码里没找到，请补上后再提交"
                )
            }
            return
        }
        when (stepStage) {
            1 -> {
                // 第 1 步：Point 定义 + GameView 类头 + 字段即可，不强制方法
                if (!RE_POINT_DEF.containsMatchIn(code) && !Regex("""data\s+class\s+Point\b""").containsMatchIn(code)) {
                    issues += CodeIssue(
                        "第1步内容缺失",
                        "本步要写数据类 data class Point(val x: Int, val y: Int)，代码里没有找到"
                    )
                }
                if (!Regex("""class\s+GameView\b""").containsMatchIn(code)) {
                    issues += CodeIssue(
                        "第1步内容缺失",
                        "本步要写 GameView 的类头与字段声明，代码里没有找到 class GameView"
                    )
                }
            }
            2 -> {
                // 第 2 步：必须把 GameView 的回调与核心方法写全。空壳类（零方法）正是截图里"审查通过"的废品。
                val required = mapOf(
                    "surfaceCreated" to "启动渲染线程",
                    "surfaceDestroyed" to "停止渲染线程并 join",
                    "run" to "while(running) 渲染循环 + lockCanvas 绘制",
                    "onTouchEvent" to "判断滑动方向",
                    "moveSnake" to "真实更新蛇身坐标",
                    "draw" to "用 canvas.drawXXX 画出蛇/食物/分数"
                )
                val declaredFuns = RE_FUN_DECL.findAll(code).map { it.groupValues[1] }.toSet()
                val missing = required.filterKeys { it !in declaredFuns }
                if (missing.isNotEmpty()) {
                    val list = missing.entries.joinToString("、") { "${it.key}（${it.value}）" }
                    issues += CodeIssue(
                        "第2步方法不全",
                        "GameView 还缺这些必须实现的方法：$list。上一稿只有类头和字段、一个方法都没写，" +
                            "这种空壳不算完成本步；请保留第 1 步的骨架，把上述方法逐个写出真实实现"
                    )
                }
            }
            3 -> {
                // 第 3 步：只挂 Activity。必须有 Activity 子类 + onCreate + setContentView
                if (!RE_ACTIVITY_DECL.containsMatchIn(code)) {
                    issues += CodeIssue(
                        "第3步内容缺失",
                        "本步要写 MainActivity : Activity()，代码里没有找到 Activity 子类声明"
                    )
                }
                if (!RE_ON_CREATE.containsMatchIn(code)) {
                    issues += CodeIssue(
                        "第3步内容缺失",
                        "MainActivity 里没有 override fun onCreate"
                    )
                }
                if (!RE_ADD_VIEW.containsMatchIn(code)) {
                    issues += CodeIssue(
                        "第3步内容缺失",
                        "onCreate 里没有 setContentView(GameView(this))，界面没有挂载"
                    )
                }
            }
        }
    }

    /**
     * [v6.4] 提取最后一个未闭合围栏之后的残缺代码，让它也参与 androidChecks/webChecks。
     * 偶数个围栏（正常闭合）返回 null；奇数个围栏时跳过围栏行本身的语言标记，
     * 返回其后到文末的内容。截断稿里最要命的幻觉 import 与废弃 API 常在这一段。
     */
    private fun extractUnclosedTail(text: String): String? {
        val fenceCount = Regex("```").findAll(text).count()
        if (fenceCount % 2 == 0) return null
        val lastFence = text.lastIndexOf("```")
        if (lastFence < 0) return null
        val lineEnd = text.indexOf('\n', lastFence)
        val tail = if (lineEnd >= 0) text.substring(lineEnd + 1) else ""
        return tail.takeIf { it.isNotBlank() }
    }

    private val RE_KOTLIN_KW = Regex("""\b(class|fun|import|val|var|object|interface)\b""")
    private val RE_WEB_KW = Regex("""<!DOCTYPE|<html|<script|\bfunction\b|\bconst\b""", RegexOption.IGNORE_CASE)
    private val RE_JAVA_KW = Regex("""\b(class|public|import|void|protected|extends)\b""")

    private fun hasModeKeyword(code: String, mode: DevMode): Boolean = when (mode) {
        DevMode.KOTLIN -> RE_KOTLIN_KW.containsMatchIn(code)
        DevMode.WEB -> RE_WEB_KW.containsMatchIn(code)
        DevMode.CHAT -> false
    }

    private fun modeKeywordHint(mode: DevMode): String =         when (mode) {
            DevMode.KOTLIN -> "class / fun / import / val 等 Kotlin 关键字"
            DevMode.WEB -> "<html> / <script> / function 等 HTML+JS 结构"
            DevMode.CHAT -> "自然语言文本"
        }

    /** Android 模式：Java 语法、废弃 API、主线程死循环、类型未定义、UI 线程约束、View 未挂载 */
    private fun androidChecks(
        code: String,
        issues: MutableList<CodeIssue>,
        assumePointDefined: Boolean = false,
        priorCode: String = ""
    ) {
        val isKotlin = code.contains("fun ") || code.contains("val ") || code.contains("import ")

        if (RE_JAVA_SYNTAX.containsMatchIn(code)) {
            issues += CodeIssue(
                "Java 语法混入",
                "代码里出现 Java 语法（extends / @Override / public static / void / new Xxx( 等），禁止 Java，必须整段重写为 Kotlin"
            )
        }

        if (RE_KOTLINX.containsMatchIn(code)) {
            issues += CodeIssue(
                "废弃 API",
                "代码里出现了 kotlinx.android.synthetic，必须整段重写为 findViewById 或 ViewBinding"
            )
        }

        // [v6.6] 真机截图里出现过 override fun onSurfaceCreated(holder, buf)：
        // SurfaceHolder.Callback 没有这个方法，Kotlin 编译报 "overrides nothing"。
        // 这类错误以前不在检查范围，截断稿只报格式问题就放过了。
        RE_BAD_SURFACE_OVERRIDE.find(code)?.let { m ->
            issues += CodeIssue(
                "回调名写错",
                "SurfaceHolder.Callback 的三个回调是 surfaceCreated(holder: SurfaceHolder)、" +
                    "surfaceChanged(holder, format, width, height)、surfaceDestroyed(holder)，" +
                    "没有 ${m.groupValues[1]}；写成 override fun ${m.groupValues[1]} 会报 " +
                    "\"overrides nothing\" 编译失败，必须改名并去掉多余的 buf 参数"
            )
        }

        if (isKotlin && RE_WHILE_TRUE.containsMatchIn(code)) {
            // 有 while(true) 却看不到任何异步/线程载体，或循环直接写在生命周期回调里
            val hasAsync = RE_ASYNC.containsMatchIn(code)
            val inUiCallback = RE_UI_ENTRY.containsMatchIn(code)
            if (!hasAsync || inUiCallback) {
                issues += CodeIssue(
                    "主线程死循环",
                    "检测到 while(true) 且没有独立 Thread/Runnable 承载，会阻塞 UI 线程"
                )
            }
        }

        if (RE_POINT_USE.containsMatchIn(code) && !assumePointDefined &&
            !RE_POINT_DEF.containsMatchIn(code) && !RE_POINT_DEF.containsMatchIn(priorCode)) {
            issues += CodeIssue(
                "未定义类型",
                "使用了 Point 类型（如 ArrayList<Point> / Point(...)），但代码里没有 data class Point 定义，必须补上定义或改用 android.graphics.Point"
                // v5.3：升级为 blocker——真缺失是编译错误，warning 放行会让用户拿到不可编译的代码
            )
        }

        // [v6.7] Point 参数个数：截图里 data class 只有 (x, y)，却写了 Point(100, 50, 150)。
        // 这是 Kotlin 的 too many arguments，编译必失败，以前完全没查。
        val pointDecl = RE_POINT_DECL.find(code)
        if (pointDecl != null) {
            val expected = splitTopLevel(pointDecl.groupValues[1]).count { it.isNotBlank() }
            var arityReported = false
            RE_POINT_CALL.findAll(code).forEach { m ->
                if (!arityReported && m.range.first > pointDecl.range.last) {
                    val actual = splitTopLevel(m.groupValues[1]).count { it.isNotBlank() }
                    if (actual > 0 && actual != expected) {
                        arityReported = true
                        issues += CodeIssue(
                            "参数个数不匹配",
                            "data class Point 只声明了 $expected 个参数" +
                                "（${pointDecl.groupValues[1].trim()}），这里却传了 $actual 个：" +
                                "Point(${m.groupValues[1].trim()})，编译会报 too many arguments"
                        )
                    }
                }
            }
        }

        // [v7.5] B1：Canvas SDK API 参数个数校验（drawCircle 缺 paint、drawRect 幻觉重载）
        sdkApiArityCheck(code, issues)

        // [v6.7] 属性类型未定义：截图里的 private var direction: Direction 从没定义过
        // Direction，编译报 unresolved reference，但上一版审查仍放行。
        val declaredTypes = buildSet {
            RE_TYPE_DECL.findAll(code).forEach { add(it.groupValues[1]) }
            RE_TYPE_DECL.findAll(priorCode).forEach { add(it.groupValues[1]) }
            RE_IMPORT.findAll(code).forEach { add(it.groupValues[1].substringAfterLast('.')) }
        }
        val unknownTypes = RE_PROP_TYPE.findAll(code)
            .map { it.groupValues[1] }
            .filter { it !in KNOWN_TYPES && it !in declaredTypes }
            .distinct()
            .take(2)
            .toList()
        unknownTypes.forEach { t ->
            issues += CodeIssue(
                "未定义类型",
                "属性类型 $t 在本稿和前面步骤里都没有定义，也没有对应 import，" +
                    "编译会报 unresolved reference: $t；请补上 enum class / data class 定义或改用已有类型"
            )
        }

        // [v6.7] onCreate 写进 GameView：截图第 2 步的 GameView 里出现 override fun onCreate，
        // 非 Activity 子类没有这个方法，Kotlin 报 overrides nothing。
        if (RE_OVERRIDE_ON_CREATE.containsMatchIn(code) && !RE_ACTIVITY_DECL.containsMatchIn(code)) {
            issues += CodeIssue(
                "生命周期放错类",
                "代码里出现 override fun onCreate，但没有声明 Activity/AppCompatActivity 子类。" +
                    "GameView 里写 onCreate 会报 overrides nothing；Activity 代码应放到第 3 步"
            )
        }

        // v4.6 防缝合怪：Activity 类体内出现 postInvalidate/Paint/onDraw → 直接拦截
        extractActivityBodies(code).forEach { body ->
            if (RE_VIEW_CODE.containsMatchIn(body)) {
                issues += CodeIssue(
                    "Activity 与 View 混淆",
                    "Activity 中出现了 View 的代码（postInvalidate / Paint / onDraw），建议拆出继承 View 的独立类",
                    blocker = false
                )
            }
        }
        // v4.6 方法约束：声明了 Activity 类就必须有 onCreate
        if (RE_ACTIVITY_DECL.containsMatchIn(code) && !RE_ON_CREATE.containsMatchIn(code)) {
            issues += CodeIssue(
                "缺少 onCreate",
                "代码声明了 Activity 子类，但没有 override fun onCreate，请检查生命周期入口",
                blocker = false
            )
        }

        // Thread.sleep 出现在没有任何线程载体的代码里 = 阻塞主线程
        if (isKotlin && RE_SLEEP.containsMatchIn(code) && !RE_THREAD_NEW.containsMatchIn(code)) {
            issues += CodeIssue("主线程阻塞", "直接调用了 Thread.sleep() 却没有创建独立 Thread，可能卡死 UI", blocker = false)
        }

        if (RE_INVALIDATE.containsMatchIn(code)) {
            issues += CodeIssue(
                "线程安全",
                "子线程刷新用了 invalidate()，应改为 postInvalidate()",
                mechanical = true
            )
        }

        // 自定义 View 只 new 不挂载：只在 Activity 文件里判，且整份代码完全没有
        // addView/setContentView 时才算违规——避免把「XML 里已声明」误判成没挂载。
        if (code.contains("AppCompatActivity") || code.contains(": Activity")) {
            val created = RE_VIEW_NEW.find(code)?.groupValues?.get(1)
            if (created != null && !RE_ADD_VIEW.containsMatchIn(code)) {
                issues += CodeIssue(
                    "View 未挂载",
                    "Activity 里创建了 $created，但没看到 addView/setContentView，请检查界面是否已挂载",
                    blocker = false
                )
            }
        }

        // ---- v4.8 四类新检测（截图里"审查通过"的废码）----

        // ① 非 View 类用了 View 专属 API：截图里的 class Snake（普通类）写 paint + postInvalidate，
        //    普通类没有 postInvalidate() 方法，编译不过。只查"类体里用了 View API 且该类不是 View 子类"。
        extractClassBodies(code).forEach { (className, superClass, body) ->
            val isViewSubclass = superClass != null && RE_VIEW_SUBCLASS.containsMatchIn(superClass)
            if (!isViewSubclass && RE_VIEW_CODE.containsMatchIn(body)) {
                issues += CodeIssue(
                    "非 View 类用 View API",
                    "类 $className 不是 View 子类，却使用了 postInvalidate/Paint/onDraw，建议继承 View(context) 或移进独立 View 类",
                    blocker = false
                )
            }
        }

        // ② 调用未定义的方法：截图里 MainActivity 调 newGame() 却全文没定义。
        //    只查"自定义调用"（排除 android/系统 API 与 Kotlin 关键字），且本稿必须声明了类。
        if (RE_CLASS_DECL.containsMatchIn(code)) {
            // v4.9.9 修冤枉：import 进来的类名末段（android.graphics.Canvas → Canvas）
            val importedNames = RE_IMPORT.findAll(code)
                .map { it.groupValues[1].substringAfterLast('.') }.toSet()
            val declared = RE_FUN_DECL.findAll(code).map { it.groupValues[1] }.toSet() +
                // v4.9.8 修冤枉：宽松提取所有类型名（含单行 data class Point）——
                // RE_CLASS_DECL 要求 `{`，单行 data class 没有类体就漏掉。
                RE_TYPE_DECL.findAll(code).map { it.groupValues[1] }.toSet() +
                // 继承链/构造参数里的大写类型（SurfaceView / SurfaceHolder / Callback 等）
                RE_CLASS_DECL.findAll(code).mapNotNull { it.groupValues[2] }
                    .flatMap { RE_TYPE_TOKEN.findAll(it).map { m -> m.value } }.toSet() +
                // v4.9.9：SDK 内置类（java./kotlin./android./*）+ import 类名
                SDK_BUILTIN_CLASSES + importedNames +
                // v5.5：分步前几步已声明的类型/函数（如第 2 步的 GameView、第 1 步的 Point）
                (if (priorCode.isNotBlank())
                    RE_TYPE_DECL.findAll(priorCode).map { it.groupValues[1] }.toSet() +
                    RE_FUN_DECL.findAll(priorCode).map { it.groupValues[1] }.toSet()
                else emptySet())
            // Kotlin 关键字与标准库：catch/if 等后跟 ( 会被 RE_FUN_CALL 误抓，必须排除
            // [v12.10] 补 constructor/init/get/set——次构造函数 `constructor(x: Int)` 是合法 Kotlin，
            // 之前不在豁免表，真机被报"调用了 constructor 等函数"（截图 65902 实证）
            val kotlinKeywords = setOf(
                "catch", "finally", "try", "else", "do", "break", "continue",
                "is", "as", "in", "object", "when", "while", "if", "for",
                "super", "this", "return", "throw",
                "constructor", "init", "get", "set", "field", "suspend", "operator",
                "package", "import", "abstract", "open", "sealed", "inner", "enum"
            )
            val systemCalls = setOf(
                "if", "while", "for", "when", "return", "println", "print", "require", "check",
                "let", "also", "apply", "run", "with", "repeat", "todo", "super", "this",
                "setContentView", "findViewById", "start", "stop", "invalidate", "postInvalidate",
                "onCreate", "onDraw", "onResume", "onStart", "onPause", "onDestroy",
                "addView", "removeView", "sleep", "startActivity", "finish", "setData",
                "MutableList", "mutableListOf", "listOf", "arrayOf", "Intent", "Bundle",
                // [v6.0] Kotlin 标准库中缀/区间函数：截图实例 `调用了 until 等函数`——
                // 0 until n、n downTo 0 这类区间写法被当成未定义函数，属误报
                "until", "downTo", "step", "coerceIn", "coerceAtLeast", "coerceAtMost",
                "Paint", "Thread", "Log", "Math", "HashSet", "HashMap", "ArrayList",
                "setText", "getText", "setOnClickListener", "post", "postDelayed",
                // v4.8.2：SurfaceView 官方渲染架构的系统 API（Few-Shot 范例照抄用）
                "lockCanvas", "unlockCanvasAndPost", "addCallback", "drawColor", "drawCircle",
                "drawRect", "drawLine", "drawText", "join", "interrupt", "currentThread",
                "surfaceCreated", "surfaceChanged", "surfaceDestroyed", "onTouchEvent",
                "setColor", "setAntiAlias", "isAlive", "getHolder",
                // v5.3：升级为 blocker 后补全 Kotlin 标准库 / Canvas / Paint / View 常用方法，
                // 防止把合法调用误判成"未定义方法"导致冤枉打回
                "lazy", "error", "requireNotNull", "checkNotNull",
                "map", "mapIndexed", "mapNotNull", "filter", "filterNot", "filterNotNull",
                "forEach", "forEachIndexed", "flatMap", "fold", "reduce", "sum", "sumOf",
                "count", "any", "all", "none", "first", "firstOrNull", "last", "lastOrNull",
                "single", "find", "findLast", "take", "takeWhile", "takeLast", "drop",
                "dropWhile", "dropLast", "slice", "zip", "groupBy", "associate", "associateBy",
                "sorted", "sortedBy", "sortedByDescending", "sortedDescending", "reversed",
                "shuffled", "distinct", "distinctBy", "max", "min", "maxBy", "minBy",
                "maxOf", "minOf", "withIndex", "asSequence", "toList", "toMutableList",
                "toSet", "toMap", "toTypedArray", "toIntArray", "joinToString", "contains",
                "add", "addAll", "remove", "removeAt", "removeAll", "clear", "put", "get",
                "set", "getOrPut", "getOrDefault", "isEmpty", "isNotEmpty", "plus",
                "component1", "component2",
                "toInt", "toLong", "toFloat", "toDouble", "toString", "toChar", "trim",
                "trimEnd", "trimStart", "split", "replace", "substring", "substringBefore",
                "substringAfter", "substringBeforeLast", "substringAfterLast", "startsWith",
                "endsWith", "padStart", "padEnd", "lowercase", "uppercase", "lines",
                "coerceIn", "coerceAtLeast", "coerceAtMost", "roundToInt", "roundToLong",
                "abs", "pow", "format",
                "drawArc", "drawBitmap", "drawPath", "drawRoundRect", "drawOval", "drawPoint",
                "drawPoints", "drawPosText", "save", "restore", "rotate", "translate",
                "scale", "clipRect", "clipPath", "measureText", "reset", "setStyle",
                "setStrokeWidth", "setStrokeCap", "setTextSize", "setTypeface", "setAlpha",
                "setTextAlign",
                "getString", "requestLayout", "setBackgroundColor", "setVisibility",
                "setPadding", "setOnTouchListener", "setOnLongClickListener", "performClick",
                "getContext", "getWidth", "getHeight", "removeCallbacks", "animate",
                "delay", "withContext", "cancel", "currentTimeMillis", "nanoTime",
                "loadLibrary", "measure", "layout", "requestFocus", "setFormat", "addFlags",
                // v5.5.1：Kotlin 标准库顶层工厂/协程函数补全（裸调用，无接收者）
                "mapOf", "setOf", "mutableSetOf", "mutableMapOf", "emptyList", "emptySet",
                "emptyMap", "listOfNotNull", "arrayOfNulls", "intArrayOf", "longArrayOf",
                "floatArrayOf", "doubleArrayOf", "booleanArrayOf", "charArrayOf",
                "hashSetOf", "hashMapOf", "linkedMapOf", "runCatching", "yield",
                "ensureActive", "check", "measureTimeMillis", "measureNanoTime",
                // [v12.10] 协程与常用 Android 类构造名：importedNames 兜不住"漏 import"或
                // 顶层裸调用（如 launch/async），真机记事本代码被报"未定义"（截图 65902 实证）
                "launch", "async", "await", "awaitAll", "runBlocking", "withTimeout",
                "Dispatchers", "CoroutineScope", "Job", "Mutex", "Channel", "Flow",
                "EditText", "Button", "TextView", "LinearLayout", "FrameLayout",
                "RelativeLayout", "ConstraintLayout", "RecyclerView", "ImageView",
                "ScrollView", "HorizontalScrollView", "ViewPager", "ViewPager2", "CardView",
                "CheckBox", "RadioButton", "Switch", "ProgressBar", "SeekBar", "Toolbar",
                "FloatingActionButton", "Toast", "ArrayAdapter", "AlertDialog", "Builder",
                "Dialog", "Canvas", "Bitmap", "BitmapFactory", "Typeface", "Color",
                "Rect", "RectF", "PointF", "Handler", "Looper", "HandlerThread",
                "ValueAnimator", "ObjectAnimator", "AnimatorSet", "InputMethodManager",
                "ClipboardManager", "Vibrator", "WindowManager", "Uri", "View", "ViewGroup",
                "TextPaint", "GestureDetector", "ScaleGestureDetector", "Configuration",
                "DisplayMetrics", "TypedValue", "LayoutInflater", "Notification",
                "SharedPreferences", "Editor", "apply", "commit", "getInt", "putInt",
                "getString", "putString", "edit", "ComponentActivity", "AppCompatActivity"
            )
            val called = RE_FUN_CALL.findAll(code)
                .map { it.groupValues[1] }
                .filter { it !in declared && it !in systemCalls && it !in kotlinKeywords }
                .filter { it.length >= 3 && it.any { c -> c.isLowerCase() } }
                .distinct()
                .toList()
            if (called.isNotEmpty()) {
                issues += CodeIssue(
                    "调用未定义方法",
                    "调用了 ${called.take(4).joinToString("、")} 等函数，代码里没有对应的 fun 定义，也不属于 Kotlin 标准库/SDK，请定义该方法或改为正确调用",
                    // [v12.10] 从 blocker 降级为警告：白名单无法穷尽（真机记事本正常代码被报
                    // "constructor/未定义"打死 3 稿，截图 65902 实证）。误报远多于漏报，
                    // 不再整稿打回，仅提示。
                    blocker = false
                )
            }
        }

        // ③ 空方法体：截图里 startGame() 只有一行注释"启动游戏循环"，等于没实现。
        if (RE_FUN_DECL.containsMatchIn(code)) {
            val emptyFuns = RE_FUN_DECL.findAll(code).mapNotNull { m ->
                val name = m.groupValues[1]
                var i = m.range.last + 1
                while (i < code.length && code[i] != '{' && code[i] != '\n') i++
                if (i < code.length && code[i] == '{') {
                    var depth = 0; var end = -1
                    for (j in i until code.length) {
                        if (code[j] == '{') depth++
                        else if (code[j] == '}') { depth--; if (depth == 0) { end = j; break } }
                    }
                    if (end > i) {
                        val body = code.substring(i + 1, end)
                            .lines().map { it.trim() }
                            .filter { it.isNotEmpty() && !it.startsWith("//") && !it.startsWith("*") }
                        // v4.8.2：SurfaceHolder.Callback 的 surfaceChanged 官方允许空实现，
                        // 不算敷衍生成，豁免；其余方法空体仍拦截。
                        if (body.isEmpty() && name != "surfaceChanged") name else null
                    } else null
                } else null
            }.distinct().toList()
            if (emptyFuns.isNotEmpty()) {
                issues += CodeIssue(
                    "空方法体",
                    "方法 ${emptyFuns.take(4).joinToString("、")} 的函数体只有注释占位，必须写出真实实现（如 moveSnake 要真的修改坐标、draw 函数要真的调 canvas.drawXXX），禁止注释/TODO 占位"
                    // v5.3：升级为 blocker——空壳=核心逻辑缺失，warning 放行等于交给用户半成品
                )
            }
        }

        // [v6.9] 规则2：省略号/占位符检测。2.6B 常用 `// ...`「其他代码保持不变」
        // 蒙混过关，看似写全其实关键逻辑没写。这类PLACEHOLDER 一律 blocker。
        val placeholderRegex = Regex(
            """//\s*(\.\.\.|…)|/\*\s*(\.\.\.|…)\s*\*/|此处省略|其他代码保持不变|其余代码不变|省略其余|同上|代码同上|rest\s+of\s+the\s+code|etc\.\.\.""",
            RegexOption.IGNORE_CASE
        )
        if (placeholderRegex.containsMatchIn(code)) {
            val hits = placeholderRegex.findAll(code).take(3).map { it.value.trim() }.toSet()
            issues += CodeIssue(
                "存在省略占位",
                "代码里出现了 ${hits.joinToString("、")} 这类省略标记，实际逻辑没写出来。" +
                    "禁止省略——每个方法都要写完整实现，不要用占位符代替代码"
            )
        }

        // ④ v5.3 Pair 传参：把 `a to b`（Pair）塞进自定义 data class 的构造/泛型参数里。
        //    截图实例：mutableListOf<Point>(1 to 10)，Point(val x, val y) 收不了 Pair，编译不过。
        val dataClassNames = RE_DATA_CLASS_FULL.findAll(code).map { it.groupValues[1] }.toSet()
        if (dataClassNames.isNotEmpty()) {
            val offenders = detectPairArgs(code, dataClassNames)
            if (offenders.isNotEmpty()) {
                issues += CodeIssue(
                    "Pair 传参",
                    "${offenders.take(3).joinToString("、")} 的构造参数是独立标量（如 x、y），调用处却传了 `a to b`（Pair）。" +
                        "应写成逗号分隔的多参数（如 Point(1, 10)），不要用 `to`"
                )
            }
        }

        // ⑤ v5.3 未定义变量（保守版）：只标记"从未声明过、又不像 SDK 调用"的裸标识符。
        //    截图实例：when (eventACTION) —— eventACTION 从未声明，编译不过。
        val undef = undefinedVariables(code, priorCode)
        if (undef.isNotEmpty()) {
            issues += CodeIssue(
                "未定义变量",
                "使用了 ${undef.take(4).joinToString("、")}，代码里没有任何 val/var/参数声明，请检查是否拼错（如把 event.action 写成 eventACTION）或漏写声明",
                // [v12.10] 同"调用未定义方法"：降级为警告，不再整稿打回
                blocker = false
            )
        }
    }

    /** v4.8：提取所有类的 (类名, 父类继承文本, 类体)，用于判断 API 用法与类职责是否匹配 */
    private fun extractClassBodies(code: String): List<Triple<String, String?, String>> {
        val result = mutableListOf<Triple<String, String?, String>>()
        for (m in RE_CLASS_DECL.findAll(code)) {
            val name = m.groupValues[1]
            val superClass = m.groupValues[2].trim()
            var depth = 0; var start = -1
            for (i in m.range.last until code.length) {
                when (code[i]) {
                    '{' -> { depth++; if (start < 0) start = i }
                    '}' -> { depth--; if (depth == 0 && start >= 0) { result.add(Triple(name, superClass, code.substring(start + 1, i))); break } }
                }
            }
        }
        return result
    }

    /**
     * v5.3：Pair 传参检测——找出所有把 `a to b` 写进 data class 参数位置的调用。
     * 覆盖两种形态：Point(1 to 10) 直接构造、mutableListOf<Point>(1 to 10) 泛型列表。
     * 先剥离字符串/注释再扫描，防止范例文字误触发。
     */
    private fun detectPairArgs(code: String, dataClassNames: Set<String>): List<String> {
        val stripped = RE_BLOCK_COMMENT.replace(RE_LINE_COMMENT.replace(RE_STR_LIT.replace(code, "\"\""), ""), "")
        val offenders = mutableListOf<String>()
        for (name in dataClassNames) {
            var idx = stripped.indexOf(name)
            while (idx >= 0) {
                val after = idx + name.length
                val prevOk = idx == 0 || (!stripped[idx - 1].isLetterOrDigit() && stripped[idx - 1] != '_')
                val nextOk = after >= stripped.length || (!stripped[after].isLetterOrDigit() && stripped[after] != '_')
                if (prevOk && nextOk && after < stripped.length) {
                    var parenStart = -1
                    when (stripped[after]) {
                        '(' -> parenStart = after
                        '<' -> {                       // 泛型：Point> 形式找配对的 > 后面的 (
                            var depth = 0; var j = after
                            while (j < stripped.length && stripped[j] != '\n') {
                                when (stripped[j]) {
                                    '<' -> depth++
                                    '>' -> { depth--; if (depth == 0) break }
                                }
                                j++
                            }
                            if (j + 1 < stripped.length && stripped[j + 1] == '(') parenStart = j + 1
                        }
                        '>' -> {                       // listOf<Point>(1 to 10)：名字后紧跟 >
                            var j = after
                            while (j < stripped.length && stripped[j] != '\n' && stripped[j] != '(') j++
                            if (j < stripped.length && stripped[j] == '(') parenStart = j
                        }
                    }
                    if (parenStart >= 0) {
                        var d = 0; var k = parenStart; var end = -1
                        while (k < stripped.length) {
                            when (stripped[k]) {
                                '(' -> d++
                                ')' -> { d--; if (d == 0) { end = k; break } }
                            }
                            k++
                        }
                        if (end > parenStart && RE_PAIR_ARG.containsMatchIn(stripped.substring(parenStart + 1, end)) &&
                            name !in offenders) offenders += name
                    }
                }
                idx = stripped.indexOf(name, idx + 1)
            }
        }
        return offenders
    }

    /**
     * v5.3：未定义变量检测（保守版）。收集全部声明位置（val/var、解构、函数与类构造参数、
     * for 变量、lambda 参数），再扫描裸标识符；成员访问、函数调用、声明位、隐式接收者
     * 属性全部豁免，尽量做到"报了就真是错的"。
     */
    private fun undefinedVariables(code: String, priorCode: String = ""): List<String> {
        val stripped = RE_BLOCK_COMMENT.replace(RE_LINE_COMMENT.replace(RE_STR_LIT.replace(code, "\"\""), ""), "")
        // v5.5：前几步已通过的代码里的 val/var 也算已知声明（跨文件引用合法：同包顶层属性）
        val declSource = if (priorCode.isNotBlank()) {
            val priorStripped = RE_BLOCK_COMMENT.replace(RE_LINE_COMMENT.replace(RE_STR_LIT.replace(priorCode, "\"\""), ""), "")
            priorStripped + "\n" + stripped
        } else stripped
        val declared = mutableSetOf<String>()
        RE_VAR_DECL.findAll(declSource).forEach { declared += it.groupValues[1] }
        // 解构声明：val (x, y) = ...
        Regex("""\b(?:val|var)\s*\(([\w,\s]+)\)""").findAll(declSource).forEach { m ->
            m.groupValues[1].split(',').forEach { declared += it.trim() }
        }
        // for 解构：for ((x, y) in snake)
        Regex("""\bfor\s*\(\s*\(([\w,\s]+)\)\s+in\b""").findAll(declSource).forEach { m ->
            m.groupValues[1].split(',').forEach { declared += it.trim() }
        }
        // lambda 解构：{ (x, y) -> ... }
        Regex("""\{\s*\(([\w,\s]+)\)\s*->""").findAll(declSource).forEach { m ->
            m.groupValues[1].split(',').forEach { declared += it.trim() }
        }
        // 次构造函数：constructor(context: Context)
        Regex("""\bconstructor\s*\(([^)]*)\)""").findAll(declSource).forEach { m ->
            m.groupValues[1].split(',').forEach { p ->
                val name = p.substringBefore(':').trim()
                if (name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '_' }) declared += name
            }
        }
        // 函数参数 / 类构造参数：fun f(event: MotionEvent) / class GameView(context: Context)
        Regex("""\b(?:fun|class|object|interface)\s+\w+[^\n(]*\(([^)]*)\)""").findAll(declSource).forEach { m ->
            m.groupValues[1].split(',').forEach { p ->
                val name = p.substringBefore(':').trim()
                if (name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '_' }) declared += name
            }
        }
        // for 循环变量：for (i in ...) / for ((x, y) in ...) 的解构由上面覆盖
        Regex("""\bfor\s*\(([\w,\s]+)\s+in\b""").findAll(declSource).forEach { m ->
            m.groupValues[1].split(',').forEach { declared += it.trim() }
        }
        // lambda 显式参数：{ dx, dy -> ... }
        Regex("""\{\s*([\w,\s]+)\s*->""").findAll(declSource).forEach { m ->
            m.groupValues[1].split(',').forEach { declared += it.trim() }
        }
        declared += IMPLICIT_MEMBERS

        // [v7.0] 与方法调用白名单对齐：post/run/apply/let 等标准库高阶函数
        // 在"调用未定义方法"规则里被豁免，却在"未定义变量"里被误报（截图实证：
        // post、run 同时出现在两个清单里，自相矛盾）。这里统一豁免。
        val fnCallWords = setOf(
            "let", "also", "apply", "run", "with", "repeat", "takeIf", "takeUnless",
            "post", "postDelayed", "invalidate", "postInvalidate", "start", "stop",
            "join", "interrupt", "sleep", "add", "remove", "clear", "addCallback",
            "lockCanvas", "unlockCanvasAndPost", "drawColor", "drawRect", "drawCircle",
            "drawLine", "drawText", "isAlive", "getHolder", "moveSnake", "reset"
        )
        val undefined = mutableListOf<String>()
        for (m in RE_WORD.findAll(stripped)) {
            val name = m.value
            if (name in declared || name in NON_VAR_WORDS || name in DECL_KEYWORDS ||
                name in fnCallWords) continue
            // v5.3.1 修复：DECL_KEYWORDS 里的 class/val/import 等关键字自身也是小写长词，
            // 之前没进豁免表，导致整个代码块被误报"未定义变量：使用了 class、val、import..."
            if (name.length < 3 || !name[0].isLowerCase()) continue    // 类型名/短 token 不查
            val before = stripped.substring(0, m.range.first)
            val tb = before.trimEnd()
            if (tb.endsWith(".") || tb.endsWith("@")) continue          // 成员访问 / 注解
            val prevWord = RE_TAIL_WORD.find(before)?.groupValues?.get(1)
            if (prevWord != null && prevWord in DECL_KEYWORDS) continue // 声明位置的名字
            val after = stripped.substring(m.range.last + 1).trimStart()
            if (after.startsWith("(")) continue                         // 函数调用（另一条规则管）
            // [v12.10] 泛型函数调用豁免：findViewById<EditText>(R.id.x) 的名字后面是
            // "<类型>(" 而不是 "("，之前漏豁免导致真机被报"使用了 findViewById"（截图实证）。
            // 判据：< 后紧跟大写类型名，且同行出现 > 与 ( 组合，视为泛型实参而非小于比较。
            if (after.startsWith("<") && Regex("""^<[A-Z]\w*[^>]*>\s*\(""").containsMatchIn(after)) continue
            if (after.startsWith("{")) continue                         // [v7.0] 尾随 lambda：post { } / run { }
            if (after.startsWith(":")) continue                         // 类型标注位
            if (after.startsWith("=") && !after.startsWith("==")) continue // 赋值/声明左值
            if (after.startsWith("->") || after.startsWith("@")) continue
            if (name !in undefined) undefined += name
            if (undefined.size >= 4) break
        }
        return undefined
    }

    /**
     * [v8.0] lateinit 未初始化检查。
     * 声明了 `lateinit var X` 却从没有任何 `X = ...` 赋值，一旦被读取（draw 里 `for (p in snake)`、
     * `food.x`、`direction.ordinal` 等）就抛 UninitializedPropertyAccessException，渲染线程崩溃闪退。
     * 这类"语法完全合法、运行时必炸"的问题静态编译查不出来，必须在这里补一道 blocker。
     *
     * 防误伤：
     * - 只审合并后的完整 GameView（调用方保证 code 已含骨架），不在骨架步单独判；
     * - 剥离注释/字符串后再匹配，避免注释里的 lateinit 字样误报；
     * - 只在 ANDROID 模式、且确实出现 lateinit 声明时跑。
     */
    private fun lateinitUninitializedCheck(code: String, issues: MutableList<CodeIssue>) {
        val stripped = RE_BLOCK_COMMENT.replace(
            RE_LINE_COMMENT.replace(RE_STR_LIT.replace(code, "\"\""), ""), ""
        )
        // 收集 lateinit 声明的字段名
        val names = RE_LATEINIT_DECL.findAll(stripped).map { it.groupValues[1] }.toSet()
        if (names.isEmpty()) return
        // 每个字段：是否存在一次真实赋值 `X = ...`（排除 == / >= / <= / !=，排除类型标注位）
        for (name in names) {
            val assignRegex = Regex("""(?<![=!<>])\b${Regex.escape(name)}\s*=(?!=)""")
            if (assignRegex.containsMatchIn(stripped)) continue
            // 该字段是否被读取：作为成员访问 `X.` / 索引 `X[` / 在 for-in 里 / 作为实参传入
            val usedRegex = Regex("""\b${Regex.escape(name)}\b\s*[.\[)]|\bin\s+${Regex.escape(name)}\b""")
            val used = usedRegex.containsMatchIn(stripped)
            if (!used) continue   // 声明了但完全没用到，不算必炸（如预留字段）
            issues += CodeIssue(
                "lateinit 未初始化",
                "字段 $name 声明为 lateinit var 却从未赋值，但代码里又读取了它（如访问 ${name}.xxx / for-in）。" +
                    "运行时会抛 UninitializedPropertyAccessException 导致 App 闪退。" +
                    "请在 init 块里给它赋初值（例如 $name = ...），或改成带默认值的普通 var/val。"
            )
        }
    }

    /** Web 模式：只允许单文件 HTML，出现 Kotlin/其他端语法即"串台" */
    private fun webChecks(code: String, issues: MutableList<CodeIssue>) {
        if (RE_ANDROID_TRACE.containsMatchIn(code)) {
            issues += CodeIssue(
                "语法串台",
                "Web 模式里出现了 Android/Kotlin 代码（MainActivity/import androidx 等），建议删掉",
                blocker = false
            )
        }
        if (code.contains("Page") && code.contains("setData")) {
            issues += CodeIssue("语法串台", "Web 模式里出现了 Page/setData 这类非 Web 写法，应该用原生 JS", blocker = false)
        }
        if (!code.contains("<html", ignoreCase = true) && !code.contains("<!DOCTYPE", ignoreCase = true)) {
            issues += CodeIssue("结构缺失", "缺少 <!DOCTYPE html> / <html> 骨架，可能不是可直接打开的单文件", blocker = false)
        }
    }

    /** 按花括号配对提取 Activity 类体（v4.6：只在类体内部查 View 代码，避免误伤独立 View 类） */
    private fun extractActivityBodies(code: String): List<String> {
        val result = mutableListOf<String>()
        for (m in RE_ACTIVITY_DECL.findAll(code)) {
            var depth = 0
            var start = -1
            for (i in m.range.last until code.length) {
                when (code[i]) {
                    '{' -> { depth++; if (start < 0) start = i }
                    '}' -> { depth--; if (depth == 0 && start >= 0) { result.add(code.substring(start + 1, i)); break } }
                }
            }
        }
        return result
    }

    // ===== [v6.9] 审查前规范化：把"能机械修复的格式残缺"提前修好 =====
    // 设计原则：3 稿是稀缺资源。末尾少个 ```、类名对包名错的 import 这类问题
    // 纯格式、零语义风险，绝不该判 blocker 把整稿打回——应在审查前自动补齐。

    /**
     * [v6.9] 判断一段 Kotlin 代码的结构是否完整（花括号配平）。
     * 只数 {} 不数 () —— 方法参数换行不影响结构完整性；忽略字符串/注释里的花括号。
     * @return true = 结构闭合（类的 } 都在），即使没有结尾的 ``` 围栏也算写完了
     */
    fun isCodeStructurallyComplete(code: String): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        var inLineComment = false
        var inBlockComment = false
        var i = 0
        while (i < code.length) {
            val c = code[i]
            val next = if (i + 1 < code.length) code[i + 1] else '\u0000'
            when {
                inLineComment -> {
                    if (c == '\n') inLineComment = false
                }
                inBlockComment -> {
                    if (c == '*' && next == '/') { inBlockComment = false; i++ }
                }
                inString -> {
                    when {
                        escaped -> escaped = false
                        c == '\\' -> escaped = true
                        c == '"' -> inString = false
                    }
                }
                c == '/' && next == '/' -> { inLineComment = true; i++ }
                c == '/' && next == '*' -> { inBlockComment = true; i++ }
                c == '"' -> inString = true
                c == '{' -> depth++
                c == '}' -> { depth--; if (depth < 0) return false }
            }
            i++
        }
        return depth == 0
    }

    /**
     * [v6.9] 审查前的文本规范化入口：在 review() 之前调用，把纯格式问题一次性修好。
     * 修复项（全部零语义风险）：
     *   1. 奇数围栏 + 尾段代码花括号已配平 → 自动补 ``` 结束标记
     *      （截图 v6.8：第 1 步骨架写完了，只差结束围栏，却被判"代码块未写完"三稿全废）
     *   2. applyMechanicalFixes：invalidate→postInvalidate / 去 @Override / 补 stop()
     * @return 规范化后的文本与修复处数
     */
    fun normalizeForReview(text: String): Pair<String, Int> {
        var fixed = text
        var count = 0
        val fences = Regex("```").findAll(fixed).count()
        if (fences % 2 == 1) {
            val tail = extractUnclosedTail(fixed)
            if (tail != null && isCodeStructurallyComplete(tail)) {
                // 尾段是完整代码块，只是缺结束围栏——补上，让它进入正常审查
                fixed = fixed.trimEnd() + "\n```"
                count++
            }
        }
        val (afterFix, n) = applyMechanicalFixes(fixed)
        return afterFix to count + n
    }

    /**
     * 兜底：把 invalidate() 改名为 postInvalidate()。
     * 这是唯一允许的文本级修正——纯等价 API 改名，不新增任何声明、不改变结构。
     * @return 修正后的文本与修正处数
     */
    fun applyMechanicalFixes(text: String): Pair<String, Int> {
        var fixed = text
        var count = 0
        val blocks = CodeBlockParser.parse(fixed)
        for (b in blocks) {
            var newCode = RE_INVALIDATE.replace(b.code) { count++; "postInvalidate()" }
            // [v6.8] 机械去掉 @Override 冗余注解行（Kotlin 用 override 关键字）
            newCode = RE_JAVA_ANNOTATION.replace(newCode) { count++; "" }
            // [v12.21.1] 机械补 package：完整单文件 Kotlin 稿（含 class MainActivity）
            // 缺 package 行时在块顶补上。真机实证（v12.21.0）：小模型偶尔漏写这一行，
            // 旧逻辑把它当 blocker 连烧 3 稿（每稿 ~1000 token）最后仍"审查未通过"，
            // 端侧编译也被拦——而这行的缺失是纯增量可修的，零语义风险。
            // 仅限 ```kotlin 块且要求块内已有 class MainActivity（分步中间稿不满足，
            // WEB 的 JS class MainActivity 同名类也因 lang 不同不会误伤）。
            if (b.language.equals("kotlin", true) || b.language.equals("kt", true)) {
                if (!b.code.contains(Regex("""(?m)^\s*package\s+\w""")) &&
                    b.code.contains("class MainActivity")
                ) {
                    newCode = "package com.example.webapp\n\n" + newCode
                    count++
                }
            }
            if (newCode != b.code) fixed = fixed.replace(b.code, newCode)
        }
        // v4.9.9：自动补全渲染 View 类的 stop()（Activity 调了 xxx.stop() 但类里没定义）
        val (afterStop, stopCount) = injectStopMethod(fixed)
        fixed = afterStop
        count += stopCount
        return fixed to count
    }

    /** `.stop()` 实例调用（gameView.stop() / renderView.stop() 等） */
    private val RE_STOP_CALL = Regex("""\.\s*stop\s*\(\s*\)""")
    /** 已定义的 fun stop() */
    private val RE_STOP_DECL = Regex("""\bfun\s+stop\s*\(\s*\)""")
    /** running 布尔变量声明 */
    private val RE_RUNNING_DECL = Regex("""\bvar\s+running\b""")

    /**
     * v4.9.9：当代码里调用了某个实例的 stop()，但没有任何 fun stop() 定义，
     * 且存在 var running 循环标志时，在含 running 的那个类体闭合 } 前注入
     * `fun stop() { running = false }` —— 这是典型的"Activity.onDestroy 调
     * gameView.stop()，但渲染 View 忘了定义 stop()"场景，1.5B 高频漏写。
     * 纯增量补全，不改动已有代码语义。
     */
    private fun injectStopMethod(text: String): Pair<String, Int> {
        if (!RE_STOP_CALL.containsMatchIn(text)) return text to 0   // 没人调 stop()
        if (RE_STOP_DECL.containsMatchIn(text)) return text to 0      // 已有定义
        if (!RE_RUNNING_DECL.containsMatchIn(text)) return text to 0  // 无循环标志，补了也没用
        for (m in RE_CLASS_DECL.findAll(text)) {
            var depth = 0; var start = -1; var close = -1
            for (i in m.range.last until text.length) {
                when (text[i]) {
                    '{' -> { depth++; if (start < 0) start = i }
                    '}' -> { depth--; if (depth == 0 && start >= 0) { close = i; break } }
                }
            }
            if (start < 0 || close < 0) continue
            val body = text.substring(start + 1, close)
            if (!RE_RUNNING_DECL.containsMatchIn(body)) continue      // 只补含 running 的类
            val insertion = "\n    fun stop() { running = false }"
            val result = text.substring(0, close) + insertion + "\n" + text.substring(close)
            return result to 1
        }
        return text to 0
    }

    /**
     * [v7.5] 从左括号位置提取到配对的右括号之间的参数串，支持嵌套括号。
     * @param openIndex '(' 字符在 code 中的下标
     */
    private fun extractCallArgs(code: String, openIndex: Int): String {
        if (openIndex < 0 || openIndex >= code.length || code[openIndex] != '(') return ""
        var depth = 0
        val sb = StringBuilder()
        for (i in openIndex until code.length) {
            val c = code[i]
            when (c) {
                '(' -> { depth++; if (depth > 1) sb.append(c) }
                ')' -> { depth--; if (depth == 0) return sb.toString() else sb.append(c) }
                else -> sb.append(c)
            }
        }
        return sb.toString()  // 未配对：返回已收集内容，交给结构检查处理
    }

    /**
     * [v6.7] 按顶层逗号切参数：忽略 <> () [] 内部的逗号，
     * 这样 Point(f(x, y), 2) 不会被切成 3 段。
     */
    private fun splitTopLevel(args: String): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        val sb = StringBuilder()
        for (c in args) {
            when (c) {
                '<', '(', '[' -> { depth++; sb.append(c) }
                '>', ')', ']' -> { depth--; sb.append(c) }
                ',' -> if (depth == 0) { out += sb.toString(); sb.clear() } else sb.append(c)
                else -> sb.append(c)
            }
        }
        if (sb.isNotBlank()) out += sb.toString()
        return out
    }

    // ---- [v7.5] B1：Android SDK API 参数个数校验 ----
    /** 方法调用 regex：只捕获方法名与左括号，参数串用 extractCallArgs 按括号深度提取 */
    private val RE_SDK_CALL = Regex("""\b(drawCircle|drawRect|drawText|drawLine|drawOval|lockCanvas|unlockCanvasAndPost|drawColor)\s*\(""")
    /** Kotlin 命名参数写法——SDK Java 方法不接受 rectWidth=/height= 这种命名参数，是幻觉重载信号 */
    private val RE_NAMED_ARG = Regex("""\b[A-Za-z_]\w*\s*=\s*[^=]""")

    /**
     * [v7.5] B1：校验 Canvas/SurfaceHolder 常用 API 的参数个数，拦下幻觉重载。
     * 图65637 证据：drawCircle(cx, cy, radius) 少第 4 个 paint、drawRect(PointF, rectWidth, height)
     * 用不存在的命名参数重载，两处都是编译错误却被"审查通过（第 1 稿）"放行。
     * 只在参数个数"明确不可能合法"时才 blocker，避免误伤合法重载。
     */
    private fun sdkApiArityCheck(code: String, issues: MutableList<CodeIssue>) {
        RE_SDK_CALL.findAll(code).forEach { m ->
            val method = m.groupValues[1]
            // 从匹配到的左括号开始，按深度提取完整参数串（支持 RectF(...) 等嵌套括号）
            val argsRaw = extractCallArgs(code, m.range.last)
            // 参数串为空的先跳过（如 drawColor() 确有可能是别的重载，交给编译期）
            if (argsRaw.isBlank()) return@forEach
            val args = splitTopLevel(argsRaw).filter { it.isNotBlank() }
            val n = args.size

            // 命名参数几乎都是幻觉：SDK 的 Java 方法在 Kotlin 里按位置传参，不接受 rectWidth= 之类
            val namedArg = RE_NAMED_ARG.containsMatchIn(argsRaw)
            if (namedArg && method in setOf("drawRect", "drawCircle", "drawOval", "drawText")) {
                issues += CodeIssue(
                    "SDK 幻觉重载",
                    "$method 使用了命名参数（如 rectWidth= / height=），Android Canvas 的 Java 方法只接受按位置传参，" +
                        "这种写法编译报 none of the following functions can be called with the arguments supplied。" +
                        "请改成标准重载：drawRect(left, top, right, bottom, paint) 或 drawRect(rectF, paint)。"
                )
                return@forEach
            }

            val problem = when (method) {
                "drawCircle" -> if (n != 4) "需要 4 个参数 (cx, cy, radius, paint)，实际 $n 个" else null
                "drawOval" -> if (n != 4 && n != 5) "需要 4~5 个参数 (RectF, paint) 或 (l,t,r,b,paint)，实际 $n 个" else null
                "drawLine" -> if (n != 5) "需要 5 个参数 (startX, startY, endX, endY, paint)，实际 $n 个" else null
                "drawText" -> if (n < 3 || n > 5) "需要 3~5 个参数 (text, x, y, paint)，实际 $n 个" else null
                "drawRect" -> if (n != 2 && n != 4 && n != 5) "需要 2 个 (RectF, paint) 或 4/5 个 (left,top,right,bottom[,paint])，实际 $n 个" else null
                "drawColor" -> if (n != 1 && n != 2) "需要 1 个 (color) 或 2 个 (color, blendMode)，实际 $n 个" else null
                "lockCanvas" -> if (n != 0) "lockCanvas() 不接受参数，实际传了 $n 个" else null
                "unlockCanvasAndPost" -> if (n != 1) "需要 1 个 Canvas 参数，实际 $n 个" else null
                else -> null
            }
            if (problem != null) {
                issues += CodeIssue(
                    "SDK 参数个数错",
                    "canvas/holder.$method() $problem，编译会失败。请改成标准签名，别自己发明参数形式。"
                )
            }
        }
    }

    /** 把问题清单变成“打回重写”的提示词（只带致命 blocker，不念 warning） */
    fun buildCritique(
        issues: List<CodeIssue>,
        task: String,
        mode: DevMode = DevMode.KOTLIN,
        /** [v7.1] E：本步已完成的骨架；跑偏类违规时逐字贴给模型，强制其沿用 */
        skeleton: String = "",
        /** [v7.1] E：本步任务说明，用于给模型精确的"只写这一个方法"指令 */
        stepInstruction: String = "",
        /** [v7.4] 任务3：完整的上一步已通过代码，作为重写上下文（带"保持不变"强指令） */
        priorFullCode: String = ""
    ): String = buildString {
        append("当前处于【${mode.shortName}模式】，只能用该端语法，不要输出其它端的代码。\n")
        append("你刚才生成的代码未通过静态审查，存在以下硬性违规：\n")
        val hard = issues.filter { it.blocker && !it.mechanical }
        hard.forEachIndexed { i, it -> append("${i + 1}. 【${it.rule}】${it.detail}\n") }
        // [v11.3] task 由调用方决定：freshCtx 轮外层已拼 prompt0，传空串避免重复；
        // 非 freshCtx 轮（沿用历史）没有 prompt0，必须在这里带上原始需求。
        if (task.isNotBlank()) {
            append("\n原始需求：\n").append(task)
        }

        // [v7.4] 任务3：带上一步完整代码，并强调只修错误、其余绝对不变。
        // 2.6B 一重写就把整份代码推翻重编，越改越乱——给它一个"锚点"锁定未报错部分。
        if (priorFullCode.isNotBlank()) {
            append("\n\n【上一稿已通过的代码——这是你的修改基准】\n")
            append("请只修复上面指出的错误，其他未报错的代码必须【绝对原样保留】，\n")
            append("不要重写、不要改名、不要调整顺序、不要删掉本来正确的方法或字段。\n")
            append("```kotlin\n").append(priorFullCode).append("\n```\n")
        }
        append("\n请重写完整代码，逐条修正上述问题。")

        // [v7.1] E：结构指令化——换类名/换父类/新建类这类跑偏，泛泛的"重写完整代码"没用，
        // 必须把骨架逐字贴出来，并明确告诉模型"只输出一个方法、App 会并入骨架"。
        val drifted = hard.any { it.rule in setOf("本步新建/改名类", "擅改父类为 View", "本步多余 package") }
        // [v7.3] C：未定义变量也要动作级指令——2.6B 看不懂"请修正未定义变量"，
        // 必须明确"删掉自造变量、改用骨架已有字段 + 字面量坐标"并贴回骨架（骨架里已有 paint）。
        val undefVar = hard.firstOrNull { it.rule == "未定义变量" }
        // [v7.6] 这次命中的 4 类错误此前都落到空泛兜底，2.6B 看不懂才反复打转。
        // 给它们动作级指令：明确"删掉什么、改成什么写法"，而不是"请修正/请重写"。
        val undefMethod = hard.firstOrNull { it.rule == "调用未定义方法" }
        val arityErr = hard.firstOrNull { it.rule == "参数个数不匹配" || it.rule == "SDK 参数个数错" || it.rule == "SDK 幻觉重载" }
        val placeholder = hard.firstOrNull { it.rule == "本步占位未实现" }
        // [v8.0] lateinit 未初始化：明确要求赋初值，否则运行时必崩。
        val lateinitErr = hard.firstOrNull { it.rule == "lateinit 未初始化" }
        if (drifted && skeleton.isNotBlank()) {
            append("\n\n【最重要的修正指令——上次就是这里错了】\n")
            append("你上一步擅自新建/改写了类或父类。这次绝对不要输出任何 class 声明、package、import，\n")
            append("也不要改类名或父类。下面的骨架已经写好，你只需要写本步要求的那一个方法片段：\n")
            append("```kotlin\n").append(skeleton).append("\n```\n")
            if (stepInstruction.isNotBlank()) {
                append("本步任务：").append(stepInstruction).append("\n")
            }
            append("只输出一个从 override fun 或 private fun 开头的方法，到方法体闭合 } 结束，其它一律不要写。\n")
        } else if (undefVar != null) {
            append("\n\n【最重要的修正指令——上次就是这里错了】\n")
            append("你用了没有声明的变量，代码编译不过。${undefVar.detail}\n")
            append("修正动作（照做，不要发明新变量）：\n")
            append("1. 删除你自造的 textPaint / paintText / textX / textY 之类变量，一个都不要留。\n")
            append("2. 画文字就用骨架里已经存在的 paint：canvas.drawText(score.toString(), 20f, 60f, paint)。\n")
            append("3. 坐标直接写数字字面量（如 20f、60f），不要用变量中转。\n")
            append("4. 如果你确实需要一个局部变量，必须先用 val 或 var 声明并赋值，不能凭空用名字。\n")
            if (skeleton.isNotBlank()) {
                append("下面骨架里已有的字段可以直接用（尤其是 paint），不要另起炉灶：\n")
                append("```kotlin\n").append(skeleton).append("\n```\n")
            }
            if (stepInstruction.isNotBlank()) {
                append("本步任务：").append(stepInstruction).append("\n")
            }
            append("只输出一个从 override fun 或 private fun 开头的方法，到方法体闭合 } 结束，其它一律不要写。\n")
        } else if (lateinitErr != null) {
            // [v8.0] lateinit 声明却从不赋值：运行时必崩。
            // 关键：分步增量步骤里 init 块会被去重合并，让模型改 init 是无效指令；
            // 必须让它在 run() 方法开头加 lazy-init 守卫（方法是能合并回去的）。
            append("\n\n【最重要的修正指令——上次就是这里错了，运行时会闪退】\n")
            append("${lateinitErr.detail}\n")
            append("修正动作（二选一，照抄，不要自己发明写法）：\n")
            append("方案A（推荐，适用于只让你写方法的情况）：在 run() 方法体【最开头】加初始化守卫，\n")
            append("这样 snake / direction 在被 draw 读取前一定已赋值：\n")
            append("override fun run() {\n")
            append("  if (!::snake.isInitialized) snake = mutableListOf()\n")
            append("  if (!::direction.isInitialized) direction = Direction.RIGHT\n")
            append("  if (!::food.isInitialized) food = Point(20, 20)\n")
            append("  while (running) { ... 原来的循环照抄不变 ... }\n")
            append("}\n")
            append("方案B（适用于让你写完整类的情况）：把 lateinit 字段改成带默认值的普通 var，\n")
            append("例如 var snake = mutableListOf<Point>()，或直接在 init 块里给每个 lateinit 字段赋初值。\n")
            append("绝不能留着 lateinit 不赋值就去读取它，否则 App 一启动就闪退。\n")
        } else if (undefMethod != null || arityErr != null || placeholder != null) {
            // [v7.6] 未定义方法/参数个数/占位：给可直接照抄的动作，避免"请修正"空指令。
            append("\n\n【最重要的修正指令——上次就是这里错了】\n")
            append("这次的错误都是因为你想用不存在的函数或错误的参数形式。照下面的动作改，不要自己发明写法：\n")
            if (undefMethod != null) {
                append("1. 删掉所有自定义辅助函数名（如 toIntPointXOfY / yOfPoint / intToDouble 之类），" +
                    "这些函数不存在。坐标计算只用表达式：p.x * pointSize、p.y * pointSize。\n")
            }
            if (arityErr != null) {
                append("2. Point 只有 (x, y) 两个坐标，不能只传 1 个当方向（Point(-1) 是错的）；" +
                    "方向用骨架里的 direction 枚举，绘制阶段根本不用它。\n")
                append("3. drawRect 必须 5 个参数 (left, top, right, bottom, paint)，" +
                    "drawCircle 必须 4 个参数 (cx, cy, radius, paint)，drawText 是 (text, x, y, paint)——都要带 paint。\n")
            }
            if (placeholder != null) {
                append("4. 删除所有「占位/框架结构/此处省略/代码示例」字样和说明文字，写出能真正运行的 Kotlin 语句。\n")
            }
            append("正确写法示例（draw 方法只负责画，不做任何移动计算）：\n")
            append("canvas.drawColor(Color.WHITE)\n")
            append("for (p in snake) { canvas.drawRect(p.x * pointSize, p.y * pointSize, " +
                "(p.x + 1) * pointSize, (p.y + 1) * pointSize, paint) }\n")
            append("canvas.drawCircle(food.x * pointSize + pointSize / 2, food.y * pointSize + pointSize / 2, " +
                "pointSize / 2, paint)\n")
            append("canvas.drawText(score.toString(), 20f, 60f, paint)\n")
            if (skeleton.isNotBlank()) {
                append("可用的骨架字段（直接复用，不要另建变量）：\n")
                append("```kotlin\n").append(skeleton).append("\n```\n")
            }
            if (stepInstruction.isNotBlank()) {
                append("本步任务：").append(stepInstruction).append("\n")
            }
            append("只输出一个从 override fun 或 private fun 开头的方法，到方法体闭合 } 结束，其它一律不要写。\n")
        } else {
            append("\n\n请重写完整代码，逐条修正上述问题。")
        }

        append("\n硬性要求：\n")
        append("- 禁止 kotlinx.synthetic，控件一律 findViewById 或 ViewBinding\n")
        append("- 子线程更新 UI 必须 postInvalidate() 或 runOnUiThread\n")
        append("- 自定义 View 的循环必须用独立 Thread，并在退出时停止循环\n")
        append("- 不得出现未定义的变量或类\n")
        append("- 代码里用到的每个类型（如 Point）必须在代码块内给出定义\n")
        append("- 自定义 data class 构造时用逗号分隔的标量参数（如 Point(1, 10)），不要传 `a to b`\n")
        append("- 每个方法都必须有真实实现，禁止只写注释或 TODO 占位\n")
        append("- 每个 lateinit var 字段都必须在使用前赋值，否则运行时闪退\n")
        append("- 只输出修正后的完整代码块，不要解释")
    }
}
