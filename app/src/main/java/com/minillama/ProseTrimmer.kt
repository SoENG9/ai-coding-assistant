package com.minillama

/**
 * 废话清洗器（v4.3）。
 *
 * 1.5B 模型爱在代码块外写一大段解释（"制作一款…需要…"、"继续，你需要…"）。
 * 规则：输出里存在代码块（```）且块外纯文本（非空、非"文件：xxx"行）超过 2 行时，
 * 把块外文本全部折叠掉，只在开头留一行提示；≤2 行则原样保留（文件名行永远保留）。
 */
object ProseTrimmer {

    /** 「文件：MainActivity.kt」这类行是定位信息，永不折叠 */
    private val fileNameLine = Regex("^\\s*(文件|file|filename)\\s*[:：]", RegexOption.IGNORE_CASE)

    /** v4.8：分步标题行（"第二问（业务层）：生成…代码如下："）无论几行都折叠 */
    private val stepTitleLine = Regex(
        "^\\s*(第\\s*[一二三四五六1-9]\\s*步|第\\s*[一二三四五六1-9]\\s*问|业务层|数据层|渲染层|界面层|代码如下|生成.*代码如下)",
        RegexOption.IGNORE_CASE
    )

    /**
     * [v6.8] 代码块内的英文废话注释：2.6B 常在类体末尾吐一段
     * "// Note: The above code is a placeholder ..." / "// This implementation ..."，
     * 之前 trim 只折叠块外文字，块内这些原样留在成品里。
     * 只匹配以 Note/Note that/This/Here/The above 开头的整行注释，且不含任何代码符号，
     * 避免误删真正的代码注释。
     */
    private val inFenceProse = Regex(
        "^\\s*//\\s*(Note|NB|This|Here|The above|Above|Remember|Please note|In this|Below)\\b.*$",
        RegexOption.IGNORE_CASE
    )

    fun trim(src: String): String {
        if (!src.contains("```")) return src   // 纯文本回复（闲聊轮）不动

        // [v6.8] 先删代码块内的英文废话注释行，再做块外折叠
        val cleaned = StringBuilder()
        var inFenceClean = false
        for (l in src.lines()) {
            if (l.trimStart().startsWith("```")) { inFenceClean = !inFenceClean; cleaned.append(l).append('\n'); continue }
            if (inFenceClean && inFenceProse.containsMatchIn(l)) continue
            cleaned.append(l).append('\n')
        }
        val lines = cleaned.toString().lines()

        // v4.8：先判断是否存在"分步标题行"——存在即强制折叠（即使只有 1 行）
        var inFence = false
        var hasStepTitle = false
        for (l in lines) {
            if (l.trimStart().startsWith("```")) { inFence = !inFence; continue }
            if (!inFence && stepTitleLine.containsMatchIn(l)) { hasStepTitle = true; break }
        }

        // 统计块外纯文本行数
        inFence = false
        var proseCount = 0
        for (l in lines) {
            if (l.trimStart().startsWith("```")) { inFence = !inFence; continue }
            if (!inFence && l.isNotBlank() && !fileNameLine.containsMatchIn(l)) proseCount++
        }
        if (proseCount <= 2 && !hasStepTitle) return src   // ≤2 行且无分步标题，可容忍

        // 折叠：只保留围栏行、围栏内代码、文件名行；分步标题行一并删除
        val out = StringBuilder()
        inFence = false
        var collapsed = 0
        for (l in lines) {
            if (l.trimStart().startsWith("```")) { inFence = !inFence; out.append(l).append('\n'); continue }
            if (!inFence && l.isNotBlank() &&
                !fileNameLine.containsMatchIn(l) && !stepTitleLine.containsMatchIn(l)) { collapsed++; continue }
            out.append(l).append('\n')
        }

        // 压缩 3 行以上连续空行
        val squeezed = out.toString().replace(Regex("\n{3,}"), "\n\n").trimEnd()
        return "（说明文字已折叠，只保留代码）\n\n$squeezed"
    }

    /**
     * [v7.2] 方案1：删除代码块内"独占一行的孤立字面量"。
     * 2.6B 常在代码块开头/末尾吐一行裸 null / true / 数字 / 裸字符串，
     * 这不是合法语句，也不该进账本骨架。只删整行完全匹配字面量的行；
     * 含 = / 函数调用 / 关键字（return/val 等）的行一律保留，避免误删。
     */
    private val standaloneLiteral = Regex(
        """^(null|true|false|-?\d+(?:\.\d+)?|"[^"]*"|'[^']*')$""",
        RegexOption.IGNORE_CASE
    )

    fun dropJunkLines(src: String): String {
        if (src.isEmpty()) return src
        val out = StringBuilder()
        var inFence = false
        var dropped = 0
        for (l in src.lines()) {
            if (l.trimStart().startsWith("```")) {
                inFence = !inFence
                out.append(l).append('\n')
                continue
            }
            if (inFence && standaloneLiteral.matches(l.trim())) {
                dropped++
                continue
            }
            out.append(l).append('\n')
        }
        return if (dropped == 0) src else out.toString().trimEnd()
    }

    /**
     * [v7.2] 方案2：骨架步（第 1 步）剥离模型多写的 init 块。
     * specSkeleton 明令"不要写 init 块"，但 2.6B 仍会写；
     * specInit 本来就负责写 init（含 paint 初始化），剥掉不丢逻辑。
     * 只处理代码块内、行首就是 init { 的块，按花括号配平整段删除。
     */
    fun stripSkeletonInit(src: String): String {
        val initLineRegex = Regex("""^init\s*\{""")
        var inFence = false
        var offset = 0
        var initLineStart = -1
        var initOpenIdx = -1
        for (line in src.lines()) {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("```")) {
                inFence = !inFence
                offset += line.length + 1
                continue
            }
            if (inFence && initLineRegex.containsMatchIn(trimmed)) {
                initLineStart = offset
                initOpenIdx = offset + line.indexOf('{')
                break
            }
            offset += line.length + 1
        }
        if (initLineStart < 0 || initOpenIdx < 0) return src
        // 从 init 的 { 开始配平，找到对应的 }
        var depth = 0
        var closeIdx = -1
        for (i in initOpenIdx until src.length) {
            when (src[i]) {
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) { closeIdx = i; break } }
            }
        }
        if (closeIdx < 0) return src
        val result = src.substring(0, initLineStart) + src.substring(closeIdx + 1)
        return result.replace(Regex("\n{3,}"), "\n\n").trimEnd()
    }
}
