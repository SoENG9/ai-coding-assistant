package com.minillama

/**
 * [v15.0] 编译错误日志解析器（自愈闭环的第一步）。
 *
 * 输入可能是两种来源：
 *   - Termux 的 build_log.txt 全文（Gradle 日志，噪声多）；
 *   - 端侧编译器抛出的异常堆栈（Exception 文本）。
 * 目标：抽取最后 50 行里真正有价值的报错行，拼成一段给排错模型的错误描述，
 * 避免把整个几 KB 的日志无脑塞进 prompt 烧 token。
 *
 * 纯字符串逻辑，便于单测。
 */
object BuildErrorParser {

    /** 保留的最后行数 */
    const val MAX_LINES = 50

    /**
     * [v15.0.17] 编译成功后 APK 回传的独立等待上限（90 秒）。
     * 本地 cp 是秒级操作，超过即判定 MediaStore 没读到回传文件，应给手动安装指引。
     */
    const val APK_RETURN_WAIT_MS = 90_000L

    /** 回传是否已超时 */
    fun apkReturnTimedOut(waitMs: Long): Boolean = waitMs >= APK_RETURN_WAIT_MS

    /**
     * [v15.0.28] Termux 脚本检测到缓存/增量产物损坏后，已自动清理并原地重编一次；
     * 仍失败时会在 build_log.txt 写 CACHE_REPAIR_FAILED=1。
     *
     * 这是编译环境问题（Gradle 缓存损坏），不是代码问题——不能再走「AI 自动排错改代码」
     * 闭环（改代码治不了缓存），应给用户专门的清缓存/重装指引。
     */
    fun cacheRepairFailed(log: String): Boolean =
        log.lineSequence().any { it.trim() == "CACHE_REPAIR_FAILED=1" }

    /**
     * [v15.0.28] 日志是否命中「Gradle 缓存/增量产物损坏」特征（与 Termux 脚本 grep 保持一致）。
     * 用于 UI 提示与单测，纯字符串逻辑便于验证。
     */
    fun isCacheCorruption(log: String): Boolean {
        if (log.isBlank()) return false
        val pattern = Regex(
            """outputFiles[.]bin|CorruptedCacheException|Corrupted DataBlock|Could not add entry.*to cache|values[.]xml \(No such file or directory\)|No package ID 7f found""",
            RegexOption.IGNORE_CASE
        )
        return pattern.containsMatchIn(log)
    }

    /** 典型的编译报错特征行 */
    private val ERROR_LINE = Regex(
        """(^\s*e:\s|error:|FAILURE|What went wrong|Caused by:|execution failed|BUILD FAILED|Compilation error|Unresolved reference|unresolved reference|^\s*>\s|Exception|Android resource linking failed|cannot find symbol|Type mismatch|\bat\s+[a-z]+\.)""",
        RegexOption.IGNORE_CASE
    )

    /**
     * [v15.0.10] UI 高亮专用：只返回真正命中错误特征的行，没有就返回空串。
     *
     * 与 [errorLines] 的区别：后者给排错模型用，没命中时退化为最后 50 行（喂模型有上下文价值）；
     * 但 UI 若用退化结果，会把编译刚开始的 `Archive:/inflating:` 解压日志、Gradle 的
     * `> Task` 进度行标红成"⚠️ 编译报错"，让用户误以为失败（真机截图实测）。
     * 同时排除 `^\s*>\s`（> Task 是正常进度，不是错误）。
     */
    fun uiErrorLines(log: String, maxLines: Int = 30): String {
        if (log.isBlank()) return ""
        val lines = log.lineSequence().toList()
        // [v15.0.14] 排除所有 Gradle 正常输出行："> Task ..."、"> Configure project :app"、
        // "> ID..." 等都以 "> " 开头，是进度/配置日志不是错误。上一版只排除了 "> Task"，
        // 真机截图里 "> Configure project :app" 仍被标红成"编译报错"。
        // 真正的致命错误由其它特征命中（e:/error:/FAILURE/BUILD FAILED/Unresolved reference/...）。
        val matched = lines.filter {
            ERROR_LINE.containsMatchIn(it) && !it.trimStart().startsWith(">")
        }
        return matched.takeLast(maxLines).joinToString("\n").trim()
    }

    /**
     * [v15.0.14] 取日志中最后一次 BUILD_EXIT 是否为 0（成功）。
     *
     * 编译脚本是追加写入 build_log.txt，且写 BUILD_EXIT 在前、cp APK 在后，
     * 因此可能出现「已写 BUILD_EXIT=0 但 APK 尚未回传」的窗口。必须按"最后一次"
     * 判断，且不能用朴素 contains（多轮叠加时 contains 会把旧的 =0 当成最新结果）。
     */
    fun lastBuildExitIsZero(log: String): Boolean {
        val last = log.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("BUILD_EXIT=") }
            .lastOrNull() ?: return false
        return last == "BUILD_EXIT=0"
    }

    /** 日志里是否出现过 BUILD_EXIT 标记（成功或失败） */
    fun hasBuildExitMarker(log: String): Boolean =
        log.lineSequence().any { it.trim().startsWith("BUILD_EXIT=") }

    /** 取最后 N 行（默认 50），输入为空返回空串 */
    fun lastLines(log: String, n: Int = MAX_LINES): String {
        if (log.isBlank()) return ""
        return log.lineSequence().toList().takeLast(n).joinToString("\n").trim()
    }

    /**
     * 抽取报错行：优先取命中错误特征的行（最多 30 行）；一条都没命中时退化为最后 50 行。
     * 这样正常情况下只把关键报错喂给模型，Gradle 的 task 进度噪声被过滤掉。
     */
    fun errorLines(log: String): String {
        if (log.isBlank()) return ""
        val lines = log.lineSequence().toList()
        val matched = lines.filter { ERROR_LINE.containsMatchIn(it) }
        val picked = if (matched.isNotEmpty()) matched.takeLast(30) else lines.takeLast(MAX_LINES)
        return picked.joinToString("\n").trim()
    }

    /**
     * 拼出自愈闭环发给排错模型的错误描述。格式严格按用户要求：
     *   「我编译时遇到了以下错误：{日志}。请检查我刚才生成的代码并给出修复方案。」
     */
    fun autoDebugPrompt(log: String): String =
        "我编译时遇到了以下错误：\n${errorLines(log)}\n。请检查我刚才生成的代码并给出修复方案。"
}
