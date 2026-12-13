package com.arm.aichat

import com.arm.aichat.InferenceEngine.State
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Interface defining the core LLM inference operations.
 */
interface InferenceEngine {
    /**
     * Current state of the inference engine
     */
    val state: StateFlow<State>

    /**
     * Load a model from the given path.
     *
     * @param pathToModel 主模型路径
     * @param draftPath 草稿模型路径（投机解码已停用，保留参数兼容，传 null 即可）
     * @param nGpuLayers GPU 卸载层数，默认固化为 20（实测 Qwen1.5B 安全上限，
     * 超过 20 层会超出 OpenCL 显存边界产生计算溢出乱码，超过部分自动钳制）
     * @param onStage [v8.0 B1] 加载阶段回调（在主线程调用，供 UI 显示进度）。
     *   0=开始装载权重，1=权重装载完成/开始准备上下文，2=全部就绪。
     *   留空则无副作用，保持向后兼容。
     * @throws UnsupportedArchitectureException if model architecture not supported
     */
    suspend fun loadModel(
        pathToModel: String,
        draftPath: String? = null,
        nGpuLayers: Int = 20,
        onStage: ((Int) -> Unit)? = null
    )

    /**
     * [v12.16] 当前模型装载进度 0~1（native progress_callback 回写）。
     * 装载期间轮询此值可在 UI 显示百分比；未在装载时返回 0 或 1。
     */
    fun currentLoadProgress(): Float

    /**
     * Whether the OpenCL GPU backend was successfully activated.
     * Meaningful only after [loadModel] has completed.
     */
    fun isGpuActive(): Boolean

    /**
     * Human-readable backend status, e.g. "GPU (OpenCL)" or "CPU（无 GPU 设备）".
     * Meaningful only after [loadModel] has completed.
     */
    fun gpuBackendStatus(): String

    /**
     * 上一次生成的结束原因（native 侧埋点）：
     * 1 = 正常遇到 EOG；2 = 达到 n_predict 上限（截断）；3 = 解码失败（截断）；0 = 未知。
     * 只有 1 才算"模型自己写完了"，其余都应当按截断处理并重试。
     */
    fun lastStopReason(): Int

    /**
     * [v4.9.5] 立即请求中止在途生成：同时置位 Kotlin 与 native 的停止标志，
     * 让 generateNextToken 循环在下一个 token 边界退出。用户点「停止」时调用，
     * 避免 native 生成循环空转并与随后到来的新 prompt 并发踩踏 KV。
     */
    fun requestCancel()

    /**
     * 调整采样温度（下一次 [sendUserPrompt] 生效）。
     * 打回重写时逐稿升温：低温锁死在单 token 循环时，只能换分布重来。
     */
    fun setGenerationTemp(temp: Float)

    /**
     * Sends a system prompt to the loaded model
     */
    suspend fun setSystemPrompt(systemPrompt: String)

    /**
     * 彻底重置会话：清空 KV Cache、消息历史、采样器状态，然后重新注入 [systemPrompt]。
     * 「清空对话」必须走这里——只清 UI 列表不清 KV，上一轮的乱码会留在显存里继续污染。
     */
    suspend fun resetConversation(systemPrompt: String)

    /**
     * 运行时替换系统提示词（多端模式切换用）：不重载模型，直接重建 native 前缀。
     * native 侧发现文本变化会 MISS → 清空对话历史与 KV → 按新 prompt 重算，
     * 因此切换后必须重新开始对话（历史上下文不会跨模式保留）。
     * @throws IllegalStateException 模型未就绪时调用
     */
    suspend fun switchSystemPrompt(systemPrompt: String)

    /**
     * Sends a user prompt to the loaded model and returns a Flow of generated tokens.
     */
    fun sendUserPrompt(message: String, predictLength: Int = DEFAULT_PREDICT_LENGTH): Flow<String>

    /**
     * Unloads the currently loaded model.
     */
    fun cleanUp()

    /**
     * Cleans up resources when the engine is no longer needed.
     */
    fun destroy()

    /**
     * States of the inference engine
     */
    sealed class State {
        object Uninitialized : State()
        object Initializing : State()
        object Initialized : State()

        object LoadingModel : State()
        object UnloadingModel : State()
        object ModelReady : State()

        object ProcessingSystemPrompt : State()
        object ProcessingUserPrompt : State()

        object Generating : State()

        data class Error(val exception: Exception) : State()
    }

    companion object {
        const val DEFAULT_PREDICT_LENGTH = 1024
    }
}

val State.isUninterruptible
    get() = this is State.Initializing ||
        this is State.LoadingModel ||
        this is State.UnloadingModel ||
        this is State.ProcessingSystemPrompt ||
        this is State.ProcessingUserPrompt

val State.isModelLoaded: Boolean
    get() = this is State.ModelReady ||
        this is State.ProcessingSystemPrompt ||
        this is State.ProcessingUserPrompt ||
        this is State.Generating

class UnsupportedArchitectureException : Exception()
