package com.minillama

/**
 * 敷衍生成硬闸（v4.4 第 7 道拦截网）。
 *
 * 代码意图下，模型输出必须满足：
 *   ① 含 Markdown 代码块（```）；
 *   ② 代码块内非空代码行 >= 5；
 *   ③ 不含 Python/C 代码特征（LanguageGuard 全流扫描漏网时兜底）。
 * 任一不满足 → 判定"敷衍生成"，不显示该稿，直接带批评意见重写。
 */
object CodeQualityGate {

    data class Result(val ok: Boolean, val reason: String = "", val critique: String = "")

    /**
     * @param minLines 代码块最少行数，默认 5。
     *   v5.7：分步第 1 步（只要求 data class Point，本来 1~2 行）传 1，
     *   否则"模型越守规矩越被打回"——敷衍闸和三步模板自相矛盾，3 稿全拦，步骤卡死。
     * @param stepHint 分步模式下传当前步骤说明，拼进批评意见，告诉模型"本步无需凑行数"。
     */
    fun check(
        text: String,
        intent: IntentRouter.Intent,
        mode: DevMode,
        minLines: Int = 5,
        stepHint: String = ""
    ): Result {
        // 闲聊/问候轮本来就是纯文本，不检查代码结构
        if (intent != IntentRouter.Intent.CODE) return Result(true)

        // [v12.5] 打回指令里的围栏语言必须跟当前模式一致，否则 Java/Web 模式
        // 被打回时收到"请输出 ```kotlin"，等于主动把模型往错误语言上引。
        // [v12.18.2·L4] 删掉 CHAT 死分支：本函数在 intent != CODE 时已提前放行，
        // CHAT 永远走不到这里（旧版给 CHAT 配 "kotlin" 围栏是纯死代码，有阅读歧义）。
        val fence = if (mode == DevMode.WEB) "html" else "kotlin"

        if (!text.contains("```")) {
            // [v6.0] 明确"拒绝式"措辞：2.6B 模型在长对话里容易一直输出解释，
            // 温和的"请给出代码"压不住，必须点名上一条被拒 + 逐字指定输出格式。
            return Result(false, "输出中没有 Markdown 代码块，只有纯文本解释",
                "你的上一条回复被系统拒绝：整段都是文字解释，没有任何代码块。现在重新输出：第一行必须直接写 ```$fence（前面不允许任何前言、说明或\"好的\"），第二行起是完整代码，代码写完后单独一行写 ``` 结束。除此之外不要输出任何文字。")
        }

        var inFence = false
        var codeLines = 0
        for (line in text.lines()) {
            if (line.trimStart().startsWith("```")) { inFence = !inFence; continue }
            if (inFence && line.isNotBlank()) codeLines++
        }
        if (codeLines < minLines) {
            return if (stepHint.isNotBlank()) {
                Result(false, "代码块只有 $codeLines 行代码（少于 $minLines 行）",
                    "本步要求：$stepHint。本步只输出这一小段代码，行数少是正常的，不要凑行数、不要添加本步之外的类或函数，原样完整输出放进 ```$fence 代码块。")
            } else {
                Result(false, "代码块只有 $codeLines 行代码（少于 $minLines 行）",
                    "请继续上面的需求，把代码写完整：包含 import、类定义和至少 $minLines 行有效实现，全部放进 ```$fence 代码块。")
            }
        }

        // [v12.5] 必须按模式扫描：旧版不带 mode，Java 模式会拿 Android 禁止的
        // "extends / public void" 等特征去审自己的合法 Java，连续 3 稿被误判为外语。
        val py = LanguageGuard.findForeignLanguage(text, mode)
        if (py != null) {
            // v4.7 正面锚定：不提"禁止 Python"，直接给目标语言第一行，避免激活错误语言 token
            val anchor = when (mode) {
                DevMode.WEB     -> "输出单文件 HTML，第一行写 <!DOCTYPE html>"
                DevMode.CHAT    -> "用中文自然语言回答"
                DevMode.KOTLIN  -> "用 Kotlin 语言，第一行写 package com.example.webapp"
            }
            return Result(false, "代码里仍有其他语言特征「$py」",
                "请继续上面的需求，$anchor，随后给出完整代码并放进代码块。代码块之外不要写解释。")
        }

        // [v11.8] Web 模式专属：拦截照抄 prompt 示例的「Hello World 占位方块」敷衍输出。
        // 判定条件刻意保守——必须同时满足：①出现 Hello World；②代码里没有任何用户交互事件
        // （点击/输入/键盘/触摸/指针）。正常实现的功能页几乎都有交互，不会被误伤。
        if (mode == DevMode.WEB) {
            val lower = text.lowercase()
            val hasHelloWorld = lower.contains("hello world") || lower.contains("hello,world")
            val hasInteraction = lower.contains("addeventlistener") || lower.contains("onclick") ||
                lower.contains("oninput") || lower.contains("onkeydown") || lower.contains("onkeyup") ||
                lower.contains("ontouch") || lower.contains("onmousedown") || lower.contains("onpointer") ||
                lower.contains("onchange")
            if (hasHelloWorld && !hasInteraction) {
                return Result(false, "Web 输出只是 Hello World 占位方块 demo，没有实现用户要的功能",
                    "你的上一条回复被系统拒绝：只输出了 Hello World 示例/占位方块，没有实现用户的真实需求。" +
                    "现在重新输出完整单文件 HTML：第一行写 <!DOCTYPE html>，标题与界面按用户需求重写，" +
                    "必须包含真实的交互逻辑（用 addEventListener 绑定点击/输入/键盘等事件），" +
                    "不要照抄任何示例里的方块、Hello World 标题或占位颜色。")
            }
        }

        return Result(true)
    }
}
