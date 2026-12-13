package com.minillama

/**
 * [v12.15] 结构化需求向导（Prompt Builder）。
 *
 * 目标：解决 1.5B~3B 小模型的两大顽疾——
 *   ① 自然语言理解偏差：自由文本描述被模型脑补成无关模板；
 *   ② 上下文截断：长prompt挤占生成空间。
 * 方案：结构化表单收集需求 → 条件化拼 Prompt → 联动 4 步分步引擎 → 静态审查兜底。
 */

/** 向导目标平台（映射回三模式的 DevMode） */
enum class WizardPlatform(val label: String, val mode: DevMode) {
    KOTLIN("Kotlin 原生", DevMode.KOTLIN),
    WEB("Web 单文件", DevMode.WEB)
}

/** 需求向导表单快照 */
data class WizardSpec(
    val platform: WizardPlatform,
    /** 核心功能描述 */
    val feature: String,
    /** 关键类/方法名（允许为空；空 → 模型自行设计，分步走「自动推导」策略） */
    val keyClasses: String,
    /** 勾选的约束标签 */
    val tags: Set<String>,
    /** 补充约束（自由文本，允许为空） */
    val extraConstraint: String,
    /** [v12.17.1] 软件名称：用于端侧打包的唯一包名 + 应用标题，避免第二个 APK 覆盖第一个 */
    val appName: String = ""
) {
    /** 规范化后的应用名（空 → 默认名） */
    val safeAppName: String get() = appName.trim().ifBlank { "Generated App" }

    /**
     * [v12.17.1] 由软件名生成唯一且合法的 Android 包名。
     * 形如 com.gen.aXXXXXXXXX，共 18 字符——与端侧壳 manifest 里写死的
     * com.example.webapp（18 字符）等长，便于二进制 AXML 原地等长替换，零结构风险。
     */
    val packageName: String get() = uniquePackageName(safeAppName, feature)
}

/**
 * [v12.26.0] 由软件名 + 种子生成唯一且合法的 18 字符 Android 包名。
 * 与端侧壳 manifest 写死的 com.example.webapp（18 字符）等长，便于二进制 AXML 原地等长替换。
 * 抽成顶层纯函数，供需求命名框与「贴码直接打包」共用（贴码没有 feature，用代码文本当种子）。
 */
fun uniquePackageName(appName: String, seed: String): String {
    val input = appName.trim().ifBlank { "Generated App" } + "|" + seed.trim()
    val hash = java.security.MessageDigest.getInstance("MD5")
        .digest(input.toByteArray(Charsets.UTF_8))
    // 取 10 个字符：hash 字节映射到 [a-v]，首位必为字母 → 合法包名
    val chars = "abcdefghijklmnopqrstuv"
    val sb = StringBuilder("com.gen.")
    for (i in 0 until 10) sb.append(chars[(hash[i].toInt() and 0xff) % chars.length])
    return sb.toString()   // 8 + 10 = 18 字符（与 com.example.webapp 等长）
}

object PromptBuilder {

    /** 硬性拦截上限：超过即拒绝提交（防小模型脑塞） */
    const val HARD_LIMIT = 300
    /** 软性建议上限：超过给提示但不拦截 */
    const val SOFT_LIMIT = 200

    /** Kotlin 平台可勾选的约束标签（前两个为平台选中时的默认勾选项） */
    val KOTLIN_TAGS = listOf(
        "[纯 Kotlin 实现]",
        "[禁用旧版 API (如 Synthetic)]",
        "[完整可运行 (禁止伪代码)]",
        "[单文件 Activity]",
        "[端侧可编译]"
    )
    /** Web 平台可勾选的约束标签 */
    val WEB_TAGS = listOf(
        "[单文件 (HTML/CSS/JS 合并)]",
        "[原生 JS (禁用外部库)]",
        "[深色主题]",
        "[优先适配手机竖屏]",
        "[功能完整非占位]"
    )
    /** 平台切换时的默认勾选 */
    val KOTLIN_DEFAULT = setOf("[纯 Kotlin 实现]", "[禁用旧版 API (如 Synthetic)]")
    val WEB_DEFAULT = setOf("[单文件 (HTML/CSS/JS 合并)]", "[原生 JS (禁用外部库)]")

    /** 全部已知标签 */
    val KNOWN_TAGS = (KOTLIN_TAGS + WEB_TAGS).toSet()

    /**
     * 防呆校验（第三模块）：返回错误信息；null = 通过。
     * ① 功能描述为空 / 超长拦截（>300 字禁止提交）；
     * ② 平台与标签/补充约束冲突（选了 Web 又加 Android 特征 → UI 层直接拦截）。
     */
    fun validate(spec: WizardSpec): String? {
        val f = spec.feature.trim()
        if (f.isEmpty()) return "核心功能说明不能为空"
        if (f.length > HARD_LIMIT) return "字数过长（${f.length}/$HARD_LIMIT），小模型会脑塞，请精简"
        // [v12.17.1] 应用名称可留空（用默认名），但过长要拦截
        if (spec.appName.trim().length > 20) return "应用名称过长（最多 20 字）"
        val extra = spec.extraConstraint.trim()
        val tagText = spec.tags.joinToString(" ")
        return if (spec.platform == WizardPlatform.WEB) {
            // [v12.18.2·L1] 移除 "Canvas"：HTML5 <canvas> 是 Web 游戏/绘图的标准用法，
            // 不是 Android 特征词；旧版会把 WEB 向导补充约束里写 "Canvas 画布" 的合法需求误拦。
            val webConflict = listOf("Android", "Kotlin", "Activity", "SurfaceView",
                "onCreate", "SDK").firstOrNull {
                tagText.contains(it) || extra.contains(it)
            }
            if (webConflict != null) "约束冲突：Web 单文件模式禁止出现 Android/Kotlin 特征词（命中「$webConflict」）" else null
        } else {
            val ktConflict = listOf("HTML", "CDN", "Vue", "React", "JavaScript", "JS", "CSS",
                "浏览器", "网页").firstOrNull {
                tagText.contains(it) || extra.contains(it)
            }
            if (ktConflict != null) "约束冲突：Kotlin 原生模式禁止出现 Web 特征词（命中「$ktConflict」）" else null
        }
    }

    /** [绝对约束] 行：勾选标签 + 补充输入合并；两者皆空给通用底线 */
    fun constraintsText(spec: WizardSpec): String {
        val parts = mutableListOf<String>()
        if (spec.tags.isNotEmpty()) parts.add(spec.tags.joinToString(" "))
        val extra = spec.extraConstraint.trim()
        if (extra.isNotEmpty()) parts.add(extra)
        return if (parts.isEmpty()) "不引入第三方库，代码完整可运行" else parts.joinToString("；")
    }

    /** 平台名（拼进 [目标平台]） */
    private fun platformName(spec: WizardSpec) = spec.platform.label

    /**
     * [v12.17.5] 手机适配默认约束文案（按平台给出可落地的写法）。
     * 覆盖三点：① 顶部摄像头挖孔/刘海安全区避让；② 状态栏颜色与应用主题一致；③ 交互符合手机习惯。
     * [v12.18.2·M4] 标注实现位置：这些代码只应出现在最后一步的主入口 onCreate 里，
     * 避免分步第 1~3 步（数据类/组件/方法）被这段指导带偏。
     */
    fun mobileAdaptText(spec: WizardSpec): String = if (spec.platform == WizardPlatform.KOTLIN)
        "（以下由最后一步主入口 MainActivity 的 onCreate 实现，中间步骤忽略本条）" +
        "全屏沉浸式：顶部预留摄像头挖孔/刘海安全区（onCreate 中用 WindowInsets/displayCutout 让内容避让，不顶到屏幕最上沿）；" +
        "状态栏背景色与应用主题色一致；交互符合手机习惯（触摸目标≥48dp、单指触摸/滑动、竖屏优先、不依赖鼠标悬停）"
    else
        "顶部预留摄像头挖孔/刘海安全区（viewport 加 viewport-fit=cover，顶部内容用 env(safe-area-inset-top) 避让，不顶到屏幕最上沿）；" +
        "状态栏/导航栏颜色与页面主题色一致（theme-color）；交互符合手机习惯（触摸目标≥44px、触摸/滑动操作、竖屏优先、无 hover 依赖）"

    /**
     * [第二模块] Prompt 智能拼接（必须条件判断）：
     * 情况 A —— 用户填写了关键类 → [强制类名约束]，点名要哪些类/方法；
     * 情况 B —— 用户留空类名 → [架构建议]，让模型按官方标准自行设计。
     */
    fun build(spec: WizardSpec): String {
        val header = buildString {
            append("[系统角色] 你是一个高级开发专家，只输出完整可运行代码。\n")
            append("[目标平台] ").append(platformName(spec)).append('\n')
            append("[软件名称] ").append(spec.safeAppName)
                .append("（界面标题 / 应用名必须显示这个名字）\n")
            append("[核心功能] ").append(spec.feature.trim()).append('\n')
            var kc = spec.keyClasses.trim()
            // [v12.18.9·D1-复发修复] 最终防线：无论上游哪条路径漏改，Web prompt 里
            // 绝不允许出现 Kotlin 入口类锚点——模型照抄必然写出 JS class MainActivity。
            if (spec.platform == WizardPlatform.WEB)
                kc = kc.replace(Regex(",?\\s*入口类\\s*MainActivity"), "").trim().trimEnd(',')
            if (kc.isNotEmpty()) {
                append("[强制类名约束] 必须包含以下类/方法：").append(kc).append("。不要遗漏。\n")
            } else {
                append("[架构建议] 请根据核心功能，自行设计符合 ").append(platformName(spec))
                append(" 官方标准的类名和方法名。\n")
            }
            append("[绝对约束] ").append(constraintsText(spec)).append('\n')
            // [v12.17.5] 手机适配默认约束：产物一律运行在手机上（挖孔避让 + 状态栏同色 + 移动端交互），不可取消
            append("[手机适配] ").append(mobileAdaptText(spec)).append('\n')
            // [v12.16] 代码规范行：中文注释 + 防截断（单文件），小模型生成质量的两条关键护栏
            // [v12.18.2·M3] 分步语义消歧：勾选 [完整可运行无占位] 时每步都被要求"完整可运行"，
            // 与第 2/3 步"方法体留到下一步写"矛盾，模型会摇摆。明确"最终合成完整，本步只写本步"。
            append("[代码规范] 代码含必要的中文注释；完整闭合不截断，输出后禁止任何解释文字。")
            if (spec.platform == WizardPlatform.KOTLIN)
                append("分步生成时：每步只写本步要求的类/方法，不要求单步完整可运行；所有步骤写完后由系统合并成完整文件。")
            append('\n')
            append("[输出规则] 严禁废话，直接输出 Markdown 代码块。")
        }
        return header
    }

    /**
     * [v12.25.0] 是否「新建软件」需求：用于发送时自动弹极简命名框。
     * 命中新建意图（做/制作/开发/写/创建…）+ 软件类名词（App/软件/游戏/记事本…）即为新需求；
     * 追问/修改类（继续、改成、加上…）与过短输入不弹，避免打扰连续对话。
     */
    /** [v12.34.1] 追问/修改前缀——纯 startsWith，去掉函数体内 new Regex */
    private val FOLLOW_UP_PREFIXES = listOf(
        "继续", "接着", "然后", "再", "改", "修改", "优化", "调整", "把", "加上", "添加",
        "去掉", "删除", "换成", "改成", "不要", "为什么", "怎么", "如何", "可以吗", "行吗"
    )

    /** [v12.34.1] 新建意图词 + 软件类名词——纯 contains */
    private val CREATE_INTENT_WORDS = listOf(
        "制作", "做", "开发", "写", "生成", "创建", "搭建", "建", "来", "做个", "做一个", "写一个", "写个"
    )
    private val APP_NOUN_WORDS = listOf(
        "app", "应用", "软件", "工具", "游戏", "网站", "网页", "系统", "程序", "页面", "笔记",
        "记事本", "计算器", "换算", "清单", "商城", "日历", "天气", "todo", "播放器", "浏览器",
        "聊天", "登录", "购物车", "相册", "音乐", "闹钟"
    )

    // [v12.34.1] inferAppName 的正则提为文件级单例（构造一次，不再每次调用 new Matcher）
    private val RE_INFER_NAME = Regex("(?:帮我|请|给我)?(?:制作|做|开发|写|创建|搭建|生成|来)\\s*(?:一个|一款|一套|个)?\\s*([^，,。；;：:\\s]{1,12})")
    private val RE_INFER_SUFFIX_FULL = Regex("(一?个|一款|一套)(软件|app|应用|工具|游戏|网站|网页)$", RegexOption.IGNORE_CASE)
    private val RE_INFER_SUFFIX_NOUN = Regex("(软件|app|应用|工具|程序|系统)$", RegexOption.IGNORE_CASE)

    fun isNewAppRequest(text: String): Boolean {
        val t = text.trim()
        if (t.length < 4) return false
        // 追问 / 修改类直接排除
        if (FOLLOW_UP_PREFIXES.any { t.startsWith(it) }) return false
        // 新建意图 + 软件类名词同时命中
        val lower = t.lowercase()
        return CREATE_INTENT_WORDS.any { lower.contains(it) } && APP_NOUN_WORDS.any { lower.contains(it) }
    }

    /**
     * [v12.25.0] 从需求文本智能推断软件名：优先命中已知场景词（最稳），
     * 否则从「制作/做一个XXX软件」中提取核心短语，去掉动词与 App/软件 等后缀。
     * 推断不出返回空串（命名框留空让用户自己填）。
     */
    fun inferAppName(text: String): String {
        val t = text.trim()
        if (t.isBlank()) return ""
        val lower = t.lowercase()
        // 1) 已知场景词（长词优先，避免「笔记」截断「记事本」）
        val known = listOf(
            "贪吃蛇", "俄罗斯方块", "打砖块", "音乐播放器", "天气预报", "单位换算",
            "购物商城", "待办清单", "记事本", "计算器", "播放器", "浏览器", "聊天室",
            "相册", "日历", "闹钟", "秒表", "计时器", "购物车", "商城", "天气",
            "换算", "笔记", "备忘录", "待办", "todo", "游戏", "网站", "网页"
        ).sortedByDescending { it.length }
        val hit = known.firstOrNull { lower.contains(it.lowercase()) }
        if (hit != null) return hit
        // 2) 通用提取：「做一个 XXX软件」→ XXX
        // [v12.34.1] 三条正则提为单例，杜绝主线程 new Matcher
        val m = RE_INFER_NAME.find(t) ?: return ""
        var name = m.groupValues[1]
        name = name.replace(RE_INFER_SUFFIX_FULL, "")
        name = name.replace(RE_INFER_SUFFIX_NOUN, "")
        return if (name.length in 2..12) name else ""
    }

    /** [v12.16] 快捷场景预设：一键填入功能描述（做常见需求时省打字，也稳定了措辞） */
    val QUICK_PRESETS: List<Pair<String, String>> = listOf(
        "记事本" to "记事本 App：增删改查本地笔记，列表页 + 编辑页，数据保存在本地",
        "计算器" to "计算器：四则运算 + 括号优先级 + 退格/清零，按钮网格布局",
        "小游戏" to "一个可在手机上玩的单机小游戏，有开始/结束/得分显示，触摸操作",
        "单位换算" to "单位换算工具：长度/重量/温度三组换算，输入一端自动算另一端"
    )

    /**
     * [v12.17.4] 关键词 → 目标平台预选。
     * 命中 Web 特征词 → WEB；命中原生/硬件/游戏画布 → KOTLIN；都无法判断 → null（保留默认）。
     * 用于「切换模式后自动弹向导」时按输入内容预选平台。
     */
    fun suggestPlatform(text: String): WizardPlatform? {
        if (text.isBlank()) return null
        val t = text.lowercase()
        val webWords = Regex("网页|网站|浏览器|前端|html|css|javascript|js\\b|vue|react|h5|单文件|webview", RegexOption.IGNORE_CASE)
        // [v12.18.2·L2] "bt" 加词边界：旧版无边界，英文单词里含 bt（doubt 等）会误命中 KOTLIN
        val nativeWords = Regex("android|apk|kotlin|传感器|蓝牙|相机|摄像头|\\bbt\\b|nfc|surfaceview|canvas|高帧率|原生|sdk|硬件", RegexOption.IGNORE_CASE)
        val webHit = webWords.containsMatchIn(t)
        val nativeHit = nativeWords.containsMatchIn(t)
        return when {
            webHit && !nativeHit -> WizardPlatform.WEB
            nativeHit && !webHit -> WizardPlatform.KOTLIN
            else -> null
        }
    }

    /**
     * [v12.17.4] 根据功能描述关键词推荐「关键类/方法名」。
     * [v12.18.2·M2] 推荐清单按步骤角色组织，不再点名 Activity 子类（NoteActivity /
     * LoginActivity 与"第 4 步强制 class MainActivity、不许另起炉灶改名"直接冲突；
     * Activity 类名也不该出现在第 1/2 步锚点里）。入口一律 MainActivity。
     * [v12.18.7·D1] 锚点按平台区分：WEB 产物没有 Kotlin 入口类概念，且 WEB 的
     * LanguageGuard 把 "class MainActivity" 列为违规特征——向导若把「入口类 MainActivity」
     * 写进 Web prompt，模型一照抄就被语言隔离整稿清空（真机截图实测）。
     * 因此「入口类 MainActivity」只对 KOTLIN 平台追加。
     * 命中已知场景给一组锚点类名（提升小模型符号一致性）；未命中返回空串（走架构建议自动推导）。
     */
    fun recommendClasses(feature: String, platform: WizardPlatform): String {
        val t = feature.lowercase()
        if (t.isBlank()) return ""
        val entry = if (platform == WizardPlatform.KOTLIN) ", 入口类 MainActivity" else ""
        return when {
            Regex("记事本|笔记|备忘录|todo|日记").containsMatchIn(t) ->
                "数据类 Note, 列表适配 NoteAdapter, 逻辑方法 onSave() onDelete()$entry"
            Regex("计算器|算数|四则|运算").containsMatchIn(t) ->
                "逻辑类 Calculator, 方法 evaluate() onKeyPress() clear()$entry"
            Regex("单位换算|换算|转换|汇率").containsMatchIn(t) ->
                "逻辑类 UnitConverter, 方法 convert() onUnitChanged()$entry"
            Regex("游戏|贪吃蛇|俄罗斯方块|赛车|打砖块|小游戏|snake|tetris|game").containsMatchIn(t) ->
                if (platform == WizardPlatform.KOTLIN)
                    "GameView, surfaceCreated(), onTouchEvent(), update(), draw()$entry"
                else "Game, update(), draw(), onTouch()"
            Regex("登录|注册|账号|密码|用户").containsMatchIn(t) ->
                "数据类 User, 逻辑方法 validate() onLogin()$entry"
            Regex("列表|清单|商品|购物车|商城").containsMatchIn(t) ->
                "数据类 Item, 列表适配 ItemAdapter, 方法 onItemClick()$entry"
            else -> ""
        }
    }
    /**
     * [v12.18.9·D1-复发修复] 平台切换时联动关键类。
     * 真机截图实测：向导里切到 Web 平台后，旧版只重置标签、不重算关键类，
     * 残留的「入口类 MainActivity」被拼进 Web prompt（[目标平台] Web + [强制类名约束]…MainActivity
     * 自相矛盾），模型照抄写出 JS `class MainActivity`，被 LanguageGuard 当违规特征整稿清空、无限重写。
     * 规则：关键类为空，或仍是自动推荐原文（未被用户手改）→ 按新平台重算；用户手改过 → 不覆盖。
     */
    fun reconcileClasses(
        current: String,
        feature: String,
        oldPlatform: WizardPlatform,
        newPlatform: WizardPlatform
    ): String {
        if (oldPlatform == newPlatform) return current
        // 留空 = 用户选择「架构建议自动推导」，切平台不擅自填入推荐类
        if (current.isBlank()) return current
        return if (current == recommendClasses(feature, oldPlatform))
            recommendClasses(feature, newPlatform)
        else current
    }

    /**
     * [第四模块] Kotlin 平台是否走 4 步分步引擎（Web 单次生成）。
     */
    fun usesStepEngine(spec: WizardSpec) = spec.platform == WizardPlatform.KOTLIN    /**
     * [第四模块] 向导 4 步分步模板。
     * 类名留空 → 步骤 1 自动推导数据类、步骤 2 视图/组件、步骤 3 逻辑/生命周期、
     * 步骤 4 主入口（用户指定的策略）；类名已填 → 每步点名约束用户给的类/方法。
     * 每步均为完整代码块（非增量片段），审查通过后代码进账本供后续步骤引用。
     */
    fun wizardSteps(spec: WizardSpec): List<MainActivityAccess.StepSpecLike> {
        val kc = spec.keyClasses.trim()
        val named = kc.isNotEmpty()
        val anchors = if (named) "。用户指定的类/方法清单：$kc（不要遗漏，也不要另起炉灶改名）" else ""
        val step1 = MainActivityAccess.StepSpecLike(
            title = if (named) "数据类（点名约束）" else "自动推导数据类",
            instruction = if (named)
                "本步只输出本 App 需要的数据类：输出一个 ```kotlin 代码块，内容只含 data class / enum class / 常量定义。" +
                "字段与类型必须完整定义，每个数据类都要有真实业务含义的字段$anchors。" +
                "锚点里的入口类 MainActivity 由最后一步负责，本步不写。" +
                "不要写任何 Activity、View 或方法体。"
            else
                "本步自动推导并生成本 App 所需的数据类：根据[核心功能]设计 1~3 个 data class（必要时加 enum class），" +
                "字段与类型完整、命名符合 Kotlin 官方规范（驼峰、语义清晰）。只输出一个 ```kotlin 代码块，" +
                "不要写任何 Activity、View 或方法体，30 行以内。"
        )
        val step2 = MainActivityAccess.StepSpecLike(
            title = if (named) "核心视图/组件类" else "核心视图/组件类",
            instruction = if (named)
                // [v12.18.2·M2] 不再限定"必须 SurfaceView 子类"：记事本的 NoteAdapter、
                // 计算器的逻辑类都不是 View，旧措辞与推荐锚点直接冲突。
                "本步输出核心视图/组件类：一个 ```kotlin 代码块，可以是自定义 View / SurfaceView 子类、" +
                "自定义控件、列表 Adapter 或数据管理类（按[核心功能]选择最合适的一种），" +
                "类头与字段完整，构造参数不要发明不存在的类型$anchors。方法体留到下一步写，本步只定义类结构。"
            else
                "本步根据[核心功能]与上一步的数据类，设计并输出核心视图/组件类" +
                "（自定义 View / SurfaceView 子类、自定义控件、Adapter 或数据管理类均可），" +
                "类头、字段定义完整，命名符合 Android 官方规范。只输出一个 ```kotlin 代码块，方法体留到下一步。"
        )
        val step3 = MainActivityAccess.StepSpecLike(
            title = if (named) "核心逻辑/生命周期方法" else "核心逻辑/生命周期方法",
            instruction = if (named)
                // [v12.18.2·M2] 生命周期措辞放宽：非图形应用（记事本/计算器）没有 SurfaceView
                // 生命周期，强制点名 surfaceCreated 会把模型往游戏模板上带。
                "本步只输出上一步视图/组件类的核心方法：一个 ```kotlin 代码块，" +
                "包含核心业务逻辑方法$anchors（自绘/游戏类再加 surfaceCreated/surfaceChanged/surfaceDestroyed 生命周期，" +
                "普通应用用 init 或普通方法即可）。" +
                "严格沿用上一步已定义的类名、字段名与类型，方法体必须写真实语句，禁止 TODO/注释空壳。"
            else
                "本步只输出上一步视图/组件类的核心方法：核心业务逻辑方法" +
                "（自绘/游戏类加 surfaceCreated/surfaceChanged/surfaceDestroyed 或 init，普通应用用 init 或普通方法即可）。" +
                "严格沿用上一步已定义的类名、字段名与类型，方法体必须写真实语句，禁止 TODO/注释空壳。"
        )
        val step4 = MainActivityAccess.StepSpecLike(
            title = "主入口 MainActivity",
            instruction = if (named)
                "本步输出完整主入口：一个 ```kotlin 代码块，输出 class MainActivity : Activity()，" +
                "onCreate 中实例化前面的视图/数据类并 setContentView，功能接线完整$anchors。" +
                "onCreate 需做手机适配：状态栏背景色与应用主题色一致，内容避让摄像头挖孔/刘海安全区。" +
                "package com.example.webapp、import 齐全、代码完整闭合。"
            else
                "本步输出完整主入口：一个 ```kotlin 代码块，输出 class MainActivity : Activity()，" +
                "onCreate 中实例化前面各步的类并 setContentView，把功能真正接起来。" +
                "onCreate 需做手机适配：状态栏背景色与应用主题色一致，内容避让摄像头挖孔/刘海安全区。" +
                "package com.example.webapp、import 齐全、代码完整闭合、可直接编译。"
        )
        return listOf(step1, step2, step3, step4)
    }

}


/**
 * [v12.15] 解耦层：PromptBuilder 无法直接引用 MainActivity 的私有内部类 StepSpec，
 * 这里给出最小同构类型，MainActivity 负责映射成真正的 StepSpec。
 */
object MainActivityAccess {
    data class StepSpecLike(
        val title: String,
        val instruction: String
    )
}
