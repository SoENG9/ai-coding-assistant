package com.minillama

import java.util.Locale

/** 从模型回复中解析出的一个代码块 */
data class CodeBlock(val language: String, val code: String)

object CodeBlockParser {

    private val fenceRegex = Regex("```\\s*([\\w+#.-]*)\\s*\\n([\\s\\S]*?)```")

    /** 提取所有 ```language ... ``` 代码块；若无语言标记则尝试从首行推断文件名后缀 */
    fun parse(text: String): List<CodeBlock> {
        return fenceRegex.findAll(text).map { m ->
            val lang = m.groupValues[1].ifBlank { guessLanguage(m.groupValues[2]) }
            CodeBlock(lang, m.groupValues[2].trimEnd())
        }.toList()
    }

    /**
     * [v15.0.19] 宽松解析：兼容「输出被 token 预算截断、结束围栏 ``` 没写出来」的代码块。
     *
     * 背景（真机 v15.0.18 日志）：自动排错时 AI 把修复代码写到一半就到 token 上限，
     * 只输出了开头 ```kotlin 没有结尾 ```。界面用 formatContent 的宽松逻辑仍把它渲染成
     * 代码块，但本对象的 [parse] 正则要求成对围栏 → 解析为空 → 自动应用失败，用户看到
     * 「AI 已给出修复方案，但未识别到代码块，请手动复制应用」。
     *
     * 策略（保守，先严格后宽松）：
     *   1) 严格 [parse] 有任何结果就直接用，行为与旧版完全一致；
     *   2) 严格结果为空、且存在「落单的开头围栏 ```lang\n」时，把该围栏之后到文末的
     *      全部内容作为一个代码块返回（语言取围栏标记，缺省用内容推断）。
     *
     * 这样既不影响正常成对围栏，又能让半截修复稿被下游识别/应用。截断的代码本身
     * 往往编译不过，但至少能被自动应用、并触发后续「编译失败→再排错」闭环，而不是
     * 卡在「未识别到代码块」这个死提示上。
     */
    fun parseLenient(text: String): List<CodeBlock> {
        val strict = parse(text)
        if (strict.isNotEmpty()) return strict
        val openRegex = Regex("""```\s*([\w+#.-]*)[ \t]*\r?\n""")
        val lastOpen = openRegex.findAll(text).lastOrNull() ?: return emptyList()
        val body = text.substring(lastOpen.range.last + 1).trimEnd()
        if (body.isBlank()) return emptyList()
        val lang = lastOpen.groupValues[1].ifBlank { guessLanguage(body) }
        return listOf(CodeBlock(lang, body))
    }

    private fun guessLanguage(code: String): String {
        val head = code.lines().take(5).joinToString("\n")
        return when {
            head.contains("fun main") || head.contains("import androidx") || head.contains(": AppCompatActivity") -> "kotlin"
            head.contains("public class") || head.contains("public static void main") -> "java"
            head.contains("def ") || head.contains("import ") && head.contains("print(") -> "python"
            head.contains("#include") || head.contains("int main(") -> "cpp"
            head.trimStart().startsWith("<") -> "xml"
            head.contains("{") && head.contains("\"") -> "json"
            else -> "txt"
        }
    }

    /** 根据语言给出保存用的文件扩展名 */
    fun extension(language: String): String = when (language.lowercase(Locale.ROOT)) {
        "kotlin", "kt" -> "kt"
        "java" -> "java"
        "python", "py" -> "py"
        "cpp", "c++", "cc", "c" -> "cpp"
        "xml" -> "xml"
        "json" -> "json"
        "javascript", "js", "typescript", "ts" -> "js"
        "html" -> "html"
        "css" -> "css"
        "sql" -> "sql"
        "shell", "bash", "sh" -> "sh"
        "gradle", "groovy" -> "gradle"
        else -> "txt"
    }

    /** 生成合理的文件名：Main + 时间戳，避免覆盖 */
    fun suggestFileName(language: String): String {
        val base = when (language.lowercase(Locale.ROOT)) {
            "kotlin", "kt" -> "Generated"
            "java" -> "Generated"
            "python", "py" -> "generated"
            else -> "generated"
        }
        val ts = java.text.SimpleDateFormat("MMdd_HHmmss", Locale.getDefault()).format(java.util.Date())
        return "${base}_$ts.${extension(language)}"
    }
}
