package com.minillama

/**
 * [v12.18.2·H1] 分步 Kotlin 产物合并器。
 *
 * 背景：Kotlin 向导 4 步的产物分散在 4 条消息里（数据类 → 视图类 → 方法 → MainActivity），
 * 端侧编译此前只取"最后一段代码块"，前面的类全部缺失，必编译失败。
 * 这里把全部 Kotlin 块合并成一个可编译单文件：
 *   ① package 行：取第一个出现 package 的块，全文件只保留一行；
 *   ② import：跨块去重、保持首次出现顺序；
 *   ③ 顶层声明（class / object / interface / fun）：按名去重（先出现者优先），
 *      后续块里模型重复粘贴的同名类直接丢弃，避免重复声明编译错误。
 *
 * 只做结构级合并，不改任何语句内容。
 */
object KotlinSourceMerger {

    private val PACKAGE_LINE = Regex("""^\s*package\s+[\w.]+[^;\n]*;?\s*$""")

    /**
     * 顶层声明头。修饰符必须紧跟行首且自带尾部空白（\s+）：
     * [v12.18.2] 旧版用 `(...)?\s*` 允许吞掉行首缩进，类体内缩进的 fun 也被当成
     * 顶层声明，类体被拦腰截断。现在缩进声明天然不命中。
     */
    private val DECL_HEAD = Regex(
        """(?m)^((?:private|internal|public|open|abstract|sealed|data|enum)\s+)*(class|object|interface|fun)\s+(\w+)"""
    )

    /** 单个合并结果 */
    data class Merged(
        val packageLine: String,        // 不含 "package " 前缀的包名；无 package 行为空串
        val imports: List<String>,      // 去重后的 import 语句（含 "import " 前缀）
        val declarations: List<String>, // 去重后的顶层声明全文
        val strayLines: List<String>    // 无法归入声明的零散行（兜底保留，避免丢内容）
    ) {
        /** 拼成完整文件文本 */
        fun toFileText(): String = buildString {
            if (packageLine.isNotBlank()) append("package ").append(packageLine).append("\n\n")
            imports.forEach { append(it).append('\n') }
            if (imports.isNotEmpty()) append('\n')
            declarations.forEach { append(it).append("\n\n") }
            if (strayLines.isNotEmpty()) append(strayLines.joinToString("\n")).append('\n')
        }.trimEnd() + "\n"
    }

    /**
     * 合并多个 Kotlin 源块（每个块是剥离 ``` 围栏后的纯代码），拼成完整文件文本。
     */
    fun merge(blocks: List<String>): String = mergeDetailed(blocks).toFileText()

    fun mergeDetailed(blocks: List<String>): Merged {
        var packageLine = ""
        val imports = LinkedHashSet<String>()
        val decls = LinkedHashMap<String, String>() // key -> 全文（先出现者优先）
        val stray = mutableListOf<String>()
        val seenKeys = HashSet<String>()

        for (raw in blocks) {
            val body = raw.trim()
            if (body.isEmpty()) continue

            // ① package 行（取第一个出现的）
            body.lines().firstOrNull { PACKAGE_LINE.matches(it) }?.let { line ->
                if (packageLine.isBlank()) {
                    packageLine = line.trim().removePrefix("package").trim()
                        .trim(';').substringBefore("//").trim()
                }
            }

            // ② 逐行分流：import 收集；package 行跳过；其余进声明切分
            val nonImport = StringBuilder()
            for (line in body.lines()) {
                val t = line.trim()
                when {
                    t.startsWith("import ") -> imports.add(t.substringBefore("//").trim())
                    PACKAGE_LINE.matches(line) -> { /* 已单独处理 */ }
                    else -> nonImport.append(line).append('\n')
                }
            }

            // ③ 顶层声明切分 + 按名去重
            val rest = nonImport.toString()
            val parts = splitTopLevel(rest)
            if (parts.isEmpty()) {
                if (rest.isNotBlank()) stray.add(rest.trim())
                continue
            }
            for (text in parts) {
                val head = DECL_HEAD.find(text)
                val kind = head?.groupValues?.get(2).orEmpty()
                val name = head?.groupValues?.get(3).orEmpty()
                val key = when {
                    kind == "fun" -> "fun $name/${funParamCount(text)}" // fun 按名+参数个数粗去重
                    kind.isBlank() || name.isBlank() -> "#${text.hashCode()}"   // 异常兜底：不去重
                    else -> "$kind $name"
                }
                if (seenKeys.add(key)) decls[key] = text
                // 同名重复：丢弃后出现者（模型把前面的类又粘了一遍）
            }
        }
        return Merged(packageLine, imports.toList(), decls.values.toList(), stray)
    }

    private fun funParamCount(text: String): Int {
        val params = text.substringAfter("fun ", "").substringBefore(')')
        return if (params.isBlank()) 0 else params.split(',').size
    }

    /**
     * 按 brace 配平切出顶层声明全文。只认行首声明头（缩进的类内方法不命中）；
     * 单表达式 fun（无大括号）回退为"取到行尾"。声明之间散落的注释行不保留（仅注释，可丢）。
     */
    private fun splitTopLevel(body: String): List<String> {
        if (body.isBlank()) return emptyList()
        val heads = DECL_HEAD.findAll(body).toList()
        if (heads.isEmpty()) return emptyList()

        // 第一遍：给每个声明头算跨度。
        // [v12.18.2] 无大括号声明（如 data class Note(...)）不能吞后面块的大括号——
        // 自己的大括号若出现在下一个声明头之后，视为无体声明，跨度止于行尾。
        val spans = mutableListOf<Triple<Int, Int, Int>>() // start, endExclusive(体闭合+1), nextHeadStart
        for (i in heads.indices) {
            val start = heads[i].range.first
            val nextHead = if (i + 1 < heads.size) heads[i + 1].range.first else body.length
            val brace = firstBraceAfter(body, start, nextHead)
            val close = if (brace >= 0) findBodyClose(body, brace) else -1
            val end = if (close >= 0 && close < nextHead) close + 1
            else body.indexOf('\n', start).let { if (it < 0 || it > nextHead) nextHead else it + 1 }
            spans.add(Triple(start, end, nextHead))
        }

        // 第二遍：落在前一个有效声明跨度内的头属于其内部（模型可能把类内方法顶格写），剔除
        val out = mutableListOf<String>()
        var cursor = -1
        for (i in heads.indices) {
            val (start, end, _) = spans[i]
            if (start < cursor) continue // 在上一个声明体内
            cursor = end
            val text = body.substring(start, end.coerceAtMost(body.length)).trim()
            if (text.isNotBlank()) out.add(text)
        }
        return out
    }

    /** 从 from 起找第一个非注释/非字符串的 '{'；越过 limit（下一个声明头）视为本声明无体，返回 -1 */
    private fun firstBraceAfter(body: String, from: Int, limit: Int): Int {
        var inLineComment = false
        var inBlockComment = false
        var inString = false
        var i = from
        while (i < body.length && i < limit) {
            val c = body[i]
            val next = if (i + 1 < body.length) body[i + 1] else ' '
            when {
                inLineComment -> if (c == '\n') inLineComment = false
                inBlockComment -> if (c == '*' && next == '/') { inBlockComment = false; i++ }
                inString -> when {
                    c == '\\' -> i++
                    c == '"' -> inString = false
                }
                c == '/' && next == '/' -> inLineComment = true
                c == '/' && next == '*' -> { inBlockComment = true; i++ }
                c == '"' -> inString = true
                c == '{' -> return i
            }
            i++
        }
        return -1
    }

    /** 从 brace 开始配平大括号，返回闭合 '}' 的索引；找不到返回 -1（跳过字符串/注释字面量） */
    private fun findBodyClose(body: String, brace: Int): Int {
        var depth = 0
        var inLineComment = false
        var inBlockComment = false
        var inString = false
        var started = false
        var i = brace
        while (i < body.length) {
            val c = body[i]
            val next = if (i + 1 < body.length) body[i + 1] else ' '
            when {
                inLineComment -> if (c == '\n') inLineComment = false
                inBlockComment -> if (c == '*' && next == '/') { inBlockComment = false; i++ }
                inString -> when {
                    c == '\\' -> i++
                    c == '"' -> inString = false
                }
                c == '/' && next == '/' -> inLineComment = true
                c == '/' && next == '*' -> { inBlockComment = true; i++ }
                c == '"' -> inString = true
                c == '{' -> { depth++; started = true }
                c == '}' -> { depth--; if (started && depth == 0) return i }
            }
            i++
        }
        return -1 // 未闭合（截断稿）
    }
}
