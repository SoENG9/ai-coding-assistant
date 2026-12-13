package com.minillama.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

/**
 * [v10.0] 轻量 Kotlin 语法高亮（One Dark 配色）。
 *
 * 性能要点：本类是**纯函数、无状态、无 Android View 依赖**，可在后台线程安全调用。
 * CodeBlock 里用 LaunchedEffect(Dispatchers.Default) 调用它，解析完成后再更新 State，
 * 绝不在主线程每次重组时做全量解析（符合用户"异步语法高亮"要求）。
 */
object SyntaxHighlighter {

    private val KEYWORDS = setOf(
        "package", "import", "class", "data", "enum", "sealed", "object", "interface",
        "fun", "val", "var", "private", "public", "protected", "internal", "override",
        "abstract", "open", "final", "const", "lateinit", "vararg", "suspend", "inline",
        "return", "if", "else", "when", "for", "while", "do", "break", "continue",
        "in", "is", "as", "try", "catch", "finally", "throw", "this", "super", "true",
        "false", "null", "new", "by", "where", "init", "companion", "constructor"
    )
    private val TYPES = setOf(
        "String", "Int", "Long", "Float", "Double", "Boolean", "Char", "Byte", "Short",
        "Unit", "Any", "List", "MutableList", "Map", "Set", "Array", "Context", "Canvas",
        "Paint", "View", "SurfaceView", "MotionEvent", "Bundle", "Thread", "StringBuilder"
    )

    /** 单个 token 的类别 */
    private enum class Kind { NORMAL, KEYWORD, STRING, NUMBER, COMMENT, TYPE, FUNC, ANNO }

    /**
     * [v12.30.0] ANR 修复：高亮 span 数量必须设上限。
     *
     * 旧实现把每一个标点/空格都单独 `withStyle` 成一个 span，一段 6000 字的代码
     * 会产生数千个 span；Compose 在 android.text.StaticLayout 里会给每个 span
     * 新建一个 TextPaint（native 分配），主线程一次布局就能卡 5 秒 → 输入分发超时 ANR。
     * 这里的日志栈正是 StaticLayoutFactory → TextLayout → AndroidParagraph。
     *
     * 对策：① 相邻同类 token 合并成一个 span；② span 总数 / 代码长度超阈值时
     * 直接返回无样式的纯文本——代码仍可完整显示、复制、打包，只是没有彩色。
     */
    private const val MAX_HIGHLIGHT_CHARS = 5000
    private const val MAX_SPANS = 600

    fun highlight(code: String): AnnotatedString {
        if (code.length > MAX_HIGHLIGHT_CHARS) return AnnotatedString(code)
        val perLine = code.split('\n').map(::coalesce)
        if (perLine.sumOf { it.size } > MAX_SPANS) return AnnotatedString(code)
        return buildAnnotatedString {
            perLine.forEachIndexed { li, tokens ->
                if (li > 0) append('\n')
                tokens.forEach { (text, kind) -> withStyle(style = kind.toStyle()) { append(text) } }
            }
        }
    }

    /** 相邻同类别 token 合并：把「a + . + foo + ( + )」压成一个 FUNC span */
    private fun coalesce(line: String): List<Pair<String, Kind>> {
        val out = ArrayList<Pair<String, Kind>>()
        var buf = StringBuilder()
        var current: Kind? = null
        for ((text, kind) in tokenize(line)) {
            if (kind == current) {
                buf.append(text)
            } else {
                if (current != null) out += buf.toString() to current!!
                buf = StringBuilder().append(text)
                current = kind
            }
        }
        if (current != null) out += buf.toString() to current!!
        return out
    }

    private fun Kind.toStyle() = when (this) {
        Kind.NORMAL -> SpanStyle(color = AppColors.Text)
        Kind.KEYWORD -> SpanStyle(color = AppColors.SynKeyword, fontWeight = FontWeight.Bold)
        Kind.STRING -> SpanStyle(color = AppColors.SynString)
        Kind.NUMBER -> SpanStyle(color = AppColors.SynNumber)
        Kind.COMMENT -> SpanStyle(color = AppColors.SynComment, fontStyle = FontStyle.Italic)
        Kind.TYPE -> SpanStyle(color = AppColors.SynType)
        Kind.FUNC -> SpanStyle(color = AppColors.SynFunc)
        Kind.ANNO -> SpanStyle(color = AppColors.Synanno)
    }

    /** 行级 tokenizer：先切出注释/字符串，再按标识符边界切词 */
    private fun tokenize(line: String): List<Pair<String, Kind>> {
        val out = mutableListOf<Pair<String, Kind>>()
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                // 行注释：从 // 到行尾
                c == '/' && i + 1 < line.length && line[i + 1] == '/' -> {
                    out += line.substring(i) to Kind.COMMENT
                    break
                }
                // 字符串/字符字面量
                c == '"' || c == '\'' -> {
                    val quote = c
                    var j = i + 1
                    while (j < line.length) {
                        if (line[j] == '\\') { j += 2; continue }
                        if (line[j] == quote) { j++; break }
                        j++
                    }
                    out += line.substring(i, j.coerceAtMost(line.length)) to Kind.STRING
                    i = j
                }
                // 注解 @Xxx
                c == '@' -> {
                    var j = i + 1
                    while (j < line.length && (line[j].isLetterOrDigit() || line[j] == '_')) j++
                    out += line.substring(i, j) to Kind.ANNO
                    i = j
                }
                // 标识符 / 关键字 / 类型 / 函数名
                c.isLetter() || c == '_' -> {
                    var j = i + 1
                    while (j < line.length && (line[j].isLetterOrDigit() || line[j] == '_')) j++
                    val word = line.substring(i, j)
                    var k = j
                    while (k < line.length && line[k] == ' ') k++
                    val kind = when {
                        word in KEYWORDS -> Kind.KEYWORD
                        word[0].isUpperCase() || word in TYPES -> Kind.TYPE
                        k < line.length && line[k] == '(' -> Kind.FUNC
                        else -> Kind.NORMAL
                    }
                    out += word to kind
                    i = j
                }
                // 数字
                c.isDigit() -> {
                    var j = i + 1
                    while (j < line.length && (line[j].isDigit() || line[j] == '.' || line[j] == 'f' ||
                        line[j] == 'L' || line[j] == '_')) j++
                    out += line.substring(i, j) to Kind.NUMBER
                    i = j
                }
                else -> {
                    out += c.toString() to Kind.NORMAL
                    i++
                }
            }
        }
        return out
    }
}
