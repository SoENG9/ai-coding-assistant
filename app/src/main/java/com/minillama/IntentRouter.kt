package com.minillama

/**
 * 意图路由器（v4.2）。
 *
 * 修复「输入'你好'却吐一坨 Kotlin 代码」：只有用户真的在提编程需求时才注入
 * 代码生成的 System Prompt；日常问候/闲聊切到轻量提示词，让模型自然回复。
 *
 * 三种意图对应三套 System Prompt，切换通过 engine.switchSystemPrompt() 完成
 * （native 侧前缀 MISS 会自动清 KV 重算，等价于开新会话，1–3 秒）。
 */
object IntentRouter {

    /** [v12.34.1] classify 的问候拆段正则提为单例，杜绝主线程反复 new Matcher */
    private val RE_CLASSIFY_SPLIT = Regex("[\\s,，。.!！?？~～、;；:：]+")

    enum class Intent { GREETING, CODE, CHAT }

    /** 问候/闲聊：轻量提示词，禁止输出代码 */
    const val GREETING_PROMPT: String =
        "你是一个友好的中文助手。用户正在和你打招呼或闲聊。" +
        "请用中文自然、简短地回复（一两句话即可），语气亲切。" +
        "不要输出任何代码、代码块或技术教程。"

    /** 普通问答：轻量提示词，不主动写代码 */
    const val CHAT_PROMPT: String =
        "你是一个乐于助人的中文助手。请用中文清晰、简短地回答用户的问题。" +
        "除非用户明确要求写代码，否则不要输出代码块。"

    /** 问候词集合：输入按标点/空白拆分后，每一段都命中才算问候 */
    private val greetings = setOf(
        "你好", "您好", "hello", "hi", "hey", "嗨", "哈喽", "喂",
        "你是谁", "你是干什么的", "你是做什么的", "你叫什么", "你能做什么", "你会什么",
        "自我介绍", "介绍自己", "介绍一下你自己", "介绍下自己",
        "谢谢", "多谢", "感谢", "thanks", "thank", "thank you", "thx",
        "再见", "拜拜", "晚安", "早安", "早上好", "中午好", "下午好",
        "在吗", "在不", "好的", "嗯", "哦", "哈哈", "ok", "okay", "hello world",
        "辛苦了", "最近怎么样", "在不在",
        // [v12.9] 天气类寒暄（无城市名的问候式天气提问自动走闲聊路由）
        "今天天气", "今天天气如何", "今天天气怎么样", "天气怎么样", "天气如何", "今天天气好吗"
    )

    /** 模糊追问：沿用上一次意图，避免「继续」把代码上下文切没了 */
    private val vagueFollowUps = setOf(
        "继续", "接着写", "接着", "下一步", "然后", "然后呢", "再来", "重写",
        "再写", "换个", "换一个", "就这样", "可以了", "运行", "不行", "报错了",
        "自动添加", "自动添加这些功能", "你来添加", "你添加", "添加这些功能",
        "加上", "加上这个功能", "改进一下", "完善一下", "优化一下", "照这个写"
    )

    /** 编程需求关键词：命中才开 Android/Web 模式 */
    private val codeRegex = Regex(
        "写(一|个|一|段|一份|一下|下)|帮我写|代码|编程|实现|生成|函数|变量|数据类|控件|布局|组件|" +
        "页面|界面|动画|线程|循环|修复|报错|调试|编译|打包|apk|sdk|api|kotlin|java|xml|html|css|" +
        "javascript|canvas|view|intent|activity|fragment|textview|android|app|" +
        "游戏|贪吃蛇|制作|做一个|开发|应用|程序|脚本",
        RegexOption.IGNORE_CASE
    )

    /** [v12.34.1] 游戏词：纯 contains，去掉函数体内 new Regex（主线程 new Matcher → ANR 源）。 */
    private val GAME_WORDS = listOf(
        "游戏", "贪吃蛇", "俄罗斯方块", "赛车", "打砖块", "小游戏", "坦克", "飞机大战",
        "平台跳跃", "消消乐", "扫雷", "迷宫", "台球", "乒乓", "flappy", "snake", "tetris",
        "game", "playable"
    )

    /**
     * [v12.3] 用户是否明确要「游戏 / 动画 / 自定义画布」类作品。
     * 用途：审查器只在真·游戏需求时才套 SurfaceView 游戏骨架检查，
     * 避免「记事本 / 计算器 / 软件 / 工具」等需求被误判成游戏并弹游戏提示。
     * 保守策略：只有命中明确的游戏词才算游戏；其余一律按普通应用处理。
     */
    fun isGameRequest(text: String): Boolean {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return false
        return GAME_WORDS.any { t.contains(it) }
    }

    /** 模糊追问：短且命中追问词（「继续」「接着写」等） */
    fun isVagueFollowUp(text: String): Boolean {
        val t = text.trim().lowercase()
        return t.isNotEmpty() && t.length <= 8 && vagueFollowUps.any { t == it || t.startsWith(it) }
    }

    /**
     * 分类用户输入。
     * @param previous 上一次的意图（用于「继续」这类模糊追问保持上下文）
     */
    fun classify(text: String, previous: Intent? = null): Intent {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return previous ?: Intent.CHAT

        // 模糊追问：短且命中追问词 → 沿用上次意图（默认 CODE，因为只有代码轮才有"下一步"）
        if (t.length <= 8 && vagueFollowUps.any { t == it || t.startsWith(it) }) {
            return previous ?: Intent.CODE
        }

        // 问候：按标点/空白拆段，全部命中问候词才算（"你好，你是谁" ✓；"你好写个代码" ✗）
        // [v12.34.1] split 正则提为单例，避免每次调用 new Regex/Matcher
        val segments = t.split(RE_CLASSIFY_SPLIT).filter { it.isNotBlank() }
        if (segments.isNotEmpty() && segments.all { it in greetings }) return Intent.GREETING

        // 代码会话继承：上一轮是代码意图时，后续非问候输入默认继续写代码。
        // 修复截图里「自动添加这些功能」「你来添加」被误判为闲聊、绕过审查的问题。
        if (previous == Intent.CODE) return Intent.CODE

        if (codeRegex.containsMatchIn(t)) return Intent.CODE
        return Intent.CHAT
    }
}
