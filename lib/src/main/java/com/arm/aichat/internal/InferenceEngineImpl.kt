package com.arm.aichat.internal

import android.content.Context
import android.util.Log
import com.arm.aichat.InferenceEngine
import com.arm.aichat.UnsupportedArchitectureException
import com.arm.aichat.internal.InferenceEngineImpl.Companion.getInstance
import dalvik.annotation.optimization.FastNative
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * JNI wrapper for the llama.cpp library providing Android-friendly access to large language models.
 *
 * This class implements a singleton pattern for managing the lifecycle of a single LLM instance.
 * All operations are executed on a dedicated single-threaded dispatcher to ensure thread safety
 * with the underlying C++ native code.
 *
 * The typical usage flow is:
 * 1. Get instance via [getInstance]
 * 2. Load a model with [loadModel]
 * 3. Send prompts with [sendUserPrompt]
 * 4. Generate responses as token streams
 * 5. Perform [cleanUp] when done with a model
 * 6. Properly [destroy] when completely done
 *
 * State transitions are managed automatically and validated at each operation.
 *
 * @see ai_chat.cpp for the native implementation details
 */
internal class InferenceEngineImpl private constructor(
    private val nativeLibDir: String
) : InferenceEngine {

    companion object {
        private val TAG = InferenceEngineImpl::class.java.simpleName

        /** GPU 卸载层安全上限：实测 Qwen1.5B 超过 20 层会超出 Adreno OpenCL 显存边界。 */
        internal const val MAX_GPU_LAYERS = 20

        @Volatile
        private var instance: InferenceEngine? = null

        /** [v4.9.4] App 传入的崩溃日志路径；so 异步加载完成后据此补装 native handler。 */
        @Volatile
        var pendingCrashLogPath: String? = null

        /**
         * Create or obtain [InferenceEngineImpl]'s single instance.
         *
         * @param Context for obtaining native library directory
         * @throws IllegalArgumentException if native library path is invalid
         * @throws UnsatisfiedLinkError if library failed to load
         */
        internal fun getInstance(context: Context) =
            instance ?: synchronized(this) {
                val nativeLibDir = context.applicationInfo.nativeLibraryDir
                require(nativeLibDir.isNotBlank()) { "Expected a valid native library path!" }

                try {
                    Log.i(TAG, "Instantiating InferenceEngineImpl,,,")
                    InferenceEngineImpl(nativeLibDir).also { instance = it }
                } catch (e: UnsatisfiedLinkError) {
                    Log.e(TAG, "Failed to load native library from $nativeLibDir", e)
                    throw e
                }
            }
    }

    /**
     * JNI methods
     * @see ai_chat.cpp
     */
    @FastNative
    private external fun init(nativeLibDir: String)

    @FastNative
    private external fun load(modelPath: String): Int

    /** [v12.16] 当前模型装载进度 0~1（native progress_callback 回写，UI 轮询显示百分比） */
    @FastNative
    private external fun loadProgressNative(): Float

    /** [v12.16] 对 UI 暴露装载进度查询 */
    override fun currentLoadProgress(): Float = try { loadProgressNative() } catch (_: Exception) { 0f }

    /** 设置 GPU 卸载层数：-1=全部，>=0=部分。须在 load 之前调用。 */
    @FastNative
    private external fun setNGpuLayers(n: Int)

    /** [speculative] 加载草稿模型；返回 0 表示启用投机，非 0 表示回退单模型。 */
    @FastNative
    private external fun loadDraftModel(draftPath: String): Int

    @FastNative
    private external fun prepare(): Int

    @FastNative
    private external fun systemInfo(): String

    @FastNative
    private external fun processSystemPrompt(systemPrompt: String): Int

    @FastNative
    private external fun processUserPrompt(userPrompt: String, predictLength: Int): Int

    @FastNative
    private external fun generateNextToken(): String?

    @FastNative
    private external fun unload()

    @FastNative
    private external fun shutdown()

    @FastNative
    private external fun isGpuActiveNative(): Boolean

    @FastNative
    private external fun gpuBackendStatusNative(): String
    private external fun lastStopReasonNative(): Int
    private external fun setGenerationTempNative(temp: Float)
    private external fun resetConversationNative(): Int
    private external fun setCrashLogPathNative(path: String)
    private external fun requestCancelNative()

    /** 诊断版：安装 native 崩溃捕获，把堆栈写入 [logPath]。
     *  v4.9.4 修复：so 是在 init{} 的异步协程里才 System.loadLibrary 的，
     *  本方法若在 that 之前同步调用会抛 UnsatisfiedLinkError（v4.9.1~v4.9.3 的
     *  native 抓包从未真正生效，就是这个原因）。这里先记下路径，so 就绪后
     *  由 init{} 自动补装；若 so 已就绪则立即安装。
     */
    fun installCrashHandler(logPath: String) {
        pendingCrashLogPath = logPath
        try {
            setCrashLogPathNative(logPath)
        } catch (e: UnsatisfiedLinkError) {
            Log.w(TAG, "native 尚未加载，崩溃捕获将在 so 就绪后补装")
        }
    }

    private val _state =
        MutableStateFlow<InferenceEngine.State>(InferenceEngine.State.Uninitialized)
    override val state: StateFlow<InferenceEngine.State> = _state.asStateFlow()

    override fun isGpuActive(): Boolean = try {
        isGpuActiveNative()
    } catch (e: Throwable) {
        Log.w(TAG, "isGpuActive probe failed", e)
        false
    }

    override fun setGenerationTemp(temp: Float) {
        try {
            setGenerationTempNative(temp)
        } catch (e: Throwable) {
            Log.w(TAG, "setGenerationTempNative failed", e)
        }
    }

    override fun lastStopReason(): Int = try {
        lastStopReasonNative()
    } catch (e: Throwable) {
        Log.w(TAG, "lastStopReasonNative failed", e)
        0
    }

    override fun requestCancel() {
        // [v4.9.5] 双标志：Kotlin 循环立即停；native 循环在下一个 token 边界停。
        _cancelGeneration = true
        try {
            requestCancelNative()
        } catch (e: Throwable) {
            Log.w(TAG, "requestCancelNative failed", e)
        }
    }

    override fun gpuBackendStatus(): String = try {
        gpuBackendStatusNative()
    } catch (e: Throwable) {
        Log.w(TAG, "gpuBackendStatus probe failed", e)
        "未知"
    }

    private var _readyForSystemPrompt = false
    @Volatile
    private var _cancelGeneration = false

    /**
     * Single-threaded coroutine dispatcher & scope for LLama asynchronous operations
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val llamaDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val llamaScope = CoroutineScope(llamaDispatcher + SupervisorJob())

    init {
        llamaScope.launch {
            try {
                check(_state.value is InferenceEngine.State.Uninitialized) {
                    "Cannot load native library in ${_state.value.javaClass.simpleName}!"
                }
                _state.value = InferenceEngine.State.Initializing
                Log.i(TAG, "Loading native library...")
                System.loadLibrary("ai-chat")
                init(nativeLibDir)
                _state.value = InferenceEngine.State.Initialized
                Log.i(TAG, "Native library loaded! System info: \n${systemInfo()}")
                // [v4.9.4] so 就绪后补装崩溃捕获（installCrashHandler 早期调用时 so 还没加载）
                pendingCrashLogPath?.let { p ->
                    try {
                        setCrashLogPathNative(p)
                        Log.i(TAG, "native crash handler 已补装: $p")
                    } catch (e: Throwable) {
                        Log.w(TAG, "native crash handler 补装失败", e)
                    }
                }

            } catch (e: Exception) {
                Log.e(TAG, "Failed to load native library", e)
                throw e
            }
        }
    }

    /**
     * Load the LLM
     */
    override suspend fun loadModel(
        pathToModel: String,
        draftPath: String?,
        nGpuLayers: Int,
        onStage: ((Int) -> Unit)?
    ) = withContext(llamaDispatcher) {
            // [v12.22.7] 允许从 Error 态重载：native load() 第一步就 release_runtime_models()，
            // 多模态失败等场景下 native 资源已释放、引擎其实是干净的。旧 check 把降级纯文本
            // 装载挡在门外 → 抛 "Cannot load model in Error!" → 界面永远停在「未加载」。
            if (_state.value is InferenceEngine.State.Error) {
                Log.w(TAG, "[v12.22.7] loadModel from Error state, reloading (native releases old resources first)")
            }
            check(_state.value is InferenceEngine.State.Initialized ||
                  _state.value is InferenceEngine.State.Error) {
                "Cannot load model in ${_state.value.javaClass.simpleName}!"
            }

            try {
                // GPU 卸载层数必须在 load 之前设置（-1=全部，>=0=部分）。
                // v4.1 安全钳制：Qwen1.5B 卸载超过 20 层（模型仅 28 层）会超出
                // Adreno OpenCL 显存边界，计算溢出产生复读乱码，强制钳到 20。
                val safeLayers = if (nGpuLayers < 0 || nGpuLayers > MAX_GPU_LAYERS) {
                    Log.w(TAG, "nGpuLayers=$nGpuLayers 超出安全上限，钳制为 $MAX_GPU_LAYERS")
                    MAX_GPU_LAYERS
                } else nGpuLayers
                setNGpuLayers(safeLayers)
                Log.i(TAG, "setNGpuLayers=$safeLayers")
                Log.i(TAG, "Checking access to model file... \n$pathToModel")
                File(pathToModel).let {
                    require(it.exists()) { "File not found" }
                    require(it.isFile) { "Not a valid file" }
                    require(it.canRead()) { "Cannot read file" }
                }

                Log.i(TAG, "Loading model... \n$pathToModel")
                _readyForSystemPrompt = false
                _state.value = InferenceEngine.State.LoadingModel
                // [v8.0 B1] 阶段0：开始装载权重（native llama_model_load_from_file）
                withContext(Dispatchers.Main) { onStage?.invoke(0) }
                load(pathToModel).let {
                    // TODO-han.yin: find a better way to pass other error codes
                    if (it != 0) throw UnsupportedArchitectureException()
                }
                // [speculative] 草稿模型必须在 load 之后、prepare 之前加载。
                // 加载失败/词表不兼容时 native 层会返回非 0 并自动回退单模型，不影响主流程。
                if (!draftPath.isNullOrBlank()) {
                    try {
                        val rc = loadDraftModel(draftPath)
                        Log.i(TAG, "Draft model load rc=$rc (0=speculation enabled)")
                    } catch (e: Exception) {
                        Log.w(TAG, "Draft model load failed, falling back to single model", e)
                    }
                }
                // [v8.0 B1] 阶段1：权重就绪，开始准备上下文（KV cache / sampler / chat template）
                withContext(Dispatchers.Main) { onStage?.invoke(1) }
                prepare().let {
                    if (it != 0) throw IOException("Failed to prepare resources")
                }
                // [v8.0 B1] 阶段2：模型完全就绪
                withContext(Dispatchers.Main) { onStage?.invoke(2) }
                Log.i(TAG, "Model loaded!")
                _readyForSystemPrompt = true

                _cancelGeneration = false
                _state.value = InferenceEngine.State.ModelReady
            } catch (e: Exception) {
                Log.e(TAG, (e.message ?: "Error loading model") + "\n" + pathToModel, e)
                _state.value = InferenceEngine.State.Error(e)
                throw e
            }
        }

    /**
     * Process the plain text system prompt
     *
     * TODO-han.yin: return error code if system prompt not correct processed?
     */
    override suspend fun setSystemPrompt(systemPrompt: String) =
        withContext(llamaDispatcher) {
            require(systemPrompt.isNotBlank()) { "Cannot process empty system prompt!" }
            check(_readyForSystemPrompt) { "System prompt must be set ** RIGHT AFTER ** model loaded!" }
            check(_state.value is InferenceEngine.State.ModelReady) {
                "Cannot process system prompt in ${_state.value.javaClass.simpleName}!"
            }

            Log.i(TAG, "Sending system prompt...")
            _readyForSystemPrompt = false
            _state.value = InferenceEngine.State.ProcessingSystemPrompt
            processSystemPrompt(systemPrompt).let { result ->
                if (result != 0) {
                    RuntimeException("Failed to process system prompt: $result").also {
                        _state.value = InferenceEngine.State.Error(it)
                        throw it
                    }
                }
            }
            Log.i(TAG, "System prompt processed! Awaiting user prompt...")
            _state.value = InferenceEngine.State.ModelReady
        }

    /**
     * 运行时替换系统提示词（多端模式切换）。
     * 与 [setSystemPrompt] 的区别：不要求"刚加载完模型"，模型就绪后再调用也允许。
     * native 侧 processSystemPrompt 会对新文本判 MISS → reset_long_term_states()
     * 清空 chat_msgs 与 KV cache → 重新 decode 新前缀，等价于开了一个全新会话。
     */
    override suspend fun resetConversation(systemPrompt: String) =
        withContext(llamaDispatcher) {
            check(_state.value is InferenceEngine.State.ModelReady) {
                "Cannot reset conversation in ${_state.value.javaClass.simpleName}!"
            }
            Log.i(TAG, "Resetting conversation (KV wipe + system prompt re-inject)")
            resetConversationNative().let { result ->
                if (result != 0) throw RuntimeException("resetConversation failed: $result")
            }
            processSystemPrompt(systemPrompt).let { result ->
                if (result != 0) throw RuntimeException("re-inject system prompt failed: $result")
            }
            _state.value = InferenceEngine.State.ModelReady
            Log.i(TAG, "Conversation reset done")
            Unit // Log.i 返回 Int，显式收敛为 Unit
        }

    override suspend fun switchSystemPrompt(systemPrompt: String) =
        withContext(llamaDispatcher) {
            require(systemPrompt.isNotBlank()) { "Cannot process empty system prompt!" }
            check(_state.value is InferenceEngine.State.ModelReady) {
                "Cannot switch system prompt in ${_state.value.javaClass.simpleName}!"
            }

            Log.i(TAG, "Switching system prompt (mode change)...")
            _state.value = InferenceEngine.State.ProcessingSystemPrompt
            try {
                processSystemPrompt(systemPrompt).let { result ->
                    if (result != 0) {
                        throw RuntimeException("Failed to switch system prompt: $result")
                    }
                }
                _state.value = InferenceEngine.State.ModelReady
                Log.i(TAG, "System prompt switched, conversation reset")
                Unit // Log.i 返回 Int，显式收敛为 Unit，避免推导出错误返回类型
            } catch (e: Exception) {
                Log.e(TAG, "Failed to switch system prompt", e)
                _state.value = InferenceEngine.State.Error(e)
                throw e
            }
        }

    /**
     * Send plain text user prompt to LLM, which starts generating tokens in a [Flow]
     */
    override fun sendUserPrompt(
        message: String,
        predictLength: Int,
    ): Flow<String> = flow {
        require(message.isNotEmpty()) { "User prompt discarded due to being empty!" }
        check(_state.value is InferenceEngine.State.ModelReady) {
            "User prompt discarded due to: ${_state.value.javaClass.simpleName}"
        }

        try {
            Log.i(TAG, "Sending user prompt...")
            _readyForSystemPrompt = false
            // [v5.9] 复位上一轮的停止标志：原先只在 loadModel 时复位，
            // 点过一次「停止」后 _cancelGeneration 一直为 true，
            // 下一轮 while(!_cancelGeneration) 直接跳过 → 静默 0 token 结束。
            _cancelGeneration = false
            _state.value = InferenceEngine.State.ProcessingUserPrompt

            processUserPrompt(message, predictLength).let { result ->
                if (result != 0) {
                    Log.e(TAG, "Failed to process user prompt: $result")
                    // [v5.9] 关键自愈：失败也必须把状态机拨回 ModelReady。
                    // 原先直接 return@flow，状态永远卡死在 ProcessingUserPrompt，
                    // 之后每次 sendUserPrompt 都抛 "User prompt discarded due to:
                    // ProcessingUserPrompt"，清空对话也无法恢复，只能重载模型。
                    _state.value = InferenceEngine.State.ModelReady
                    return@flow
                }
            }

            Log.i(TAG, "User prompt processed. Generating assistant prompt...")
            _state.value = InferenceEngine.State.Generating
            while (!_cancelGeneration) {
                generateNextToken()?.let { utf8token ->
                    if (utf8token.isNotEmpty()) emit(utf8token)
                } ?: break
            }
            if (_cancelGeneration) {
                Log.i(TAG, "Assistant generation aborted per requested.")
            } else {
                Log.i(TAG, "Assistant generation complete. Awaiting user prompt...")
            }
            _state.value = InferenceEngine.State.ModelReady
        } catch (e: CancellationException) {
            Log.i(TAG, "Assistant generation's flow collection cancelled.")
            _state.value = InferenceEngine.State.ModelReady
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error during generation!", e)
            _state.value = InferenceEngine.State.Error(e)
            throw e
        }
    }.flowOn(llamaDispatcher)

    override fun cleanUp() {
        _cancelGeneration = true
        runBlocking(llamaDispatcher) {
            when (val state = _state.value) {
                is InferenceEngine.State.ModelReady -> {
                    Log.i(TAG, "Unloading model and free resources...")
                    _readyForSystemPrompt = false
                    _state.value = InferenceEngine.State.UnloadingModel

                    unload()

                    _state.value = InferenceEngine.State.Initialized
                    Log.i(TAG, "Model unloaded!")
                    Unit
                }

                is InferenceEngine.State.Error -> {
                    Log.i(TAG, "Resetting error states...")
                    _state.value = InferenceEngine.State.Initialized
                    Log.i(TAG, "States reset!")
                    Unit
                }

                else -> throw IllegalStateException("Cannot unload model in ${state.javaClass.simpleName}")
            }
        }
    }

    /**
     * Cancel all ongoing coroutines and free GGML backends
     */
    override fun destroy() {
        _cancelGeneration = true
        runBlocking(llamaDispatcher) {
            _readyForSystemPrompt = false
            when(_state.value) {
                is InferenceEngine.State.Uninitialized -> {}
                is InferenceEngine.State.Initialized -> shutdown()
                else -> { unload(); shutdown() }
            }
        }
        llamaScope.cancel()
    }
}
