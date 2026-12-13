package com.minillama

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast

/**
 * [v11.0] 手机端 IDE 联动。
 *
 * 设计背景：
 * CodeAssist / PocketCode / AIDE / Kotlin Compiler 离线 IDE 都是「独立 App」，
 * 无法作为 SDK 嵌进本应用；但它们都带完整的手机端编译链（kotlinc + aapt2 + d8 + apksigner）。
 * 因此本应用负责「AI 生成代码 → 导出可编译项目 ZIP」，再把这些 ZIP 一键交给
 * 手机上已安装的 IDE / Termux 去编译成 APK —— 复用成熟工具链，比自己端侧签名可靠得多。
 *
 * 集成方式（按可靠性排序）：
 *   1. 精确 Intent：对已知包名的 IDE（AIDE / Termux）用 setPackage 精确跳转；
 *   2. 通用分享：ACTION_SEND + application/zip，让系统列出所有能打开的 App；
 *   3. Termux RUN_COMMAND：可选，把「解压 + gradlew assembleDebug」命令发给 Termux。
 */
object PhoneIdeLauncher {

    data class IdeApp(
        val name: String,
        val packageName: String,
        val desc: String,
        /** 是否支持通过 ACTION_SEND 接收 ZIP */
        val acceptsZip: Boolean = true
    )

    /** [v12.0] CodeAssist 官方包名（Google Play / GitHub tyron12233/CodeAssist）。 */
    const val PACKAGE_CODEASSIST = "com.tyron.code"

    /** 已知 IDE 清单。包名无法 100% 保证的用通用分享兜底，不写死精确跳转。 */
    val KNOWN_IDES = listOf(
        IdeApp("AIDE", "com.aide.ui", "老牌手机 IDE，直接打开项目目录", acceptsZip = false),
        IdeApp("Termux", "com.termux", "命令行编译，最灵活", acceptsZip = true),
        // [v12.0] 修正包名：旧值 com.coding.codeassistant 是错的，永远检测不到安装。
        // CodeAssist 官方 Manifest 支持 ACTION_VIEW + application/zip 直接导入 Gradle 项目，
        // 端侧完成 Kotlin 编译 + D8 dexing + 打包 + APK 签名（A 方案）。
        IdeApp("CodeAssist", PACKAGE_CODEASSIST, "端侧编译 Kotlin/D8/打包/签名，全在手机", acceptsZip = true),
        IdeApp("PocketCode", "com.pocketcode.app", "主打 Vibe coding 的 AI 结对 IDE", acceptsZip = true)
    )

    /** 检测设备上实际安装了哪些 IDE */
    fun detectInstalled(context: Context): List<IdeApp> {
        val pm = context.packageManager
        return KNOWN_IDES.filter { app ->
            try {
                pm.getPackageInfo(app.packageName, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
    }

    /**
     * [v12.0 / A 方案] 把 Gradle 项目 ZIP 精确交给 CodeAssist 导入，由其端侧工具链
     * （Kotlin 编译器 + D8 dexing + 打包 + APK 签名）在手机上编译出可安装 APK。
     *
     * 依据 CodeAssist 官方 Manifest：MainActivity 声明了
     *   ACTION_VIEW + mimeType application/zip 的 intent-filter，
     *   注释原文 "Import a project from a .zip (a downloaded repository, a wizard's output)"。
     * 因此必须用 VIEW + application/zip + setPackage，而不是 ACTION_SEND
     * （其 SEND filter 只收 text 类 / json / xml，zip 不会被列出）。
     *
     * 返回是否成功发出 Intent。
     */
    fun openZipInCodeAssist(context: Context, uri: Uri, fileName: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setPackage(PACKAGE_CODEASSIST)
            setDataAndType(uri, "application/zip")
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            android.util.Log.w("PhoneIdeLauncher", "openZipInCodeAssist failed: ${e.message}")
            false
        }
    }

    /**
     * 把项目 ZIP 通过系统分享面板交给目标 IDE。
     * 这是最稳的方式：不依赖各 IDE 私有的 intent action，系统会把所有能处理 zip 的 App 列出来，
     * 用户在面板里选 CodeAssist / AIDE / Termux / 文件管理器均可。
     */
    fun shareZip(context: Context, uri: Uri, fileName: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            putExtra(Intent.EXTRA_TEXT, "本地 AI 生成的项目，请用手机 IDE 打开编译成 APK")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "选择手机 IDE / 应用打开项目")
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(chooser)
        } catch (e: Exception) {
            Toast.makeText(context, "无法分享：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 尝试将「解压 + 编译」命令发给 Termux（需在 Termux 设置里开启「允许外部 App 运行命令」）。
     * zipPath 是 ZIP 的绝对路径；命令会解压到 ~/llama-build/<工程名> 并执行 gradlew。
     */
    fun buildWithTermux(context: Context, zipPath: String, projectName: String): Boolean {
        val cmd = "mkdir -p ~/llama-build && cd ~/llama-build && " +
                "unzip -o '$zipPath' -d '$projectName' && cd '$projectName' && " +
                "chmod +x gradlew && ./gradlew assembleDebug"
        return try {
            val intent = Intent("com.termux.RUN_COMMAND").apply {
                setPackage("com.termux")
                putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c", cmd))
                putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            false
        }
    }
}
