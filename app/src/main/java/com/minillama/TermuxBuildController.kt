package com.minillama

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** [v14.5.0] Termux 联动编译的 UI 状态 */
enum class TermuxStage { IDLE, ENV_RUNNING, BUILDING, SUCCESS, FAILED }

data class TermuxBuildState(
    val stage: TermuxStage = TermuxStage.IDLE,
    val message: String = "尚未开始。先「初始化编译环境」，再「一键编译 APK」。",
    val logTail: String = "",
    /** [v14.6] 从 build_log.txt 提取的报错行（e: / error: / FAILURE / What went wrong 等），UI 高亮显示 */
    val errorLines: String = "",
    /** 编译产物的绝对路径；非空时 UI 显示「安装 APK」 */
    val apkPath: String? = null,
    /** 0..1，仅用于展示耗时进度；-1 表示不确定 */
    val progress: Float = -1f,
    val elapsedSec: Int = 0
)

/**
 * [v14.5.0] App ⇄ Termux 的编译协调器。
 *
 * 流程：写工程 → 写 build_apk.sh → RUN_COMMAND（后台）→ 3s 轮询 APK → 成功给安装入口。
 * 超时 2 分钟或日志出现 BUILD FAILED 时停止轮询，把日志尾巴交给 UI，提示去 Termux 看完整日志。
 */
class TermuxBuildController(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val onState: (TermuxBuildState) -> Unit,
    /** [v15.0] 编译失败时把日志交给 App 触发自愈闭环（自动排错）；由 App 决定是否启用 */
    private val onBuildFailed: ((String) -> Unit)? = null
) {
    private companion object {
        const val TAG = "TermuxBuild"
        const val POLL_INTERVAL_MS = 3_000L
        // [v15.0.6] 首次需下载 Gradle 8.6（130MB）+ AGP/Kotlin 依赖，2 分钟不够，放宽到 12 分钟
        const val TIMEOUT_MS = 720_000L
        const val LOG_TAIL_CHARS = 2_500
    }

    private var pollJob: Job? = null
    private var probeJob: Job? = null

    /** App 外部目录（与 Termux 写探测文件的 /sdcard/Android/data/<pkg>/files 等价） */
    private val externalDir: File
        get() = activity.getExternalFilesDir(null) ?: activity.filesDir

    val projectDir: File
        get() = File(activity.getExternalFilesDir(null) ?: activity.filesDir, TermuxProjectBuilder.PROJECT_DIR_NAME)
    val apkFile: File
        get() = File(projectDir, TermuxProjectBuilder.APK_RELATIVE)
    val logFile: File
        get() = File(projectDir, TermuxProjectBuilder.LOG_NAME)

    /**
     * [v15.0.1] Intent 状态探测（替代读 Termux 私有配置文件的假检测）。
     *
     * 原理：通过 RUN_COMMAND 让 Termux 执行一条 echo，在 App 外部目录写探测文件。
     * 只要文件写出来，就证明「外部调用权限已开 + Termux 有存储权限」两件事同时成立——
     * 这比读 setup 脚本末尾写的 SETUP_DONE 可靠：即使环境没装完，权限通道本身是好的也应放行。
     *
     * @param onResult 探测结果（true=权限通道打通），主线程回调
     */
    fun probePermission(onResult: (Boolean) -> Unit) {
        probeJob?.cancel()
        // [v15.0.5] 先清公共目录旧探测文件，避免上次成功残留导致误判
        PublicDownload.clear(activity, TermuxSetupWizard.PROBE_FILE)

        if (!TermuxManager.isInstalled(activity)) {
            onResult(false)
            return
        }
        // 用 bash -c 包一层，保证 > 重定向由 Termux 的 shell 处理
        val cmd = TermuxSetupWizard.probeCommand(activity.packageName)
        val ok = TermuxManager.runCommand(
            ctx = activity,
            executable = TermuxManager.TERMUX_BASH,
            arguments = arrayOf("-c", cmd),
            background = true
        )
        if (!ok) {
            onResult(false)
            return
        }
        probeJob = scope.launch(Dispatchers.IO) {
            val start = System.currentTimeMillis()
            var success = false
            while (currentCoroutineContext().isActive && System.currentTimeMillis() - start < 15_000L) {
                if (TermuxSetupWizard.isProbeOkText(
                        PublicDownload.readText(activity, TermuxSetupWizard.PROBE_FILE)
                    )
                ) {
                    success = true
                    break
                }
                delay(700L)
            }
            withContext(Dispatchers.Main) { onResult(success) }
        }
    }

    /**
     * [v15.0.3] 一键自动配置：写 auto_config.sh 并交给 Termux 执行，
     * 自动完成 allow-external-apps 配置 + reload，用户无需手敲命令。
     */
    fun autoConfig() {
        if (!TermuxManager.isInstalled(activity)) {
            onState(TermuxBuildState(TermuxStage.FAILED, "未检测到 Termux，请先安装（F-Droid 版）。"))
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                val script = File(externalDir, "auto_config.sh")
                script.writeText(TermuxScripts.autoConfig())
                script.setExecutable(true)
                val ok = TermuxManager.runScript(
                    ctx = activity, script = script,
                    background = false, workdir = TermuxManager.TERMUX_HOME
                )
                withContext(Dispatchers.Main) {
                    onState(
                        if (ok) TermuxBuildState(
                            TermuxStage.IDLE,
                            "已让 Termux 自动执行 allow-external-apps 配置。若 Termux 弹出存储授权框请点允许；然后回来点「检测并继续」。"
                        ) else TermuxBuildState(
                            TermuxStage.FAILED,
                            "无法调起 Termux 执行配置。请确认 RUN_COMMAND 权限已授予、allow-external-apps 已开。"
                        )
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "自动配置失败", e)
                withContext(Dispatchers.Main) {
                    onState(TermuxBuildState(TermuxStage.FAILED, "写配置脚本失败：${e.message}"))
                }
            }
        }
    }

    /**
     * [v15.0.6] 一键请求 Termux 存储权限：以前台会话（background=false）执行
     * termux-setup-storage，弹出授权框让用户点允许。权限属于 Termux、App 无法代授，
     * 所以只能"自动发起 + 用户点一下允许"，这是 Android 的硬性边界。
     *
     * 用 bash -c 内联执行，脚本不落 App 私有目录（避开 Android/data 隔离）。
     */
    fun requestStoragePermission() {
        if (!TermuxManager.isInstalled(activity)) {
            onState(TermuxBuildState(TermuxStage.FAILED, "未检测到 Termux，请先安装（F-Droid 版）。"))
            return
        }
        val inline = TermuxScripts.setupStorage()
            .lineSequence().filterNot { it.startsWith("#!") }.joinToString("\n")
        val ok = TermuxManager.runCommand(
            ctx = activity,
            executable = TermuxManager.TERMUX_BASH,
            arguments = arrayOf("-c", inline),
            background = false,
            workdir = TermuxManager.TERMUX_HOME
        )
        onState(
            if (ok) TermuxBuildState(
                TermuxStage.IDLE,
                "已让 Termux 前台弹出存储授权框，请在 Termux 里点【允许】（Android 11+ 需开启「允许管理所有文件」）。" +
                    "授权后回来点「检测并继续」，公共目录编译通道即可打通。"
            ) else TermuxBuildState(
                TermuxStage.FAILED,
                "无法调起 Termux 执行授权命令。请确认 RUN_COMMAND 权限已授予，或直接在 Termux 里手动执行 termux-setup-storage。"
            )
        )
    }

    /** 模块二：生成 setup_termux.sh 并交给 Termux 执行 */
    fun initEnvironment() {
        if (!TermuxManager.isInstalled(activity)) {
            onState(
                TermuxBuildState(
                    TermuxStage.FAILED,
                    "未检测到 Termux。请先安装 Termux（F-Droid 版），装完打开一次再回来。"
                )
            )
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                val dir = activity.getExternalFilesDir(null) ?: activity.filesDir
                val script = File(dir, "setup_termux.sh")
                script.writeText(TermuxScripts.setup(activity.packageName))
                script.setExecutable(true)
                val ok = TermuxManager.runScript(
                    ctx = activity,
                    script = script,
                    background = false,
                    workdir = TermuxManager.TERMUX_HOME
                )
                onState(
                    if (ok) TermuxBuildState(
                        TermuxStage.ENV_RUNNING,
                        "已在 Termux 执行完整环境初始化：换清华源 → 装 JDK17/gradle → 下载 cmdline-tools → 接受 licenses → 装 platform 34 + build-tools 34。\n" +
                            "Termux 里会打印「步骤 1/5 ~ 5/5」进度，首次约 10~20 分钟、下载 300MB+，请让 Termux 保持前台。\n" +
                            "装完回来点「检测并继续」；若探测不过但确认已装好，可用「跳过检测」直接解锁编译。"
                    ) else TermuxBuildState(
                        TermuxStage.FAILED,
                        "无法调起 Termux。请确认已安装 Termux，并已在 Termux 内执行：\n" +
                            "echo 'allow-external-apps = true' >> ~/.termux/termux.properties"
                    )
                )
            } catch (e: Exception) {
                Log.w(TAG, "初始化环境失败", e)
                onState(TermuxBuildState(TermuxStage.FAILED, "写入脚本失败：${e.message}"))
            }
        }
    }

    /** 模块三：生成工程 + 后台编译 + 轮询产物 */
    fun build(kotlinCode: String, appName: String) {
        if (kotlinCode.isBlank()) {
            onState(TermuxBuildState(TermuxStage.FAILED, "还没有 Kotlin 代码，请先在 Kotlin 模式生成。"))
            return
        }
        if (!TermuxManager.isInstalled(activity)) {
            onState(TermuxBuildState(TermuxStage.FAILED, "未检测到 Termux，请先安装并初始化环境。"))
            return
        }
        pollJob?.cancel()
        onState(TermuxBuildState(TermuxStage.BUILDING, "正在生成 Gradle 工程…"))
        pollJob = scope.launch(Dispatchers.IO) {
            try {
                val report = TermuxProjectBuilder.generate(projectDir, kotlinCode, appName)
                // [v15.0.5] 公共目录中转：打包工程 ZIP → 写公共 Download → 预建产物占位。
                // Termux 无需碰 App 私有目录（Android 11+ 下它无权读取）。
                val zipBytes = PublicDownload.zipDir(projectDir)
                val zipOk = PublicDownload.writeFile(activity, PublicDownload.ZIP_NAME, zipBytes) != null
                PublicDownload.clear(activity, PublicDownload.LOG_NAME)
                PublicDownload.clear(activity, PublicDownload.APK_NAME)
                if (!zipOk) {
                    onState(
                        TermuxBuildState(
                            TermuxStage.FAILED,
                            "无法写入公共 Download 目录。请确认本 App 有「文件或媒体」存储权限，且 /sdcard/Download 可写。"
                        )
                    )
                    return@launch
                }
                // 清掉上一轮本地产物，否则轮询会立刻把旧 APK 当成功
                runCatching { apkFile.delete() }
                runCatching { logFile.delete() }

                // [v15.0.5] 内联执行：脚本作为 bash -c 参数传入，Termux 不必读 App 私有目录的脚本文件
                val inlineScript = TermuxScripts.buildApkInline(activity.packageName)
                val ok = TermuxManager.runCommand(
                    ctx = activity,
                    executable = TermuxManager.TERMUX_BASH,
                    arguments = arrayOf("-c", inlineScript),
                    background = true,
                    workdir = TermuxManager.TERMUX_HOME
                )
                if (!ok) {
                    onState(
                        TermuxBuildState(
                            TermuxStage.FAILED,
                            "无法调起 Termux 后台任务。请先在 Termux 里执行：\n" +
                                "echo 'allow-external-apps = true' >> ~/.termux/termux.properties"
                        )
                    )
                    return@launch
                }
                CrashReporter.crumb(activity, "TERMUX_BUILD pkg=${report.packageName} files=${report.files}")
                onState(
                    TermuxBuildState(
                        TermuxStage.BUILDING,
                        "已提交 Termux 后台编译（${report.files} 个文件，包名 ${report.packageName}）。\n" +
                            "首次会下载 Gradle 8.6（约 130MB）+ AGP/Kotlin 依赖，可能需要 5~10 分钟，请耐心等待。"
                    )
                )
                poll()
            } catch (e: Exception) {
                Log.w(TAG, "生成工程失败", e)
                onState(TermuxBuildState(TermuxStage.FAILED, "生成工程失败：${e.message}"))
            }
        }
    }

    /**
     * [v14.7] Web 模式备用路线：把极简 WebView 工程写进 ProjectBuild，交给 Termux 编译。
     * 工程无 androidx / 无 npm / 无第三方依赖，Termux 十几秒即可出包。
     */
    fun buildWebView(html: String, appName: String, packageHint: String = "com.example.webapp") {
        if (html.isBlank()) {
            onState(TermuxBuildState(TermuxStage.FAILED, "还没有 HTML，请先在 Web 模式生成。"))
            return
        }
        if (!TermuxManager.isInstalled(activity)) {
            onState(TermuxBuildState(TermuxStage.FAILED, "未检测到 Termux，且端侧打包失败。请安装 Termux 后再试。"))
            return
        }
        pollJob?.cancel()
        onState(TermuxBuildState(TermuxStage.BUILDING, "正在生成极简 WebView 工程…"))
        pollJob = scope.launch(Dispatchers.IO) {
            try {
                val files = WebViewShellProject.buildFiles(html, appName, packageHint)
                projectDir.mkdirs()
                files.forEach { (path, content) ->
                    val f = File(projectDir, path)
                    f.parentFile?.mkdirs()
                    f.writeText(content)
                }
                // [v15.0.5] 同样的公共目录中转 + 内联执行
                val zipBytes = PublicDownload.zipDir(projectDir)
                val zipOk = PublicDownload.writeFile(activity, PublicDownload.ZIP_NAME, zipBytes) != null
                PublicDownload.clear(activity, PublicDownload.LOG_NAME)
                PublicDownload.clear(activity, PublicDownload.APK_NAME)
                if (!zipOk) {
                    onState(
                        TermuxBuildState(
                            TermuxStage.FAILED,
                            "无法写入公共 Download 目录。请确认本 App 有存储权限且 /sdcard/Download 可写。"
                        )
                    )
                    return@launch
                }
                runCatching { apkFile.delete() }
                runCatching { logFile.delete() }

                val inlineScript = TermuxScripts.buildApkInline(activity.packageName)
                val ok = TermuxManager.runCommand(
                    ctx = activity,
                    executable = TermuxManager.TERMUX_BASH,
                    arguments = arrayOf("-c", inlineScript),
                    background = true,
                    workdir = TermuxManager.TERMUX_HOME
                )
                if (!ok) {
                    onState(
                        TermuxBuildState(
                            TermuxStage.FAILED,
                            "无法调起 Termux 后台任务。请先执行：\n" +
                                "echo 'allow-external-apps = true' >> ~/.termux/termux.properties"
                        )
                    )
                    return@launch
                }
                CrashReporter.crumb(activity, "TERMUX_WEBVIEW_BUILD files=${files.size}")
                onState(
                    TermuxBuildState(
                        TermuxStage.BUILDING,
                        "极简 WebView 工程已提交 Termux 后台编译（${files.size} 个文件，无 npm）。\n" +
                            "首次会下载 Gradle/AGP 依赖，约十几秒到两分钟。"
                    )
                )
                poll()
            } catch (e: Exception) {
                Log.w(TAG, "生成 WebView 工程失败", e)
                onState(TermuxBuildState(TermuxStage.FAILED, "生成 WebView 工程失败：${e.message}"))
            }
        }
    }

    /**
     * [v15.0.28] 缓存损坏且脚本已自动清理重编一次仍失败的兜底：
     * 这是编译环境问题，不是代码问题——不能再走「AI 自动排错改代码」闭环（改代码治不了缓存），
     * 改为给用户可直接复制的手动修复命令。
     * @return true 表示已按环境问题处理，调用方应直接 return
     */
    private fun reportCacheRepairFailure(log: String, errors: String): Boolean {
        if (!BuildErrorParser.cacheRepairFailed(log)) return false
        onState(
            TermuxBuildState(
                TermuxStage.FAILED,
                "Gradle 缓存损坏，已自动清理并重建一次仍未成功（这是编译环境问题，不是代码问题）。\n" +
                    "请在 Termux 里依次执行：\n" +
                    "cd ~/MiniLlamaBuild && rm -rf .gradle app/build build\n" +
                    "然后回 App 再点一次「编译 APK」；若仍失败，点「初始化环境」重装编译链。",
                logTail = log,
                errorLines = errors
            )
        )
        return true
    }

    /**
     * [v15.0.5] 把公共目录的日志与 APK 回传到 App 私有目录。
     * 这样 install()/share() 依旧用 FileProvider 指向私有 apkFile，无需改动；
     * 也让后续判断逻辑统一读私有文件。
     */
    private fun syncFromPublic() {
        // 日志：公共 → 私有（Termux 覆盖写的是 App 创建的占位 Uri）
        val pubLog = PublicDownload.readBytes(activity, PublicDownload.LOG_NAME)
        if (pubLog != null && pubLog.isNotEmpty()) {
            runCatching { logFile.writeBytes(pubLog) }
        }
        // [v15.0.29] APK 回传修复：不再每次把 60MB 大文件读回私有目录（那正是超时/读到 0 字节的根因）。
        // 只查 MediaStore 元数据大小，确认就位后异步读回一次供 FileProvider 安装用；
        // 即便读回失败，安装/分享也会走公共目录 Uri（见 install()/share()），保底还能打开文件夹。
        if (PublicDownload.apkSize(activity) > 1024 && !apkFile.isFile) {
            val pubApk = PublicDownload.readBytes(activity, PublicDownload.APK_NAME)
            if (pubApk != null && pubApk.size > 1024) {
                runCatching { apkFile.writeBytes(pubApk) }
            }
        }
    }

    private suspend fun poll() {
        val start = System.currentTimeMillis()
        // [v15.0.17] 首次看到 BUILD_EXIT=0 的时刻：编译已成功但 APK 迟迟回传不来时，
        // 用它单独计时（而非全局 12 分钟），超过 APK_RETURN_WAIT_MS 就给出手动指引。
        var successSeenAt = -1L
        while (currentCoroutineContext().isActive) {
            delay(POLL_INTERVAL_MS)
            syncFromPublic()
            val elapsed = System.currentTimeMillis() - start
            val seconds = (elapsed / 1000).toInt()

            // [v15.0.29] 成功判定改为「公共目录 APK 元数据大小 > 1024」为准（毫秒级 query），
            // 不再只依赖 readBytes 读回私有——大文件读回易超时导致「编译成功却判失败」。
            // 公共目录 APK 一定在，安装/分享走 Uri，且 UI 有「打开文件夹」保底。
            val publicApkBytes = PublicDownload.apkSize(activity)
            if (publicApkBytes > 1024L || (apkFile.isFile && apkFile.length() > 0L)) {
                val sizeKb = if (publicApkBytes > 1024L) publicApkBytes / 1024 else apkFile.length() / 1024
                onState(
                    TermuxBuildState(
                        TermuxStage.SUCCESS,
                        "编译成功（${sizeKb} KB，用时 ${seconds}s），可以安装。",
                        apkPath = apkFile.absolutePath,
                        progress = 1f,
                        elapsedSec = seconds
                    )
                )
                return
            }

            // [v15.0.24] 日志一次读取、两处复用：原 readLogTail()+readErrorLines() 各读一遍
            // 整份大日志（一次 poll 重复 IO）。这里读一次全文再派生，减少一半磁盘 IO。
            val fullLog = try { if (logFile.isFile) logFile.readText() else "" } catch (_: Exception) { "" }
            val log = if (fullLog.length <= LOG_TAIL_CHARS) fullLog else fullLog.takeLast(LOG_TAIL_CHARS)
            val errors = try {
                BuildErrorParser.uiErrorLines(fullLog).takeLast(LOG_TAIL_CHARS)
            } catch (_: Exception) { "" }
            if (BuildErrorParser.hasBuildExitMarker(log)) {
                val success = BuildErrorParser.lastBuildExitIsZero(log)
                // [v15.0.14] 竞态修复：脚本先写 BUILD_EXIT=0、后 cp APK 回公共目录，
                // App 侧 syncFromPublic 再回传本地。读到成功标记时 APK 可能还在路上，
                // 旧逻辑立刻判 FAILED 并 return，导致「编译成功却显示失败」且停止轮询。
                // 成功但 APK 未就位 → 继续轮询等待，不判失败。
                if (success) {
                    if (!apkFile.isFile || apkFile.length() == 0L) {
                        if (successSeenAt < 0L) successSeenAt = System.currentTimeMillis()
                        val returnWait = System.currentTimeMillis() - successSeenAt
                        // [v15.0.17] 回传卡住超过 90 秒：不再无限转圈，直接给手动安装指引。
                        // 编译已成功、APK 就在公共目录，用户可立即安装，不必等 App 读回。
                        if (BuildErrorParser.apkReturnTimedOut(returnWait)) {
                            onState(
                                TermuxBuildState(
                                    TermuxStage.FAILED,
                                    "编译已成功（BUILD_EXIT=0），但 APK 自动回传失败。APK 其实已在公共目录，" +
                                        "请打开「文件管理」→ Download → MiniLlamaBuild → app-debug.apk 直接安装，" +
                                        "或在 Termux 执行：cp ~/MiniLlamaBuild/app/build/outputs/apk/debug/app-debug.apk ${PublicDownload.FS_DIR}/",
                                    logTail = log,
                                    progress = 0.99f,
                                    elapsedSec = seconds
                                )
                            )
                            return
                        }
                        onState(
                            TermuxBuildState(
                                TermuxStage.BUILDING,
                                "编译成功（BUILD_EXIT=0），正在回传 APK…（${returnWait / 1000}s）",
                                logTail = log,
                                progress = 0.99f,
                                elapsedSec = seconds
                            )
                        )
                        continue
                    }
                    // APK 已就位：交给循环顶部的 SUCCESS 分支处理
                    continue
                }
                // [v15.0.28] 缓存损坏且脚本自动修复失败 → 环境问题，走专门指引，不让 AI 改代码
                if (reportCacheRepairFailure(log, errors)) return
                // 真正的失败：BUILD_EXIT≠0
                onState(
                    TermuxBuildState(
                        TermuxStage.FAILED,
                        "编译失败（exit≠0）。报错已提取到下方，完整日志在公共目录：${PublicDownload.FS_DIR}/build_log.txt",
                        logTail = log,
                        errorLines = errors
                    )
                )
                onBuildFailed?.invoke(log.ifBlank { errors })
                return
            }
            if (log.contains("BUILD FAILED") || log.contains("FAILURE: Build failed")) {
                // [v15.0.28] 同上：缓存损坏优先按环境问题处理
                if (reportCacheRepairFailure(log, errors)) return
                onState(
                    TermuxBuildState(
                        TermuxStage.FAILED,
                        "Gradle 报错。报错已提取到下方（完整日志在 Termux 的 build_log.txt）。",
                        logTail = log,
                        errorLines = errors
                    )
                )
                onBuildFailed?.invoke(log.ifBlank { errors })
                return
            }
            onState(
                TermuxBuildState(
                    TermuxStage.BUILDING,
                    if (seconds in 1..12) "编译中… 已等待 ${seconds}s"
                    else "编译中… 已等待 ${seconds}s（工程已通过公共 Download 交给 Termux，首次下载 Gradle 8.6 + 依赖可能需 5~10 分钟）",
                    logTail = log,
                    errorLines = errors,
                    progress = (elapsed.toFloat() / TIMEOUT_MS).coerceIn(0f, 0.99f),
                    elapsedSec = seconds
                )
            )
            if (elapsed >= TIMEOUT_MS) {
                // [v15.0.14] 区分「编译成功但 APK 回传失败」与「编译根本没跑起来」
                val compiledOk = BuildErrorParser.hasBuildExitMarker(log) &&
                    BuildErrorParser.lastBuildExitIsZero(log)
                val message = when {
                    compiledOk ->
                        "编译已成功（BUILD_EXIT=0），但 APK 未能回传到 App。请到公共目录 " +
                            "${PublicDownload.FS_DIR}/app-debug.apk 手动安装；若该文件不存在，在 Termux 执行 " +
                            "cp ~/MiniLlamaBuild/app/build/outputs/apk/debug/app-debug.apk /sdcard/Download/MiniLlamaBuild/"
                    log.isBlank() ->
                        "超过 12 分钟没有日志：Termux 可能没收到指令（全新/重置 Termux 最常见——打开 Termux 若显示 Welcome to Termux 即为此情况）。" +
                            "请打开本面板底部「🆘 Termux 全新/重置？」区，在 Termux 里手动复制执行 ①外部调用 ②验证 ③存储授权 ④检查环境；" +
                            "若④报错说明 SDK 也丢了，回 App 点「① 初始化环境」重装，最后点「② 一键编译 APK」。另请确认 Termux 已开「显示在其他应用上层」。"
                    else ->
                        "超过 12 分钟仍未生成 APK。若日志停在下载阶段，可能是网络慢——请打开 Termux 查看进度，或稍后再点一次「一键编译 APK」。"
                }
                onState(
                    TermuxBuildState(
                        TermuxStage.FAILED,
                        message,
                        logTail = log,
                        errorLines = errors,
                        elapsedSec = seconds
                    )
                )
                return
            }
        }
    }

    private fun readLogTail(): String = try {
        if (!logFile.isFile) "" else {
            val text = logFile.readText()
            if (text.length <= LOG_TAIL_CHARS) text else text.takeLast(LOG_TAIL_CHARS)
        }
    } catch (e: Exception) {
        ""
    }

    /**
     * [v14.6] 从 build_log.txt 提取「最后几十行」+ 报错行，单独回传 UI。
     * 编译失败时用户不用再打开 Termux 翻日志——报错直接摆在面板上。
     */
    fun readErrorLines(): String = try {
        if (!logFile.isFile) return ""
        // [v15.0.10] 委托 BuildErrorParser.uiErrorLines：只返回真正命中的错误行，
        // 没有就返回空串——不再把 unzip 解压日志（Archive:/inflating:）或 Gradle
        // 正常进度行（> Task）误标成红色"⚠️ 编译报错"（真机截图实测会误导用户）。
        // 真正的日志尾部由 logTail 单独展示。
        BuildErrorParser.uiErrorLines(logFile.readText()).takeLast(LOG_TAIL_CHARS)
    } catch (e: Exception) {
        ""
    }

    /**
     * 把 Gradle 产出的 APK 交给系统安装器。
     * [v15.0.29] 优先用公共目录 APK 的 MediaStore content Uri（APK 一定在那，无需读回私有）；
     * 读回私有成功时才用 FileProvider。两条都失败时给「打开文件夹」提示。
     */
    fun install(): Boolean {
        val publicUri = PublicDownload.apkContentUri(activity)
        val apk = apkFile
        if (publicUri == null && !apk.isFile) {
            onState(
                TermuxBuildState(
                    TermuxStage.FAILED,
                    "还没找到 APK，请先编译成功；若提示回传失败，点面板里的「打开 APK 文件夹」自行安装。"
                )
            )
            return false
        }
        return try {
            val uri: Uri = if (publicUri != null &&
                PublicDownload.apkSize(activity) > 1024L
            ) publicUri else FileProvider.getUriForFile(
                activity, "${activity.packageName}.fileprovider", apk
            )
            activity.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        } catch (e: Exception) {
            Log.w(TAG, "安装 Termux 产物失败", e)
            onState(TermuxBuildState(TermuxStage.FAILED, "打开安装器失败：${e.message}"))
            false
        }
    }

    /**
     * [v15.0.29] APK 回传保底：打开系统文件管理器并定位到公共目录，用户可直接点 APK 安装。
     * 这是「编译成功却回传失败」时的最后一公里——APK 一定在公共目录，绕开所有 Uri 缓存问题。
     */
    fun openApkFolder(): Boolean = try {
        activity.startActivity(PublicDownload.openFolderIntent())
        true
    } catch (e: Exception) {
        Log.w(TAG, "打开 APK 文件夹失败", e)
        onState(TermuxBuildState(TermuxStage.FAILED, "无法打开文件管理器，请手动打开 文件管理 → Download → MiniLlamaBuild。"))
        false
    }

    /** [v14.7] 把编译出的 APK 交给系统分享（微信/QQ/网盘等） */
    fun share(): Boolean {
        val publicUri = PublicDownload.apkContentUri(activity)
        val apk = apkFile
        if (publicUri == null && !apk.isFile) {
            onState(TermuxBuildState(TermuxStage.FAILED, "还没找到 APK，请先编译成功。"))
            return false
        }
        return try {
            val uri: Uri = if (publicUri != null &&
                PublicDownload.apkSize(activity) > 1024L
            ) publicUri else FileProvider.getUriForFile(
                activity, "${activity.packageName}.fileprovider", apk
            )
            activity.startActivity(
                Intent(Intent.ACTION_SEND)
                    .setType("application/vnd.android.package-archive")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .let { Intent.createChooser(it, "分享 APK") }
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        } catch (e: Exception) {
            Log.w(TAG, "分享 Termux 产物失败", e)
            false
        }
    }

    /**
     * [v14.6] 导出完整现代工程 ZIP（不依赖 Termux 是否安装）。
     * 返回 (bytes, fileName)，由调用方走 SAF 保存。
     */
    fun exportProjectZip(kotlinCode: String, appName: String): Pair<ByteArray, String> =
        TermuxProjectBuilder.exportZip(kotlinCode, appName)

    fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
        probeJob?.cancel()
        probeJob = null
    }
}
