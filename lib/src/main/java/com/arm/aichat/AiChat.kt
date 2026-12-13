package com.arm.aichat

import android.content.Context
import com.arm.aichat.internal.InferenceEngineImpl

/**
 * Main entry point for Arm's AI Chat library.
 */
object AiChat {
    /**
     * Get the inference engine single instance.
     */
    fun getInferenceEngine(context: Context) = InferenceEngineImpl.getInstance(context)

    /**
     * 诊断版：安装 native 崩溃捕获（SIGSEGV 等写 backtrace 到 logPath）。
     * 需在引擎 load 之前调用；与 Java 层 UncaughtExceptionHandler 配合定位闪退。
     */
    fun installCrashHandler(context: Context, logPath: String) {
        (InferenceEngineImpl.getInstance(context) as InferenceEngineImpl).installCrashHandler(logPath)
    }
}
