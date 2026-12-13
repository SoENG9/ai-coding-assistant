package com.minillama

import android.app.ActivityManager
import android.content.Context

/**
 * [v15.0] 端侧编译防 OOM 闸门。
 *
 * 背景：K2 编译器在进程内解码大块 dex + D8 转 dex，峰值再吃 1~2GB；而本地 LLM
 * 已常驻 1.5GB+。两者叠加必然 OOM（真机证据见 runGeneration 的低内存闸注释）。
 * 因此编译前必须：① 读可用内存，低于阈值直接拒绝；② 挂起本地模型释放内存。
 *
 * 本文件只放纯查询与策略（阈值 / 文案），不碰 Context 之外的状态，便于单测。
 * 真正的「卸载模型 → 编译 → 重载」编排在 MainActivity.suspendModelForCompile 里。
 */
object MemoryGuard {

    /** 可用内存低于此值（MB）时禁止启动端侧编译 */
    const val MIN_FREE_MB: Long = 800L

    /**
     * 当前可用内存（MB）。用 ActivityManager 的 availMem——它是系统口径的
     * 「当前可立即分配给新进程的内存」，比 Runtime.maxMemory 更能反映 OOM 风险。
     */
    fun availableMb(ctx: Context): Long = try {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        info.availMem / 1048576L
    } catch (_: Throwable) {
        -1L   // 读不到就当作「未知」，由 canCompile 决定放行还是保守拒绝
    }

    /** 是否允许启动端侧编译：读不到内存时保守放行，避免误伤（真机绝大多数可读） */
    fun canCompile(ctx: Context): Boolean {
        val mb = availableMb(ctx)
        return mb < 0L || mb >= MIN_FREE_MB
    }

    /** 内存不足时的提示文案（含实测值与建议） */
    fun blockedReason(ctx: Context): String {
        val mb = availableMb(ctx)
        return "可用内存仅 ${mb}MB（编译需 ≥ ${MIN_FREE_MB}MB）。请先卸载模型、关闭后台大应用，或用 Termux 联动编译。"
    }

    /** 纯函数版判定，供单测直接喂内存值 */
    fun canCompileWith(availableMb: Long): Boolean = availableMb < 0L || availableMb >= MIN_FREE_MB
}
