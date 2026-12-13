package com.minillama

import java.io.File

/**
 * [v15.0] Termux 首次联动的「小白防呆向导」支撑逻辑。
 *
 * 为什么需要向导：Termux 的 allow-external-apps 开关 + 环境初始化是两道极易踩坑的门槛，
 * 用户直接点「一键编译」只会得到一句"无法调起 Termux"。向导把三件事固化成一步：
 *   ① 一段可一键复制的命令（打开外部 App 调用 + 环境配置）；
 *   ② 图文说明；
 *   ③ 环境成功标志检测——setup 脚本末尾会向 App 外部目录写一个 status 文件，
 *      App 轮询到该文件即解锁编译按钮。这比 PendingIntent 回传码可靠：
 *      Termux 后台任务被系统杀掉时 PendingIntent 不会回传，但脚本已写的标志文件仍在。
 *
 * 本文件只放纯字符串/纯文件判定，便于单测；UI 与轮询在 TermuxBuildDialog / Controller。
 */
object TermuxSetupWizard {

    /** [v15.0.33] 「首次向导已完成」持久化 key（存 App 私有 SharedPreferences） */
    const val PREF_WIZARD_DONE = "termux_wizard_done"
    /** 环境就绪标志文件名（写在 App 外部目录，Termux 有存储权限后可写） */
    const val STATUS_FILE = "termux_env_ready"

    /** [v15.0.1] Intent 探测文件名：Termux 通过 RUN_COMMAND 写它，证明外部调用权限已打开 */
    const val PROBE_FILE = "termux_probe.txt"

    /** [v15.0.1] 探测成功时文件里写的内容 */
    const val PROBE_OK = "TERMUX_READY"

    /** setup 脚本成功时写入标志文件的内容 */
    const val STATUS_OK = "SETUP_DONE"

    /**
     * [v15.0.5] Intent 状态探测命令：让 Termux 用 RUN_COMMAND 执行它，在公共目录写一个探测文件。
     * [v15.0.1] 原写法是 /sdcard/Android/data/<pkg>/files——Android 11+ 下 Termux 无权写，
     * 导致探测永远失败（同源 bug）。改为公共目录 /sdcard/Download/MiniLlamaBuild 后，
     * 文件写出来即证明 ①allow-external-apps 已开 ②Termux 有存储权限，探测真正可用。
     *
     * 参数 appPackage 保留仅为兼容旧调用签名；路径已不再依赖包名。
     */
    fun probeCommand(appPackage: String): String =
        "mkdir -p ${PublicDownload.FS_DIR} && echo $PROBE_OK > ${PublicDownload.FS_DIR}/$PROBE_FILE"

    /** 纯判定：探测文本内容是否为 TERMUX_READY */
    fun isProbeOkText(text: String): Boolean = text.trim() == PROBE_OK

    /** 纯判定（兼容旧调用）：探测文件是否存在且内容为 TERMUX_READY */
    fun isProbeOk(externalFilesDir: File): Boolean = try {
        val f = File(externalFilesDir, PROBE_FILE)
        f.isFile && f.readText().trim() == PROBE_OK
    } catch (_: Exception) {
        false
    }

    /**
     * 一键复制给用户粘进 Termux 的命令。
     * 第一步打开 allow-external-apps（必须，否则 App 发的 Intent 被静默拒绝）；
     * 第二步重载设置使其生效。环境安装由 App 的「初始化环境」按钮通过 RUN_COMMAND 执行，
     * 这里只处理手动开关这一步——把两件事拆开，用户更容易理解。
     * @param appPackage 用于展示，脚本本身不硬编码路径
     */
    fun copyCommand(appPackage: String = "com.minillama.aichat"): String = """
        # ① 允许外部 App 调用 Termux：整段复制后回车运行；每一行都有前缀，切勿单独敲 allow-external-apps
        grep -q '^allow-external-apps[[:space:]]*=[[:space:]]*true' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps = true' >> ~/.termux/termux.properties
        termux-reload-settings
        echo '✅ 外部调用已开启，请回到 App 继续'
    """.trimIndent()

    /**
     * 生成「检测并写就绪标志」脚本：追加到 setup 脚本末尾，由 Termux 执行。
     * 只有 openjdk / gradle / sdkmanager / platform 34 全部就位才写 SETUP_DONE，
     * 防止用户只装了一半就解锁编译按钮。
     */
    fun verifyAndMarkScript(appPackage: String): String = """
        #!/data/data/com.termux/files/usr/bin/bash
        STATUS_DIR="/sdcard/Android/data/$appPackage/files"
        STATUS_FILE="${'$'}STATUS_DIR/termux_env_ready"
        OK=1
        command -v gradle >/dev/null 2>&1 || OK=0
        command -v java >/dev/null 2>&1 || OK=0
        [ -x "${'$'}HOME/android-sdk/cmdline-tools/latest/bin/sdkmanager" ] || OK=0
        [ -d "${'$'}HOME/android-sdk/platforms/android-34" ] || OK=0
        mkdir -p "${'$'}STATUS_DIR" 2>/dev/null || OK=0
        if [ "${'$'}OK" = "1" ]; then
          echo "$STATUS_OK" > "${'$'}STATUS_FILE"
        else
          echo "NOT_READY" > "${'$'}STATUS_FILE"
        fi
    """.trimIndent() + "\n"

    /**
     * 纯判定：外部目录下的就绪标志是否存在且内容为 SETUP_DONE。
     * @param externalFilesDir App 的 getExternalFilesDir(null)
     */
    fun isEnvironmentReady(externalFilesDir: File): Boolean = try {
        val f = File(externalFilesDir, STATUS_FILE)
        f.isFile && f.readText().trim() == STATUS_OK
    } catch (_: Exception) {
        false
    }

    /** 读取标志里的原始内容（SETUP_DONE / NOT_READY / null），用于向导给出具体提示 */
    fun statusOf(externalFilesDir: File): String? = try {
        File(externalFilesDir, STATUS_FILE).takeIf { it.isFile }?.readText()?.trim()
    } catch (_: Exception) {
        null
    }
}
