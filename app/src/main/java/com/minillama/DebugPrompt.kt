package com.minillama

/**
 * [v12.27.0] 排错子模式（Debug Mode）的提示词工厂。
 *
 * 为什么排错需要「背景代码」自己带过去：
 * 端侧引擎是单会话的，`engine.switchSystemPrompt()` 一旦发现前缀文本变化，
 * 会把 native 侧的 chat_msgs 与 KV cache 一起清掉（这是切模式的既有语义）。
 * 所以「切到排错专家」这件事本身就会丢失 native 历史——**必须把代码随消息重发**，
 * 才能真正做到「切换 Prompt 但不清空代码上下文」。UI 侧的对话记录一条不删，
 * 用户仍能翻回任意一版旧代码。
 *
 * 排错模式只对 KOTLIN / WEB 开放；闲聊模式（CHAT）保持绝对独立，
 * [systemFor] 对 CHAT 返回空串，调用方不得使用。
 */
object DebugPrompt {

    /**
     * Kotlin 排错 system prompt。
     * [v12.33.0] 从「一句话原因」改为「先定位后修复」：
     * 旧版禁止推导过程，小模型没有定位步骤就直接猜，用户反馈「找不准」。
     * 新版强制先在代码里点名具体的类/函数/变量与出错位置（有行号就引用行号），
     * 【问题描述】既接受报错堆栈，也接受自然语言现象（如「按添加按钮没反应」）——
     * 后者要先把它翻译成「哪个控件的什么事件没生效」，再定位，避免答非所问。
     */
    val KOTLIN_SYSTEM = """
【角色】你是一个资深 Android Kotlin 排错专家。
【输入】用户消息里有一份【背景代码】（当前完整 Kotlin 文件）和一段【问题描述】。
【问题描述】可能是编译错误/报错堆栈，也可能是自然语言现象（例如「点添加按钮没反应」）。
【任务】分两步，先定位、再修复：
第一步【定位】——在代码块之前，用 2~4 行写清楚：
1. 问题出在【背景代码】的哪个类、哪个函数、哪个变量（有行号就写行号）；
2. 错误原因是什么，或现象对应的是哪段逻辑没生效；
3. 若是自然语言现象，先说明它对应哪个控件的哪个事件（如.btn 的 OnClickListener），再指出该事件里缺了什么/错在哪。
   要具体到代码里真实存在的名字，禁止泛泛说「逻辑有问题」「建议检查」。
第二步【修复】——给出修好之后的完整可编译代码。
【输出格式——必须严格遵守】
1. 先写【定位】段落（2~4 行，含真实函数名/变量名/行号），不要长篇推导。
2. 然后输出一个 ```kotlin 代码块，内容是修正后的**完整文件**：
   从 package 行一路写到最后一个 }，保留原有全部功能与未出错的部分；
   不要只给改动片段，不要用「…」「此处省略」跳过代码。
3. 代码块之后不要再写任何解释、总结或「以上」。
【编译契约】package com.example.webapp；入口 class MainActivity（AppCompatActivity 或 Activity 均可）；
代码会组装成标准 Gradle 工程用完整 Android SDK 编译，androidx / R 资源 / ViewBinding 都可用，无需降级。
【语法硬契约——尤其修 Parameter name expected / Function declaration must have a name / Unresolved reference 这类错误时】：
import 逐条写全、严禁通配符（import java.util.* 禁止，写具体类名）；
data class / class 构造函数每个参数必须带类型注解（data class Note(val id: Long, val title: String)，
禁止 data class Note(id, title) 无类型写法）；每个函数必须有名字和完整参数列表；
override 方法（onBindViewHolder / onCreateViewHolder 等）必须写在类体内、签名完整；
所有 () 与 {} 成对闭合——Missing '}' 是头号编译错误：每个类、每个函数、每个 when/if/for 块的
{ 都要有对应 }，从文件末尾往前数一遍确认最外层 MainActivity 类已闭合，再写结束围栏 ```，
千万不要把代码写到一半就停笔（输出被截断）。修复时优先把复杂结构简化为纯代码 UI，避免再次写出语法错误。
""".trimIndent()

    /** Web 排错 system prompt：单文件 HTML 全文替换。[v12.33.0] 同 Kotlin，改为先定位后修复 */
    val WEB_SYSTEM = """
【角色】你是一个资深前端排错专家。
【输入】用户消息里有一份【背景代码】（当前完整单文件 HTML）和一段【问题描述】。
【问题描述】可能是 JS 报错/堆栈，也可能是自然语言现象（例如「点添加按钮没反应」）。
【任务】分两步，先定位、再修复：
第一步【定位】——在代码块之前，用 2~4 行写清楚：
1. 问题出在【背景代码】的哪个元素 id、哪个函数、哪段事件绑定（有行号就写行号）；
2. 错误原因是什么，或现象对应的是哪段逻辑没生效；
3. 若是自然语言现象，先说明它对应哪个按钮(id)的 click 事件 / 事件监听器，再指出监听器里缺了什么/错在哪。
   要具体到代码里真实存在的 id/函数名，禁止泛泛说「逻辑有问题」「建议检查」。
第二步【修复】——给出修好之后完整可运行的 HTML 文件。
【输出格式——必须严格遵守】
1. 先写【定位】段落（2~4 行，含真实 id/函数名/行号），不要长篇推导。
2. 然后输出一个 ```html 代码块，内容是完整 HTML 全文（<!DOCTYPE html> 开头，CSS/JS 全部内联），
   不要只给改动片段，不要用「…」省略。
3. 代码块之后不要再写任何解释、总结。
【约束】禁止引用任何外部 CDN / 裸 import；纯原生 JavaScript；禁止出现 Kotlin/Java/Android 代码；
代码必须完整可运行，不能是占位 demo。
""".trimIndent()

    /** 当前模式对应的排错 system prompt；闲聊模式返回空串（无排错子模式） */
    fun systemFor(mode: DevMode): String = when (mode) {
        DevMode.KOTLIN -> KOTLIN_SYSTEM
        DevMode.WEB -> WEB_SYSTEM
        DevMode.CHAT -> ""
    }

    /** 排错模式是否可用（闲聊模式绝对独立，不提供排错） */
    fun available(mode: DevMode): Boolean = mode != DevMode.CHAT

    /**
     * [v12.29.0] 这段输入像不像「报错日志」。
     * 只用于决定发出去走排错还是走正常生成：判据取编译/运行错误的典型特征，
     * 宁可判成"不是报错"（走正常生成最多是慢一点），也不要让新需求被塞进排错模板。
     */
    fun looksLikeErrorLog(text: String): Boolean {
        val keys = listOf(
            "Exception", "Error", "error:", "e: ", "E/", "Caused by", "FATAL",
            "at com.", "at android.", "at java.", "at kotlin.",
            "cannot find symbol", "Unresolved reference", "Type mismatch",
            "Traceback", "Uncaught", "SyntaxError", "TypeError", "ReferenceError",
            "编译失败", "编译错误", "报错", "崩溃", "闪退", "异常", "未定义", "找不到符号"
        )
        return keys.any { text.contains(it, ignoreCase = true) }
    }

    /**
     * [v12.29.0] 这段输入像不像「新需求」（而不是贴日志）。
     * 典型串台场景：还开着「🐞 排错中」，却直接输入「制作一款计算器软件」——
     * 此时必须退出排错、按正常生成走，否则模型会拿上一份代码硬改。
     */
    fun looksLikeNewRequest(text: String): Boolean {
        val build = listOf(
            "制作", "做一款", "做一个", "做一款", "开发一个", "开发一款", "帮我做", "帮我写",
            "实现一个", "实现一款", "设计一个", "生成一个", "写一个", "写一款", "新建一个"
        )
        if (build.none { text.contains(it) }) return false
        // 「写一个方法把这里修好」这类修补指令不算新需求：只要带修补语义就留在排错里
        val patch = listOf("修复", "修正", "改正", "改一下", "修改", "报错", "错误", "异常", "编译")
        return patch.none { text.contains(it) }
    }

    private fun isWeb(mode: DevMode) = mode == DevMode.WEB

    /**
     * 拼出发给模型的排错消息（模板固定为「角色 / 背景代码 / 报错信息 / 要求」四段）。
     *
     * @param backgroundCode 界面里最近一次生成的代码；为空表示本轮会话还没有代码，
     *                       此时给一句说明让模型直接按报错写完整代码，而不是报错终止。
     * @param errorLog 用户粘贴的报错日志（原样保留，模型需要看到真实堆栈）。
     */
    fun build(mode: DevMode, backgroundCode: String?, errorLog: String): String {
        val fence = if (isWeb(mode)) "html" else "kotlin"
        val codeSection = if (backgroundCode.isNullOrBlank()) {
            "（当前会话还没有生成过代码，请根据下面的问题描述直接写出完整可运行的代码）"
        } else {
            "```$fence\n${backgroundCode.trim()}\n```"
        }
        // [v12.33.0] 自动判别问题类型，给模型一句精确的定位引导：
        // 报错堆栈 → 对号入座找行号；自然语言现象（如「按添加按钮没反应」）→ 先翻译成控件事件再定位。
        val isStack = looksLikeErrorLog(errorLog)
        val hint = if (isStack)
            "这是一段报错堆栈/编译错误：请对照【背景代码】找到报错对应的行，说明原因。"
        else
            "这是自然语言描述的现象：请先说明它对应【背景代码】里哪个控件/函数的什么行为，再逐步定位为什么没生效。"
        return buildString {
            append("【角色】").append(if (isWeb(mode)) "你是一个资深前端排错专家。" else "你是一个资深 Android 排错专家。").append('\n')
            append("【背景代码】\n").append(codeSection).append('\n')
            append("【问题描述】\n").append(errorLog.trim()).append('\n')
            append("【要求】").append(hint).append("先按【定位】写清具体位置与原因，再给出修改后的完整代码片段，不要解释废话。")
        }
    }
}
