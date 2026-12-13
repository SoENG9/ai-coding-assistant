package com.minillama

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import java.io.File

/**
 * [v14.5.0] Termux 联动：把「生成代码」和「真正编译」拆开。
 *
 * App 只负责产出标准 Gradle 工程；编译交给 Termux 里的 openjdk-17 + gradle + Android SDK。
 * 这样 androidx / aapt2 / 资源表这些端侧缺件全都不再是问题——Termux 就是一个完整的 Linux。
 *
 * 通信协议（Termux:Tasker 同款，需要 Termux 打开 allow-external-apps）：
 *   action  = com.termux.RUN_COMMAND
 *   service = com.termux/com.termux.app.RunCommandService
 *   extras  = RUN_COMMAND_PATH / _ARGUMENTS / _WORKDIR / _BACKGROUND / _SESSION_ACTION
 *
 * ⚠️ Android 11+ 需要 <queries><package android:name="com.termux"/></queries>，
 *    否则 PackageManager 查不到 Termux；权限 com.termux.permission.RUN_COMMAND 也必须在
 *    Manifest 里声明，否则 Termux 会直接拒绝执行。
 */
object TermuxManager {

    private const val TAG = "TermuxManager"

    const val TERMUX_PACKAGE = "com.termux"
    const val RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"

    const val EXTRA_PATH = "com.termux.RUN_COMMAND_PATH"
    const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    const val EXTRA_SESSION_ACTION = "com.termux.RUN_COMMAND_SESSION_ACTION"

    /** Termux 里的 bash 绝对路径（对外部 App 可见，不需要读 Termux 私有目录） */
    const val TERMUX_BASH = "/data/data/com.termux/files/usr/bin/bash"
    const val TERMUX_HOME = "/data/data/com.termux/files/home"
    const val TERMUX_PREFIX = "/data/data/com.termux/files/usr"

    /** Termux 是否已安装（queries 已声明，Android 11+ 才查得到） */
    fun isInstalled(ctx: Context): Boolean {
        return try {
            ctx.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            // 兜底：部分 ROM 的 getPackageInfo 仍受限，换 launch intent 再试一次
            try {
                ctx.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE) != null
            } catch (_: Exception) {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    /** 是否拿到 Termux 的执行权限（普通权限，装完 Termux 即授予；被拒时只能引导用户手动开） */
    fun hasRunPermission(ctx: Context): Boolean = try {
        ctx.checkSelfPermission(PERMISSION_RUN_COMMAND) == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) {
        false
    }

    /** 打开 Termux 主界面（让用户先完成 allow-external-apps 配置） */
    fun openTermux(ctx: Context): Boolean {
        val intent = ctx.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            ctx.startActivity(intent); true
        } catch (_: Exception) {
            false
        }
    }

    /** [v15.0.4] 「显示在其他应用上层」设置页 action 与定位到 Termux 的 data（纯常量，便于单测） */
    const val OVERLAY_SETTINGS_ACTION = "android.settings.action.MANAGE_OVERLAY_PERMISSION"
    const val OVERLAY_SETTINGS_DATA = "package:com.termux"

    /**
     * [v15.0.4] Android 10+ 下 Termux 从后台启动终端会话（响应 RUN_COMMAND）需要
     * SYSTEM_ALERT_WINDOW「显示在其他应用上层」权限。该权限属于 Termux，App 无法代授，
     * 只能跳转到系统设置页让用户手动打开。
     */
    fun overlaySettingsIntent(): Intent =
        Intent(OVERLAY_SETTINGS_ACTION, Uri.parse(OVERLAY_SETTINGS_DATA))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** [v15.0.4] 打开「显示在其他应用上层」设置页（定位到 Termux） */
    fun openOverlaySettings(ctx: Context): Boolean = try {
        ctx.startActivity(overlaySettingsIntent())
        true
    } catch (_: Exception) {
        false
    }

    /**
     * [v15.0.4] 检测 Termux 是否已获得「显示在其他应用上层」权限。
     * canDrawOverlays 只能查自己，这里用 AppOpsManager 查目标包 com.termux。
     * 查询失败一律返回 false（宁可提示用户去开，也不误判为已授权）。
     */
    fun hasOverlayPermission(ctx: Context): Boolean = try {
        val aom = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val uid = ctx.packageManager.getApplicationInfo(TERMUX_PACKAGE, 0).uid
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            aom.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, uid, TERMUX_PACKAGE)
        } else {
            @Suppress("DEPRECATION")
            aom.checkOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, uid, TERMUX_PACKAGE)
        }
        mode == AppOpsManager.MODE_ALLOWED
    } catch (_: Exception) {
        false
    }

    /** 打开 Termux 的安装页（F-Droid 版才是完整版，Play 版已停更） */
    fun openInstallPage(ctx: Context): Boolean = try {
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://f-droid.org/packages/com.termux/"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (_: Exception) {
        false
    }

    /**
     * 让 Termux 执行一个脚本文件。
     *
     * 注意用 startService 而不是 startActivity：RUN_COMMAND 的处理方是 RunCommandService。
     * Android 8+ 对后台 startService 有限制，Termux 常驻前台服务时才能立刻起来；
     * 失败时返回 false，由调用方提示用户「先打开一次 Termux」。
     */
    fun runScript(
        ctx: Context,
        script: File,
        background: Boolean = false,
        workdir: String = TERMUX_HOME
    ): Boolean {
        if (!script.isFile) {
            Log.w(TAG, "脚本不存在：${script.absolutePath}")
            return false
        }
        return runCommand(
            ctx = ctx,
            executable = TERMUX_BASH,
            arguments = arrayOf(script.absolutePath),
            workdir = workdir,
            background = background
        )
    }

    fun runCommand(
        ctx: Context,
        executable: String,
        arguments: Array<String>,
        workdir: String = TERMUX_HOME,
        background: Boolean = false
    ): Boolean {
        if (!isInstalled(ctx)) return false
        val intent = Intent().apply {
            setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
            action = ACTION_RUN_COMMAND
            putExtra(EXTRA_PATH, executable)
            putExtra(EXTRA_ARGUMENTS, arguments)
            putExtra(EXTRA_WORKDIR, workdir)
            putExtra(EXTRA_BACKGROUND, background)
            // 0 = 不切换会话；后台任务用不到 session
            putExtra(EXTRA_SESSION_ACTION, "0")
        }
        return try {
            ctx.startService(intent)
            Log.i(TAG, "已提交 Termux 命令：$executable ${arguments.joinToString(" ")}")
            true
        } catch (e: SecurityException) {
            // [v15.0.2] 缺少 com.termux.permission.RUN_COMMAND 权限时Termux的Service会拒绝
            Log.w(TAG, "提交 Termux 命令被拒：缺少 RUN_COMMAND 权限或未打开 allow-external-apps", e)
            false
        } catch (e: Exception) {
            Log.w(TAG, "提交 Termux 命令失败（${e.javaClass.simpleName}）", e)
            false
        }
    }
}
