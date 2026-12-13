package com.minillama

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 模型状态：胶囊灯 灰=未加载 / 橙=加载中 / 绿=就绪 */
enum class ModelStatus { IDLE, LOADING, READY }

/**
 * [v13.0] Perplexity 底部四 tab。
 * SEARCH=提问/对话页（原聊天页），DISCOVER=本地发现卡片流，
 * LIBRARY=资料库线程列表，PROFILE=我的（设置/云端/模型入口）。
 */
enum class AppTab { SEARCH, DISCOVER, LIBRARY, PROFILE }

/** 悬浮状态胶囊：速度、进度、token 数 */
data class LiveInfo(
    val visible: Boolean = false,
    val text: String = "",
    val speed: Float = 0f,
    val progress: Float = -1f, // -1=不确定（转圈），0..1=确定
    val tokens: Int = 0
)

/** 顶部细进度条 + 分步状态 */
data class StepInfo(
    val visible: Boolean = false,
    val text: String = "",
    val progress: Float = 0f,
    val nextEnabled: Boolean = false
)

/**
 * [v10.0] UI 状态镜像。
 *
 * 设计原则：业务真值仍在 MainActivity（审查/分步/引擎深度依赖），本 VM 只做 UI 展示镜像 +
 * action 通道。这样既完成 Compose 化，又不触碰已修好的 5400 行业务逻辑。
 *
 * 核心：updateStreamThrottled() 对流式 token 做 80ms 节流——这是根治"代码框一直闪烁"的关键：
 * 旧实现每 token 都 notifyItemChanged → RecyclerView 全量 removeAllViews 重建；
 * 新实现节流后才发布一次快照，Compose 用 key 稳定 + 局部重组，不会全量重建。
 */
class ChatViewModel : ViewModel() {

    private val _messages = MutableStateFlow<List<Message>>(emptyList())
    val messages: StateFlow<List<Message>> = _messages.asStateFlow()

    private var lastStreamPublishMs = 0L
    companion object { private const val STREAM_THROTTLE_MS = 80L }

    /** 全量发布（结构变化：新增消息/定稿/清空）——立即生效 */
    fun publishMessages(list: List<Message>) {
        lastStreamPublishMs = System.currentTimeMillis()
        _messages.value = list.toList()
    }

    /** 流式内容更新：节流，返回是否真正发布（MainActivity 据此决定是否滚动） */
    fun updateStreamThrottled(list: List<Message>): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastStreamPublishMs < STREAM_THROTTLE_MS) return false
        lastStreamPublishMs = now
        _messages.value = list.toList()
        return true
    }

    /**
     * [v11.2] 流式内容 + 状态胶囊合并节流发布。
     * 旧实现每个 token 都 lifecycleScope.launch 切主线程更新 live（3~4 token/s 时每秒 3~4 次
     * 协程调度 + 重组），开销浪费。合并后同一节流窗口内一次性发布 messages 和 live，
     * StateFlow 赋值本身线程安全，无需切主线程，彻底去掉这笔开销。
     */
    fun updateStreamAndLive(list: List<Message>, info: LiveInfo): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastStreamPublishMs < STREAM_THROTTLE_MS) return false
        lastStreamPublishMs = now
        _messages.value = list.toList()
        _live.value = info
        return true
    }

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()
    fun syncGenerating(v: Boolean) { _isGenerating.value = v }

    private val _live = MutableStateFlow(LiveInfo())
    val live: StateFlow<LiveInfo> = _live.asStateFlow()
    fun syncLive(info: LiveInfo) { _live.value = info }

    data class ModelInfo(
        val label: String,        // 胶囊短文本，如 "Qwen2.5-Coder-3B"
        val detail: String,       // 设置里显示的完整信息
        val status: ModelStatus,
        val ready: Boolean
    )
    private val _modelInfo = MutableStateFlow(
        ModelInfo("未加载", "加载 .gguf 模型后即可离线生成", ModelStatus.IDLE, false)
    )
    val modelInfo: StateFlow<ModelInfo> = _modelInfo.asStateFlow()
    fun syncModelInfo(label: String, detail: String, status: ModelStatus, ready: Boolean) {
        _modelInfo.value = ModelInfo(label, detail, status, ready)
    }

    /**
     * 仅更新模型「详情」文本（加载进度/搜索提示期间复用），保留灯状态与胶囊短名。
     * [v12.2] 修复「左上角模型名偶尔变回原始文件名」：旧实现把 text 同时写进 label，
     * 而联网搜索结束时 setModelText(modelInfoText) 的 modelInfoText 以原始文件名开头，
     * 于是胶囊被污染成 `qwen3-<时间戳>.g...`。胶囊短名只在 syncModelInfo 时由
     * formatModelLabel 结构化生成，加载/搜索进度只更新 detail，绝不覆盖 label。
     */
    fun syncModelText(text: String) {
        val m = _modelInfo.value
        _modelInfo.value = m.copy(detail = text)
    }

    /** 仅更新状态灯 */
    fun syncModelStatus(status: ModelStatus) {
        _modelInfo.value = _modelInfo.value.copy(status = status)
    }

    private val _inputText = MutableStateFlow("")
    val inputText: StateFlow<String> = _inputText.asStateFlow()
    fun setInputText(v: String) { _inputText.value = v }

    private val _inputHint = MutableStateFlow("输入编程需求…")
    val inputHint: StateFlow<String> = _inputHint.asStateFlow()
    fun syncInputHint(v: String) { _inputHint.value = v }

    private val _inputEnabled = MutableStateFlow(false)
    val inputEnabled: StateFlow<Boolean> = _inputEnabled.asStateFlow()
    fun syncInputEnabled(v: Boolean) { _inputEnabled.value = v }

    private val _devMode = MutableStateFlow(DevMode.KOTLIN)
    val devMode: StateFlow<DevMode> = _devMode.asStateFlow()
    fun syncDevMode(v: DevMode) { _devMode.value = v }

    // [v11.5] 所有模式默认联网；开关保留在设置抽屉，可手动关闭
    private val _searchOn = MutableStateFlow(true)
    val searchOn: StateFlow<Boolean> = _searchOn.asStateFlow()
    fun syncSearchOn(v: Boolean) { _searchOn.value = v }

    private val _stepOn = MutableStateFlow(false)
    val stepOn: StateFlow<Boolean> = _stepOn.asStateFlow()
    fun syncStepOn(v: Boolean) { _stepOn.value = v }

    /**
     * [v12.27.0] 排错子模式开关（仅 Kotlin/Web）。打开后输入框提示词变为「请粘贴报错日志…」，
     * 发送时切到「资深代码审查员」system prompt，并自动带上最近一次生成的代码。
     * 闲聊模式不受影响，切模式/清空对话时由 Activity 复位。
     */
    private val _debugOn = MutableStateFlow(false)
    val debugOn: StateFlow<Boolean> = _debugOn.asStateFlow()
    fun setDebugOn(v: Boolean) { _debugOn.value = v }

    private val _gpuLayers = MutableStateFlow(0)
    val gpuLayers: StateFlow<Int> = _gpuLayers.asStateFlow()
    fun syncGpuLayers(v: Int) { _gpuLayers.value = v }

    private val _stepInfo = MutableStateFlow(StepInfo())
    val stepInfo: StateFlow<StepInfo> = _stepInfo.asStateFlow()
    fun syncStepInfo(info: StepInfo) { _stepInfo.value = info }

    private val _settingsOpen = MutableStateFlow(false)
    val settingsOpen: StateFlow<Boolean> = _settingsOpen.asStateFlow()
    fun setSettingsOpen(v: Boolean) { _settingsOpen.value = v }

    private val _saveDialogOpen = MutableStateFlow(false)
    val saveDialogOpen: StateFlow<Boolean> = _saveDialogOpen.asStateFlow()
    fun setSaveDialogOpen(v: Boolean) { _saveDialogOpen.value = v }

    // [v12.26.0] 贴代码直接打包对话框：底栏「贴码」按钮呼出，不依赖 AI 生成/对话内容
    private val _pasteBuildOpen = MutableStateFlow(false)
    val pasteBuildOpen: StateFlow<Boolean> = _pasteBuildOpen.asStateFlow()
    fun setPasteBuildOpen(v: Boolean) { _pasteBuildOpen.value = v }

    private val _saveItems = MutableStateFlow<List<String>>(emptyList())
    val saveItems: StateFlow<List<String>> = _saveItems.asStateFlow()
    fun setSaveItems(v: List<String>) { _saveItems.value = v }

    private val _saveHasExport = MutableStateFlow(false)
    val saveHasExport: StateFlow<Boolean> = _saveHasExport.asStateFlow()
    fun setSaveHasExport(v: Boolean) { _saveHasExport.value = v }

    // [v12.25.0] 轻量命名框：新建软件需求发送后自动弹出，只填软件名 + 约束。
    // feature = 暂存的原始需求文本；suggested = 从需求推断的预填名。
    private val _nameDialogFeature = MutableStateFlow("")
    val nameDialogFeature: StateFlow<String> = _nameDialogFeature.asStateFlow()
    private val _nameDialogSuggested = MutableStateFlow("")
    val nameDialogSuggested: StateFlow<String> = _nameDialogSuggested.asStateFlow()
    private val _nameDialogOpen = MutableStateFlow(false)
    val nameDialogOpen: StateFlow<Boolean> = _nameDialogOpen.asStateFlow()
    fun openNameDialog(feature: String, suggested: String) {
        _nameDialogFeature.value = feature
        _nameDialogSuggested.value = suggested
        _nameDialogOpen.value = true
    }
    fun closeNameDialog() {
        _nameDialogOpen.value = false
        _nameDialogFeature.value = ""
        _nameDialogSuggested.value = ""
    }

    // [v12.16] 当前已装载的模型文件名（底栏模型 chip 下拉菜单的选中标记）
    private val _loadedModelFile = MutableStateFlow<String?>(null)
    val loadedModelFile: StateFlow<String?> = _loadedModelFile.asStateFlow()
    fun setLoadedModelFile(v: String?) { _loadedModelFile.value = v }

    // [v12.17] 系统深浅色：宿主 Activity 从 uiMode 显式推送，驱动 AppTheme 重组。
    // 声明 configChanges 后 Activity 不再因深浅色切换重建，模型得以保持在内存里。
    private val _themeDark = MutableStateFlow(true)
    val themeDark: StateFlow<Boolean> = _themeDark.asStateFlow()
    fun syncThemeDark(v: Boolean) { _themeDark.value = v }

    // [v12.35.0] 云端大模型：配置快照 + 独立配置页开关。
    // 业务真值（是否走云端、Key、模型）由 MainActivity 的 CloudConfigStore 持有，
    // 这里只做 UI 镜像；切换后由 Activity 调 syncCloudConfig 推回来驱动重组。
    private val _cloudConfig = MutableStateFlow(CloudConfig())
    val cloudConfig: StateFlow<CloudConfig> = _cloudConfig.asStateFlow()
    fun syncCloudConfig(cfg: CloudConfig) { _cloudConfig.value = cfg }

    private val _cloudConfigOpen = MutableStateFlow(false)
    val cloudConfigOpen: StateFlow<Boolean> = _cloudConfigOpen.asStateFlow()
    fun setCloudConfigOpen(v: Boolean) { _cloudConfigOpen.value = v }

    // ============ [v14.5.0] Termux 联动编译 ============
    /** Termux 编译面板开关（设置抽屉 → 一键编译） */
    private val _termuxOpen = MutableStateFlow(false)
    val termuxOpen: StateFlow<Boolean> = _termuxOpen.asStateFlow()
    fun setTermuxOpen(v: Boolean) { _termuxOpen.value = v }

    /** 编译状态镜像：环境初始化 / 生成工程 / 轮询中 / 成功 / 失败 */
    private val _termuxState = MutableStateFlow(TermuxBuildState())
    val termuxState: StateFlow<TermuxBuildState> = _termuxState.asStateFlow()
    fun syncTermuxState(s: TermuxBuildState) { _termuxState.value = s }

    /** [v15.0] 首次防呆向导开关：环境未就绪时先弹向导，就绪后放行编译面板 */
    private val _termuxWizardOpen = MutableStateFlow(false)
    val termuxWizardOpen: StateFlow<Boolean> = _termuxWizardOpen.asStateFlow()
    fun setTermuxWizardOpen(v: Boolean) { _termuxWizardOpen.value = v }

    /** [v15.0] 环境是否已就绪（由 Activity 轮询标志文件后推送） */
    private val _termuxEnvReady = MutableStateFlow(false)
    val termuxEnvReady: StateFlow<Boolean> = _termuxEnvReady.asStateFlow()
    fun syncTermuxEnvReady(v: Boolean) { _termuxEnvReady.value = v }

    /** [v15.0] 编译后是否自动重载模型（MemoryGuard 预设；持久化在 Activity 的 prefs） */
    private val _reloadAfterCompile = MutableStateFlow(false)
    val reloadAfterCompile: StateFlow<Boolean> = _reloadAfterCompile.asStateFlow()
    fun syncReloadAfterCompile(v: Boolean) { _reloadAfterCompile.value = v }

    // ============ [v13.0] Perplexity 形态：底部导航 + 资料库线程 ============

    private val _appTab = MutableStateFlow(AppTab.SEARCH)
    val appTab: StateFlow<AppTab> = _appTab.asStateFlow()
    fun setAppTab(v: AppTab) { _appTab.value = v }

    // ============ [v13.3] 跨页 UI 信号 ============
    /** 模型选择弹窗：从「我的」页主卡片也能唤出，故提升到 VM 共享 */
    private val _modelSheetOpen = MutableStateFlow(false)
    val modelSheetOpen: StateFlow<Boolean> = _modelSheetOpen.asStateFlow()
    fun setModelSheetOpen(v: Boolean) { _modelSheetOpen.value = v }

    /** 输入框聚焦信号（计数器）：发现页/快捷卡填充后请求焦点，观察值变化即聚焦 */
    private val _focusTick = MutableStateFlow(0)
    val focusTick: StateFlow<Int> = _focusTick.asStateFlow()
    fun requestInputFocus() { _focusTick.value += 1 }

    /** 全部已保存线程（UI 镜像；业务真值在 Activity 的 ThreadStore） */
    private val _threads = MutableStateFlow<List<ChatThread>>(emptyList())
    val threads: StateFlow<List<ChatThread>> = _threads.asStateFlow()
    fun syncThreads(v: List<ChatThread>) { _threads.value = v }

    /** 当前正在进行的线程 id；新对话时由 Activity 生成并推回 */
    private val _currentThreadId = MutableStateFlow("")
    val currentThreadId: StateFlow<String> = _currentThreadId.asStateFlow()
    fun syncCurrentThreadId(v: String) { _currentThreadId.value = v }
}
