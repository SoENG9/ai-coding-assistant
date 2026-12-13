package com.minillama

import android.content.Context
import android.widget.Toast
import com.arm.aichat.AiChat
import java.io.File

/**
 * 崩溃抓取 + 面包屑诊断（v4.9.6）。
 *
 * v4.9.5 及之前所有版本「崩溃但无日志」的根因：进程是被系统用 SIGKILL 杀掉的
 * （看门狗 / 驱动 / 系统保护），SIGKILL 不可捕获，任何 Java/native handler 都不会触发，
 * 所以 App 自己的日志永远是干净地断在最后一条面包屑。
 *
 * v4.9.6 关键改动：App 启动时抓一次 logcat（系统环形缓冲里仍保留上次崩溃的记录），
 * 过滤出 FATAL / tombstone / Killing / lowmemorykiller / ANR / SIGSEGV 等致命行，
 * 写进同一份崩溃日志顶部。这样重开后复制出来的日志就带上了「系统为什么杀进程」的铁证。
 */
object CrashReporter {

    fun logFile(context: Context): File = File(context.filesDir, "crash_report.log")

    /**
     * [v15.0.34] 判定一份日志是否代表「真崩溃」，决定是否弹诊断窗。
     *
     * 背景：install() 每次冷启动都写 APP_START 面包屑，captureSystemLog() 又会把系统
     * "Killing / to free memory / ActivityManager" 等 INFO 行抓进来——后台清理（进程被系统
     * 回收）后重开必然命中这些关键词，旧版 showIfPresent 只要日志非空就弹，导致用户每次
    后台清理后都看到满屏"崩溃代码"，误以为 App 崩了。
     *
     * 只有确凿的异常证据才算真崩溃：Java 未捕获异常 / native 信号崩溃 / ANR / 主线程卡死。
     * 被系统回收（Killing / lmk / lowmemory）、纯 APP_START 面包屑、session 记录都不算。
     * 纯函数，便于单测。
     */
    fun isRealCrash(content: String): Boolean {
        if (content.isBlank()) return false
        // 确凿的崩溃/卡死标记
        val fatalMarkers = arrayOf(
            "JAVA CRASH",        // Java 未捕获异常（install 的 handler 写入）
            "NATIVE CRASH",      // native 信号崩溃（ai_chat.cpp handler 写入）
            "HANDLER_ENTER",     // native 信号处理器确实进去过
            "Fatal signal",      // debuggerd 的 fatal signal 行
            "SIGSEGV",           // native 段错误（debuggerd / tombstone）
            "SIGABRT",           // native abort
            "FATAL EXCEPTION",   // ART 的致命异常
            "KT_MAIN_BLOCKED",   // 看门狗抓到主线程真卡死
            "ANR in",            // 系统判定 ANR
            "Input dispatching timed out",
            "reason=5",          // ApplicationExitInfo: 崩溃（signal）
            "reason=6"           // ApplicationExitInfo: ANR
        )
        if (fatalMarkers.any { content.contains(it, ignoreCase = true) }) return true
        // 明确排除：仅系统回收 / 启动面包屑 / 普通 session，不是崩溃
        // （即使含 "ActivityManager: Killing ... to free memory" 也不弹）
        return false
    }

    /** 装 handler + 写第一条面包屑。any 崩溃都要在 install 里尽早可捕获。 */
    fun install(context: Context) {
        val ctx = context.applicationContext
        val f = logFile(ctx)

        // ⓪ 先抓系统日志（此刻 logcat 环形缓冲里还留着上次崩溃/被杀的原因）
        // [v15.0.24] 改为后台线程采集：原实现在主线程同步 exec(logcat)+readText，
        // 实测超 300ms 会卡 onCreate；崩溃日志属事后查看，无需在 onCreate 内完成。
        Thread({ captureSystemLog(ctx) }, "kt-syslog-capture").apply {
            isDaemon = true
            start()
        }

        // ⓪½ [v12.18.3] 再抓系统 ApplicationExitInfo：不依赖任何 handler，
        // 由 ActivityManager 记录。对 native 崩溃，description 直接给出信号号
        //（如 "Signal 11 (SIGSEGV), code 1 (SEGV_MAPERR)"）和 tombstone 文件名——
        // 12-03 真机证据：OpenCL 驱动崩溃时自家 native handler 未触发（疑似驱动
        // 安装了不链式转发的信号处理器），应用日志里只有 libc debuggerd 行，
        // 这个接口是最后一道能拿到信号真相的通道。
        capturePreviousExit(ctx)

        // ① 再写一条「启动」面包屑，证明 App 至少走到了这里
        crumb(ctx, "APP_START")

        // ② Java 未捕获异常处理器：放在 so 加载之前，越早越好
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sb = StringBuilder()
                sb.append("\n========== JAVA CRASH ==========\n")
                sb.append("thread: ").append(thread.name).append('\n')
                sb.append("time: ").append(now()).append('\n')
                sb.append(throwable.stackTraceToString())
                var cause = throwable.cause
                while (cause != null) {
                    sb.append("\nCaused by: ").append(cause.stackTraceToString())
                    cause = cause.cause
                }
                sb.append("================================\n")
                logFile(ctx).appendText(sb.toString())
            } catch (_: Throwable) {
            }
            if (previous != null) previous.uncaughtException(thread, throwable)
            else android.os.Process.killProcess(android.os.Process.myPid())
        }

        // ③ native 信号处理器（此时 Java handler 已就位；native 内部失败也不影响 Java 捕获）
        try {
            AiChat.installCrashHandler(ctx, f.absolutePath)
            crumb(ctx, "CRASH_HANDLER_INSTALLED")
        } catch (e: Throwable) {
            crumb(ctx, "CRASH_HANDLER_INSTALL_FAILED: ${e.javaClass.simpleName} ${e.message}")
        }

        // ④ [v12.18.4] 主线程卡死看门狗（覆盖 ANR 场景）
        try { startMainThreadWatchdog(ctx) } catch (_: Throwable) {}
    }

    // ==========================================================================
    // [v12.18.4] 主线程卡死看门狗
    //
    // 12-03 真机证据：PREVIOUS EXIT 里 reason=6（ANR，Input dispatching timed out），
    // 但自家日志完全没有「主线程当时在干什么」——系统的 ANR trace 写在
    // /data/anr 下，普通应用读不到；tombstone 更读不到。于是每次只能猜。
    //
    // 做法：主线程每 500ms 打一次心跳；后台线程每秒检查，超过 4s 没心跳就抓
    // 主线程真实调用栈写进崩溃日志（等价于 AMS 的 ANR trace，但重开后直接可读）。
    // 开销：一次 runnable + 一次时间戳比较，可忽略。
    // ==========================================================================
    @Volatile private var mainBeat = 0L
    @Volatile private var watchdogStarted = false

    fun startMainThreadWatchdog(context: Context) {
        if (watchdogStarted) return
        watchdogStarted = true
        val ctx = context.applicationContext
        mainBeat = android.os.SystemClock.elapsedRealtime()
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val beat = object : Runnable {
            override fun run() {
                mainBeat = android.os.SystemClock.elapsedRealtime()
                mainHandler.postDelayed(this, 500)
            }
        }
        mainHandler.post(beat)

        Thread({
            var lastReport = 0L
            var reported = false
            while (true) {
                val t0 = android.os.SystemClock.elapsedRealtime()
                try {
                    Thread.sleep(1000)
                } catch (_: Throwable) {
                }
                val slept = android.os.SystemClock.elapsedRealtime() - t0
                try {
                    val now = android.os.SystemClock.elapsedRealtime()
                    val idle = now - mainBeat
                    if (idle > 4000) {
                        if (slept > 2500) {
                            // [v12.18.5] 本监控线程自己也睡过头 → 整个进程/设备被冻结
                            //（内存回收、cgroup 冻结、系统级卡顿），不是应用自己死锁。
                            // 旧版只看"主线程心跳过期"，这种情况会误报成 94 秒主线程卡死。
                            if (!reported) {
                                reported = true
                                crumbRaw(
                                    ctx,
                                    "KT_PROCESS_FROZEN slept=${slept}ms mainIdle=${idle}ms " +
                                        "(监控线程与主线程同时停摆：设备级卡顿/内存回收，非应用死锁)"
                                )
                            }
                        } else if (!reported && now - lastReport > 15000) {
                            reported = true
                            lastReport = now
                            // 三连拍：确认是否稳定停在同一处（同一处=死锁/长任务；每次不同=CPU 争抢）
                            val sb = StringBuilder(
                                "KT_MAIN_BLOCKED idle=${idle}ms (主线程 >4s 无响应，监控线程本身正常)"
                            )
                            repeat(3) { i ->
                                val frames = try {
                                    android.os.Looper.getMainLooper().thread.stackTrace
                                        .take(14)
                                        .joinToString("\n    at ") { it.toString() }
                                } catch (_: Throwable) {
                                    "(取主线程栈失败)"
                                }
                                sb.append("\nsample#").append(i + 1).append(":\n    at ").append(frames)
                                if (i < 2) {
                                    try {
                                        Thread.sleep(1200)
                                    } catch (_: Throwable) {
                                    }
                                }
                            }
                            crumbRaw(ctx, sb.toString())
                        }
                    } else if (idle < 1500) {
                        reported = false
                    }
                } catch (_: Throwable) {
                }
            }
        }, "kt-main-watchdog").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * [v4.9.6] 抓系统 logcat 里上次崩溃/被杀的致命行，写进崩溃日志顶部。
     * 只保留最近 800 行里的关键行，避免日志爆炸；读不到也要如实记录失败原因。
     */
    private fun captureSystemLog(ctx: Context) {
        val sb = StringBuilder()
        val t0 = android.os.SystemClock.elapsedRealtime()
        try {
            val proc = Runtime.getRuntime().exec(
                // [v12.17.9] 关键修复：级别从 *:E 放宽到 *:I。系统杀进程的日志
                //（"ActivityManager: Killing ... to free memory"、lmk_kill）是 INFO 级，
                // 原来 *:E 在关键词过滤前就把它们丢掉了 → 进程被杀永远查不到原因。
                // [v12.18.5] 3000 → 1500 行：行数越多采集越慢；[v15.0.24] 现已在后台线程执行，
                // 不再阻塞主线程；1500 行仍能覆盖上一次崩溃前后。
                arrayOf("logcat", "-d", "-t", "1500", "-v", "threadtime", "*:I")
            )
            val text = try {
                proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } catch (_: Throwable) { "" }
            val keys = arrayOf(
                "FATAL EXCEPTION", "tombstone", "F DEBUG", "F/libc", "DEBUG",
                "Killing", "kill", "to free memory", "lowmemorykiller", "lmk", "oom",
                "ANR in", "ANR ", "not responding", "Input dispatching", "Force finishing",
                "SIGSEGV", "SIGABRT", "SIGBUS", "SIGILL", "SIGFPE",
                // [v12.18.4] ANR 的真凭实据：debuggerd_dispatch / Signal Catcher 写 trace
                "debuggerd", "crashing tid", "Signal Catcher", "Wrote stack traces",
                "HANDLER_ENTER", "KT_MAIN_BLOCKED",
                "jni-guard", "llama.cpp", "crash", "abort", "Watchdog",
                "ActivityManager", "am_kill", "too many"
            )
            val matched = text.lines().filter { line ->
                keys.any { k -> line.contains(k, ignoreCase = true) }
            }
            val hits = if (matched.size > 160) matched.takeLast(160) else matched
            val exit = try { proc.waitFor() } catch (_: Throwable) { -1 }
            try { proc.destroy() } catch (_: Throwable) {}
            if (hits.isNotEmpty()) {
                sb.append("\n========== SYSTEM LOGCAT (上次崩溃/被杀原因) ==========\n")
                hits.forEach { sb.append(it).append('\n') }
                sb.append("========== END SYSTEM LOGCAT ==========\n")
            } else {
                sb.append("\n========== SYSTEM LOGCAT: 无致命行 (exit=$exit, bytes=${text.length}) ==========\n")
            }
        } catch (e: Throwable) {
            sb.append("\n========== SYSTEM LOGCAT 抓取失败: ${e.javaClass.simpleName}: ${e.message} ==========\n")
        }
        try { logFile(ctx).appendText(sb.toString()) } catch (_: Throwable) {}
        // [v12.18.5] 记录采集耗时；[v15.0.24] 已在后台线程，超过 300ms 不再代表主线程卡顿，
        // 仅用于观察采集本身是否异常缓慢。
        val cost = android.os.SystemClock.elapsedRealtime() - t0
        if (cost > 300) crumbRaw(ctx, "SYSLOG_CAPTURE_SLOW cost=${cost}ms (后台线程抓 logcat)")
    }

    /**
     * [v12.18.3] 读取系统记录的本应用历史退出原因（ApplicationExitInfo，API 30+）。
     * native 崩溃时 description 含信号号/fault addr/tombstone 文件名；
     * 被系统杀时 reason=KILLED / description 含 lmk 信息。写入崩溃日志，
     * 与 logcat 采集互补（logcat 环形缓冲可能已被冲掉，ExitInfo 不会）。
     */
    private fun capturePreviousExit(ctx: Context) {
        val sb = StringBuilder()
        try {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val records = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 5)
            if (records.isEmpty()) return
            val fmt = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.getDefault())
            sb.append("\n========== PREVIOUS EXIT (系统记录的退出原因) ==========\n")
            var tracesDumped = 0
            records.forEach { r ->
                sb.append("time=").append(fmt.format(java.util.Date(r.timestamp)))
                    .append(" reason=").append(r.reason)
                    .append("  (2=退出 3=被信号杀 4=低内存 5=崩溃 6=ANR 10/11=用户结束)\n")
                val desc = r.description
                if (!desc.isNullOrBlank()) sb.append("  description: ").append(desc).append('\n')
                // [v12.18.5] 系统侧证据：reason=6(ANR)/5(native 崩溃) 时，系统会把
                // ANR 全线程栈或 tombstone 放在 traceInputStream 里，普通应用可直接读
                //（不需要 root、不需要 logcat 环形缓冲还没被冲掉）。这是过去几轮
                // 一直缺的"系统视角"证据，最多取最近 2 条、每条截断。
                if ((r.reason == 6 || r.reason == 5 || r.reason == 4) && tracesDumped < 2) {
                    val t = readSystemTrace(r)
                    if (t.isNotBlank()) {
                        tracesDumped++
                        sb.append("  --- system trace (best effort) ---\n")
                        sb.append(t).append('\n')
                        sb.append("  --- end system trace ---\n")
                    }
                }
            }
            sb.append("========== END PREVIOUS EXIT ==========\n")
        } catch (e: Throwable) {
            sb.append("\n========== PREVIOUS EXIT 读取失败: ${e.javaClass.simpleName}: ${e.message} ==========\n")
        }
        try { logFile(ctx).appendText(sb.toString()) } catch (_: Throwable) {}
    }

    /**
     * [v12.18.5] 读取系统保存的 ANR trace / native tombstone。
     * ANR trace 含「全线程栈 + CPU 占用」，native tombstone 含「崩溃线程完整 backtrace」，
     * 都是 debuggerd 写的原始证据。Android 12+ 该内容是 proto 编码，字符串仍是明文，
     * 这里只抽可读片段、严格限长，尽力而为。
     */
    private fun readSystemTrace(r: android.app.ApplicationExitInfo): String {
        return try {
            val bytes = r.traceInputStream?.use { it.readBytes() } ?: return ""
            if (bytes.isEmpty()) return ""
            val text = String(bytes, Charsets.UTF_8)
            val clean = StringBuilder(minOf(text.length, 200_000))
            for (c in text) {
                if (c == '\n' || c == '\t' || c.code in 32..126 || c.code > 127) clean.append(c)
            }
            val s = clean.toString()
            // 优先取 main 线程那一段——ANR 的关键就是主线程卡在哪
            val idx = s.indexOf("\"main\"")
            val seg = if (idx >= 0) s.substring(idx, minOf(s.length, idx + 3500)) else s.take(2000)
            seg.trim()
        } catch (_: Throwable) {
            ""
        }
    }

    /**
     * 写一条面包屑到同一份日志文件。同步 append + flush，崩溃/被杀前尽量落盘。
     * 附内存快照（PSS + 可用内存），便于判断是否 OOM 被系统杀。
     * 这个方法要极轻，绝不能自己抛异常影响业务。
     */
    fun crumb(context: Context, tag: String) {
        try {
            val mem = try {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                val info = android.app.ActivityManager.MemoryInfo()
                am.getMemoryInfo(info)
                "availMB=${info.availMem / 1048576} low=${info.lowMemory}"
            } catch (_: Throwable) { "" }
            logFile(context.applicationContext).appendText("[${now()}] $tag $mem\n")
        } catch (_: Throwable) {
        }
    }

    /** [v12.18.4] 不带内存快照的原始面包屑（用于多行调用栈） */
    fun crumbRaw(context: Context, tag: String) {
        try {
            logFile(context.applicationContext).appendText("[${now()}] $tag\n")
        } catch (_: Throwable) {
        }
    }

    private fun now(): String =
        java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.getDefault())
            .format(java.util.Date())

    /** 启动时若有上次日志：弹出可滚动对话框；读后改名备份，不删除。 */
    fun showIfPresent(activity: MainActivity): Boolean {
        val f = logFile(activity)
        if (!f.exists()) return false
        val content = try {
            f.readText()
        } catch (_: Throwable) {
            return false
        }
        if (content.isBlank()) return false

        // 备份而非删除：先看内容是否含崩溃标记，决定备份文件名
        try {
            val kind = when {
                content.contains("JAVA CRASH") -> "java"
                content.contains("NATIVE CRASH") -> "native"
                content.contains("SYSTEM LOGCAT") -> "syslog"
                content.contains("--- tombstone ---") -> "tombstone"
                else -> "session"
            }
            val backup = File(
                activity.filesDir,
                "crash_report.prev-$kind-${System.currentTimeMillis()}.log"
            )
            f.renameTo(backup)
        } catch (_: Throwable) {
            try { f.writeText("") } catch (_: Throwable) {}
        }

        // [v15.0.34] 只有真崩溃才弹诊断窗。后台清理/正常重开产生的日志（APP_START 面包屑
        // + 系统 Killing 记录）上面已静默归档备份，这里直接返回 false 不打扰用户。
        // 注意：归档在前，日志内容不会丢，需要排查时仍可在 filesDir 下找 crash_report.prev-*。
        if (!isRealCrash(content)) return false

        // [v12.18.4] 自动解读改为「读数据」而不是「猜」。
        // 上一版（v12.18.3）在 gpu=0（纯 CPU）时仍然建议关 GPU/放 cpu_only 文件，
        // 直接把排查方向带偏了。这里从日志里解析真实的 gpu 层数、退出 reason、
        // handler 是否真的进去过，再给出对应结论。
        val isNativeCrash = content.contains("NATIVE CRASH")
        val isJavaCrash = content.contains("JAVA CRASH")
        val diedDuringGen = content.contains("KT_GENERATION_BEGIN")
        val killedBySystem = content.contains("to free memory") || content.contains("lowmemorykiller")
        val handlerEntered = content.contains("HANDLER_ENTER")
        val mainBlocked = content.contains("KT_MAIN_BLOCKED")
        val anr = content.contains("Input dispatching timed out") || content.contains("not responding")
        // gpu=N 来自 KT_LOAD_MODEL_BEGIN 面包屑，0 表示用户已显式选择纯 CPU
        val gpuLayers = Regex("""\bgpu=(\d+)""").findAll(content)
            .lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
        val exitReason = Regex("""\breason=(\d+)""").findAll(content)
            .lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
        // [v12.18.5] 只认我们自己 handler 写的 "sig=N"。旧正则会把系统日志里的
        // "reacting to signal 3" 当成崩溃信号——signal 3 是 SIGQUIT，是 AMS 触发
        // ART 打 Java 栈的 ANR 取证动作，和崩溃完全无关。
        val sigLine = Regex("""\bsig=(\d+)""").find(content)
        val addrLine = Regex("""addr=(0x[0-9a-fA-F]+)""").find(content)
        // debuggerd 的 kDebuggerdNativeBacktrace = 系统为 ANR 抓 native 调用栈，不是崩溃
        val anrTraceDump = content.contains("kDebuggerdNativeBacktrace") ||
            content.contains("reacting to signal 3")

        val header = buildString {
            append("📌 自动解读：\n")
            // ① 死因定性
            when {
                handlerEntered -> append("· native 信号已捕获（handler 确实进去过，信号/fault 地址见 NATIVE CRASH 段）。\n")
                isNativeCrash -> append("· 已捕获 native 崩溃（下方 NATIVE CRASH 段有信号名和 backtrace）。\n")
                anr || exitReason == 6 -> append(
                    "· 系统判定为 ANR：主线程 5 秒无响应后被结束，不是普通信号崩溃。" +
                        "常见原因是主线程卡在 native 调用里，或 native handler 自己死锁。\n"
                )
                !isJavaCrash && diedDuringGen -> append(
                    "· 生成中进程死亡，且没有留下任何 crash 记录（多为系统强杀或驱动层直接终止）。\n"
                )
                killedBySystem -> append("· 系统因内存不足杀掉进程。\n")
                else -> append("· 详情见下方各段。\n")
            }
            // ② 关键事实：本次后端 + 信号 + fault 地址
            if (gpuLayers != null) {
                append("· 本次后端：")
                append(if (gpuLayers <= 0) "纯 CPU（gpu=0，与 GPU/OpenCL 驱动无关）" else "GPU 卸载 $gpuLayers 层")
                append("。\n")
            }
            if (sigLine != null) {
                append("· 信号：").append(sigLine.value.trim())
                if (addrLine != null) append("  ").append(addrLine.value)
                append("（addr=0x0 多为空指针解引用；随机地址更像野指针或堆损坏）\n")
            } else if (anrTraceDump) {
                append(
                    "· 日志里的 signal 3 / kDebuggerdNativeBacktrace 是系统在为 ANR 抓调用栈，" +
                        "不是崩溃信号，无需按崩溃排查。\n"
                )
            }
            // ③ 针对性下一步
            when {
                content.contains("--- system trace") ->
                    append("· 已自动附上系统 ANR trace / tombstone（PREVIOUS EXIT 段），可与主线程栈对照。\n")
                mainBlocked -> append("· 日志里有 KT_MAIN_BLOCKED 及其主线程栈——把那几行发我即可定位卡点。\n")
                gpuLayers != null && gpuLayers <= 0 ->
                    append("· gpu=0 时与 OpenCL 无关，重点看 NATIVE CRASH 的 backtrace 与 KT_MAIN_BLOCKED。\n")
                gpuLayers != null && gpuLayers > 0 ->
                    append("· 可把「GPU 卸载层数」降到 0 再试（v12.18.4 起设 0 会真正不加载 OpenCL 驱动）。\n")
                else -> Unit
            }
            if (killedBySystem) append("· 内存不足被杀：关闭后台大应用，或换更小的量化模型。\n")
            append("────────────────────\n\n")
        }

        val fullText = header + content
        val tv = android.widget.TextView(activity).apply {
            text = fullText
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(24, 16, 24, 16)
            typeface = android.graphics.Typeface.MONOSPACE
        }
        val scroll = android.widget.ScrollView(activity).apply { addView(tv) }
        androidx.appcompat.app.AlertDialog.Builder(activity)
            .setTitle("⚠️ 上次会话记录（含系统日志，点内容可选中，用「复制」发我）")
            .setView(scroll)
            .setPositiveButton("复制全部", null)
            .setNeutralButton("关闭", null)
            .show()
            .apply {
                getButton(android.content.DialogInterface.BUTTON_POSITIVE)
                    .setOnClickListener {
                        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("crash", fullText))
                        Toast.makeText(activity, "已复制，请粘贴发我", Toast.LENGTH_SHORT).show()
                        dismiss()
                    }
            }
        return true
    }
}
