package com.minillama

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.DocumentsContract
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import com.arm.aichat.AiChat
import com.arm.aichat.InferenceEngine
import com.arm.aichat.gguf.GgufMetadata
import com.arm.aichat.gguf.GgufMetadataReader
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID

class MainActivity : AppCompatActivity() {

    // 开发模式（Android / Web / 聊天）：System Prompt 随模式动态替换，语法严格隔离。
    // 三个模式的提示词与 Few-Shot 范例都在 DevMode.kt 里。
    // [v12.21.0] 单源化：业务真值收敛到 ChatViewModel.vm.devMode.value（StateFlow），本类只经
    // vm.devMode.value 读取、vm.syncDevMode 写入，持久化仍在本类 switchMode。

    private val prefs by lazy { getSharedPreferences("ai_programmer", Context.MODE_PRIVATE) }

    // [v13.0] Perplexity 资料库：会话线程本地持久化 + 当前线程 id
    private val threadStore by lazy { ThreadStore }
    private var currentThreadId: String = ""
    /** 资料库线程内存镜像（IO 读写后推给 UI） */
    private var threads: List<ChatThread> = emptyList()

    // [v12.35.0] 云端大模型配置（预设服务商 + 密钥 + 模型），业务真源在 SharedPreferences
    private val cloudStore by lazy { CloudConfigStore(this) }
    private var cloudConfig: CloudConfig = CloudConfig()
    // [v13.5.0] Token 管家：多平台 Key 本机存储 + 耗尽标记（额度轮换用）
    private val tokenKeys by lazy { TokenKeyStore(this) }
    private val exhaustedStore by lazy { ExhaustedStore(this) }
    /** 本轮是否走云端：发送瞬间快照，中途改配置不影响本轮；null=未决定 */
    private var cloudTurn: Boolean = false

    /** 是否正在生成：决定右下角按钮是「发送」还是「停止」 */
    private var isGenerating = false

    // [v10.0] UI 状态镜像：业务逻辑仍在本类，UI 全部交给 Compose + ViewModel
    private val vm: ChatViewModel by lazy {
        androidx.lifecycle.ViewModelProvider(this)[ChatViewModel::class.java]
    }
    /** 保存弹窗里当前列出的代码块（点击序号时据此写文件） */
    private var pendingSaveBlocks: List<CodeBlock> = emptyList()

    /** [v12.17.1] 当前软件名 + 唯一包名；端侧打包 APK 用来避免同包名覆盖上一个软件 */
    private var currentAppName: String = "Generated App"
    private var currentPackageName: String = "com.example.webapp"
    /** [v12.25.0] 命名框待发送的需求原文：发送时暂存，用户确认名字后拼 prompt 再发 */
    private var pendingNameFeature: String = ""

    /**
     * [v12.27.0] 「应用到原代码」后的当前工作代码。
     * 排错回复是整份文件的重写版，用户点「应用到原代码」后不该再去历史里翻旧块：
     * 后续的编译打包 / HTML 预览 / 下一轮排错的【背景代码】都优先取这里。
     * 清空对话、切模式、卸载模型时复位。
     */
    private var appliedKotlin: String? = null
    private var appliedHtml: String? = null

    /**
     * [v14.3.0] 端侧编译自愈：一次打包流程里只允许自动重写一次，防止云端反复改写死循环。
     * 用户重新点「打包」时复位。
     */
    private var kotlinAutoRepairTried = false

    /** [v14.5.0] Termux 联动编译协调器：生成工程 → Termux 后台 gradle → 轮询 APK */
    private lateinit var termuxBuild: TermuxBuildController

    /**
     * [v15.0.2] Termux RUN_COMMAND 权限动态申请。
     * com.termux.permission.RUN_COMMAND 是 dangerous 权限，Manifest 声明但必须在运行时申请；
     * 否则 Termux 的 RunCommandService 会拒绝 startService（抛 SecurityException），
     * 表现为「无法调起 Termux 后台任务」「探测失败」——即使 allow-external-apps 已开。
     */
    private var pendingTermuxAction: (() -> Unit)? = null
    private val termuxPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pendingTermuxAction?.invoke()
        } else {
            Toast.makeText(
                this,
                "需要授予「Termux 联动」权限才能调起编译。请在弹出的授权框点「允许」。",
                Toast.LENGTH_LONG
            ).show()
        }
        pendingTermuxAction = null
    }

    /**
     * 确保拿到 RUN_COMMAND 权限后再执行动作；已授权直接跑，否则先申请再回调执行。
     */
    private fun withTermuxPermission(action: () -> Unit) {
        if (TermuxManager.hasRunPermission(this)) {
            action()
        } else {
            pendingTermuxAction = action
            try {
                termuxPermissionLauncher.launch(TermuxManager.PERMISSION_RUN_COMMAND)
            } catch (e: Exception) {
                pendingTermuxAction = null
                Toast.makeText(this, "权限申请失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * [v12.29.0] 最近一稿「完整的代码」缓存（含被审查拦下的稿）。
     * 流式重写时气泡里只有半截新稿，历史里翻不到上一份完整文件；
     * 此时点 🐞 排错要以这份草稿为【背景代码】，否则会把半截代码当上下文发出去。
     */
    private var lastDraftCode: String? = null

    // 分步生成状态：0=未开始，1=数据层，2=渲染层，3=界面层
    private var stepStage = 0
    private var stepTask = ""
    /** [v12.15] 需求向导的 4 步分步模板接管：非空时 startNextStep 用它，普通分步模板停用 */
    private var wizardStepsSpecs: List<com.minillama.MainActivityAccess.StepSpecLike>? = null
    /** [v12.15] 向导发起的下一轮生成强制重置上下文（干净 KV，防旧上下文污染） */
    private var forceCleanNext = false
    // v4.6：宏观需求自动拆解中（Point → GameView → Activity 三连发，审查通过自动进下一步）
    private var autoDecompose = false

    // 审查拦截网的三个上限：最多 3 稿（首稿 + 2 次打回重写）
    private val maxAttempts = 3

    // [v12.16.2] 分步档位收敛为唯一 4 步（黄金切分，最适合小模型）。
    // 移除原 3/8/20 档：真机证明切太碎时模型到第 3 步就忘了前文，且多档代码维护成本高。
    private val stepCount: Int = 4
    // 每步通过审查后的代码账本：key=步号，value=该步代码块。用于跨步契约传递与最终合成。
    private val stepCodeLedger = mutableMapOf<Int, List<CodeBlock>>()

    // GPU 卸载层数档位（v13.4 与设置页 Slider 完全一致）：
    // 实测证明 Qwen1.5B 卸载 40 层（模型仅 28 层，会全量卸载）会超出 Adreno OpenCL
    // 显存边界，矩阵计算溢出产生"3333"复读乱码；20 层为完美状态。
    // 档位上限锁死 20，可选 0(纯CPU) / 8 / 12 / 16 / 20，与 UI Slider 档位一一对应。
    private val gpuLayerOptions = intArrayOf(20, 16, 12, 8, 0)
    // [v13.8] 默认 0 层（纯 CPU）：gpuLayerOptions[4]=0。真机证明 20 层 GPU 在超长
    // few-shot system prompt 解码阶段会被系统杀进程（SIGKILL，无堆栈）；0 层 CPU 稳定。
    // 档位仍保留，用户可到设置页 Slider 选 8/12/16/20（想快但承担 GPU 风险）。
    private var gpuLayerIndex = 4
    /** [v13.3] 设置页 Slider 直接设定的层数（0-20 档位）；非 null 时优先于预设档位 */
    private var customGpuLayers: Int? = null
    private val nGpuLayers: Int get() = customGpuLayers ?: gpuLayerOptions[gpuLayerIndex]

    // 记住主模型 URI，便于切换 GPU 层数后重新加载。
    private var mainModelUri: Uri? = null
    // 信息栏的「已加载模型」三行文本，联网搜索临时占用信息栏后恢复用
    private var modelInfoText: String = ""

    private lateinit var engine: InferenceEngine
    private var generationJob: Job? = null

    // [v12.22.8] 模型装载互斥：handleSelectedModel 每次调用都 launch 一个新协程，
    // 用户快速切 GPU 层数/切模型时两个协程并发进入 engine.loadModel → 第二个撞上
    // LoadingModel 状态抛 Cannot load model in LoadingModel! → FATAL EXCEPTION 崩溃。
    // 用 Mutex 串行化整段装载；再用序号丢弃过期请求（只让最后一次操作真正装载）。
    private val modelLoadMutex = Mutex()
    private val modelLoadSeq = AtomicInteger(0)

    // 生成期间持有部分唤醒锁：锁屏/息屏后 CPU 不休眠，推理不被冻住。
    // 用应用级 WakeLock，与 Activity 生命周期无关；在生成结束时释放。
    private var wakeLock: PowerManager.WakeLock? = null

    // [v15.0] 自愈闭环：本轮生成是「编译报错自动排错」，完成后把修好的代码自动应用到编辑器
    @Volatile private var autoApplyDebugResult = false

    // [v15.0.12] 自动重编译：一次「编译失败→AI修复→自动重编译」闭环只允许自动重编译一次，
    // 防止 AI 反复修不好时无限循环（编译失败→排错→再编译→再失败…）。用户主动发起编译时重置。
    @Volatile private var autoRecompileDone = false

    private var isModelReady = false

    // [v12.11] 当前已加载模型的文件名（models 目录内）；切换判定用
    private var currentLoadedModelFile: String? = null
    private var systemPromptSet = false
    // [v8.0 B2] system prompt 是否已在 native KV 里真正 decode。
    // 加载阶段只记录待用文本（systemPromptSet=true / applied=false），
    // 首次发送时再合并到 KV，省掉加载阶段 10~30 秒的 prefill。
    private var systemPromptApplied = false
    // 当前 native 里生效的 System Prompt（v4.2：按用户意图动态切换）
    private var activeSystemPrompt: String? = null
    // [v12.18.8] system prompt 后台预热状态与代次令牌。
    // 真机实测（12-04 日志）：黄金模板并入 system 后首次 prefill ~2000 token，
    // 在 2.4GB 模型 + 1.4GB swap 的设备上把整个进程冻了 38 秒，用户一碰就 ANR。
    // 对策：装载完成后立即后台预热，发送时等待预热完成——重活挪出用户等待路径。
    // opGen：任何注入 system 的动作先自增，预热结束时校验令牌，避免与切模式竞态互踩。
    @Volatile private var systemPromptPrewarming = false
    @Volatile private var systemPromptOpGen = 0
    // 上一次对话的意图：「继续」这类模糊追问要沿用（保持代码上下文）
    private var lastIntent: IntentRouter.Intent? = null
    private val messages = mutableListOf<Message>()
    private val lastAssistantMsg = StringBuilder()
    /** 业务真源变化时统一推送快照给 Compose（一次性全量发布，不逐 token） */
    private fun publishUi() { vm.publishMessages(messages) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // [诊断版] 尽早安装 native + Java 崩溃捕获，并在有上次崩溃日志时弹出
        CrashReporter.install(this)
        enableEdgeToEdge()
        CrashReporter.showIfPresent(this)
        onBackPressedDispatcher.addCallback { /* 忽略返回，避免误退出 */ }

        // [v15.0.33] 恢复 Termux 首次确认状态：确认过就锁定就绪，不再弹冗长向导
        termuxCheckSkipped = prefs.getBoolean(TermuxSetupWizard.PREF_WIZARD_DONE, false)
        if (termuxCheckSkipped) vm.syncTermuxEnvReady(true)
        // 恢复上次选择的开发模式（只影响提示词，模型未加载时下次加载即生效）
        vm.syncDevMode(DevMode.fromName(prefs.getString(KEY_DEV_MODE, null)))
        // [v12.35.0] 恢复云端配置并推给 UI；云端就绪时即使没有本地模型也允许输入
        cloudConfig = cloudStore.load()
        vm.syncCloudConfig(cloudConfig)
        syncAllUiFromState()
        if (cloudConfig.isReady) {
            // 云端就绪：无需等本地 .gguf 加载，直接开放输入并显示云端胶囊
            vm.syncInputEnabled(true)
            vm.syncModelInfo(
                "☁️ ${cloudConfig.model}",
                "云端 · ${cloudConfig.provider?.name} · ${cloudConfig.model}（联网生成）",
                ModelStatus.READY, true
            )
        }

        // [v12.17] 主题初始化：记录当前系统深浅色。声明 configChanges 后深浅色切换
        // 不再重建 Activity，改由 onConfigurationChanged 显式推送，模型保持在内存里不重载。
        vm.syncThemeDark(isSystemDark())
        // [v14.5.0] Termux 联动编译：状态统一回推 VM，UI 只读 StateFlow
        // [v15.0] 编译失败 → 自愈闭环：自动把报错送进排错模式让 AI 修复
        termuxBuild = TermuxBuildController(
            activity = this,
            scope = lifecycleScope,
            onState = { state -> vm.syncTermuxState(state) },
            onBuildFailed = { log -> onCompileFailedForAutoDebug(log) }
        )
        // [v13.4] 状态栏图标颜色跟随主题：浅色主题黑图标、深色主题白图标
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            .isAppearanceLightStatusBars = !isSystemDark()
        setContent {
            val dark by vm.themeDark.collectAsState()
            com.minillama.ui.AppTheme(dark = dark) {
                // [v13.0] Perplexity 形态：四 tab 外壳包裹原聊天页（编程内核完整保留）
                com.minillama.ui.AppShell(vm = vm, actions = buildActions())
            }
        }

        // [v13.0] 异步加载资料库线程（IO），推给 UI 镜像
        lifecycleScope.launch(Dispatchers.IO) {
            threads = threadStore.load(this@MainActivity)
            withContext(Dispatchers.Main) { vm.syncThreads(threads) }
        }

        lifecycleScope.launch(Dispatchers.Default) {
            engine = AiChat.getInferenceEngine(applicationContext)
            // [v12.35.0] 云端模式：不加载本地 .gguf（省内存、避免覆盖云端胶囊）；
            // 待用户关闭云端后，再由设置里的加载入口按需装载。
            withContext(Dispatchers.Main) {
                if (!cloudConfig.isReady) restoreLastModel()
            }
        }
        // [v15.0.26] 后台静默重扫授权文件夹，把历史累积的失效索引/旧副本清掉
        resyncModelIndexOnStart()
    }

    /** Compose 所有按钮动作的集中出口 —— 业务逻辑仍走本类既有方法 */
    private fun buildActions() = com.minillama.ui.ChatActions(
        // [v12.21.0] 输入框单源于 vm.inputText：submitText 写入 VM 后由 handleUserInput
        // 读取并清空，这里不能再提前清（会抹掉用户文字），切模式预填也靠这条链路生效
        onSend = { text -> submitText(text) },
        onStop = { cancelGeneration() },
        onPickModel = { getContent.launch(arrayOf("*/*")) },
        onToggleModel = { if (isModelReady) unloadModel() else getContent.launch(arrayOf("*/*")) },
        // [v14.0] 退出模型：云端模式关云端开关（保留 Key），本地模式卸载 .gguf；
        // 不再复用 onToggleModel（其 !isModelReady 分支会误打开文件选择器）
        onExitModel = { exitCurrentModel() },
        // [v14.0] 已填 Key 的服务商数（设置抽屉「已接入 N 个」）
        onQueryConnectedCount = { tokenKeys.all().values.count { it.isNotBlank() } },
        onClear = { clearChat() },
        onNextStep = { if (isModelReady) startNextStep() },
        // [v12.25.0] 点击 Kotlin/Web/闲聊只切模式。向导已移除，新建需求在发送时自动弹命名框。
        onSelectMode = { mode -> switchMode(mode) },
        onToggleSearch = { vm.syncSearchOn(it) },
        onCycleGpu = { cycleGpu() },
        onSetGpu = { n -> setGpuLayers(n) },
        onSave = { showSaveCodeDialog() },
        onSaveExport = { exportProjectZip() },
        onSaveItem = { idx -> pendingSaveBlocks.getOrNull(idx)?.let {
            pendingSaveCode = it.code
            createDocument.launch(CodeBlockParser.suggestFileName(it.language))
        } },
        onCopyAll = {
            val all = messages.forMode(vm.devMode.value).filter { !it.isUser && !it.isError }
                .flatMap { CodeBlockParser.parse(it.content) }
            copyToClipboard(all.joinToString("\n\n") { it.code })
        },
        onPreviewHtml = { previewLastHtml() },
        onBuildApk = { buildAndInstallApk() },  // [v15.0.21] Web 套壳打包：保持不变
        // [v15.0.21] Kotlin 打包改走 Termux 联动编译，去除端侧简易打包
        onBuildKotlinApk = { buildKotlinViaTermux() },
        // [v14.8] 闲聊模式左下角「对话工具」：复制 / 导出 TXT / 分享，文本由 ChatTranscript 统一构建
        onCopyChat = { copyChatTranscript() },
        onExportChatTxt = { exportChatTranscript() },
        onShareChat = { shareChatTranscript() },
        onQueryModelCacheMb = { queryModelCacheMb() },
        onCleanModelCache = { cleanModelCacheManually() },
        // ============ [v14.5.0] Termux 联动编译 ============
        // [v15.0] 防呆向导：环境未就绪先弹向导（一键复制 allow-external-apps 命令 + 图文），
        // 就绪后才放行编译面板。每次进入都重读一次标志文件（Termux 后台可能刚写好）。
        onOpenTermuxBuild = {
            val ready = refreshTermuxEnvReady()
            if (ready) vm.setTermuxOpen(true) else vm.setTermuxWizardOpen(true)
        },
        onTermuxWizardCopy = { copyTermuxSetupCommand() },
        onTermuxWizardCheck = { checkTermuxEnvFromWizard() },
        onTermuxSkipCheck = { skipTermuxCheck() },
        onTermuxResetWizard = { resetTermuxWizard() },
        onTermuxAutoConfig = { withTermuxPermission { termuxBuild.autoConfig() } },
        onTermuxGrantOverlay = { grantTermuxOverlay() },
        onTermuxSetupStorage = { withTermuxPermission { termuxBuild.requestStoragePermission() } },
        onTermuxRefreshEnv = { refreshTermuxEnvReady() },
        onToggleReloadAfterCompile = { on ->
            prefs.edit().putBoolean(KEY_RELOAD_AFTER_COMPILE, on).apply()
            vm.syncReloadAfterCompile(on)
            Toast.makeText(this, if (on) "编译完成后将自动重载模型" else "编译完成后将提示手动重载", Toast.LENGTH_SHORT).show()
        },
        onTermuxInitEnv = { withTermuxPermission { termuxBuild.initEnvironment() } },
        onTermuxBuild = { withTermuxPermission { startTermuxBuild() } },
        onTermuxInstall = { termuxBuild.install() },
        // [v14.6] 导出完整现代工程 ZIP：取当前 Kotlin 代码 → 生成工程 → SAF 保存
        onTermuxExportZip = { exportModernProjectZip() },
        // [v14.7] 分享编译出的 APK
        onTermuxShareApk = { termuxBuild.share() },
        // [v15.0.29] 回传失败保底：打开 APK 公共文件夹
        onTermuxOpenApkFolder = { termuxBuild.openApkFolder() },
        onOpenTermuxApp = {
            if (!TermuxManager.openTermux(this)) {
                Toast.makeText(this, "未检测到 Termux，请先到 F-Droid 安装", Toast.LENGTH_LONG).show()
            }
        },
        onNameConfirm = { appName, tags -> confirmNameAndSend(appName, tags) },
        // [v12.26.0] 贴码直接打包
        onOpenPasteBuild = { vm.setPasteBuildOpen(true) },
        onPasteBuild = { code, kind, appName -> buildFromPastedCode(code, kind, appName) },
        // [v13.7] 源码 ZIP 上传打包
        onBuildFromZip = { uri, appName -> buildFromSourceZip(uri, appName) },
        // [v12.27.0] 排错子模式 + 代码块「应用到原代码 / 直接打包」
        onToggleDebug = { toggleDebugMode() },
        onApplyCode = { code, lang -> applyCodeToOriginal(code, lang) },
        onBuildCode = { code, lang -> buildCodeBlockApk(code, lang) },
        onDebugDraft = { draft, code, lang -> debugFromDraft(draft, code, lang) },
        onSelectModel = { switchToModelFile(it) },
        onQueryModels = { availableModels() },
        // [v12.17] 授权文件夹 + 建库
        onAuthorizeFolder = { authorizeModelFolder() },
        onQueryIndexedCount = { readModelIndex().size },
        // [v12.35.0] 云端大模型：保存配置 + 测试连接
        onSaveCloudConfig = { cfg -> saveCloudConfig(cfg) },
        onTestCloudConfig = { cfg -> testCloudConfig(cfg) },
        // ============ [v13.0] Perplexity 形态 ============
        onAskQuestion = { text ->
            vm.setInputText(text)
            vm.setAppTab(com.minillama.AppTab.SEARCH)
            vm.requestInputFocus()   // [v13.3] 填充后聚焦输入框，用户确认/修改后再发送
        },
        onNewThread = { newThread() },
        onOpenThread = { id -> openThread(id) },
        onDeleteThread = { id -> deleteThread(id) },
        onToggleStar = { id -> toggleThreadStar(id) },
        // [v13.2] 输入框 + 菜单
        onAttachImage = {
            Toast.makeText(
                this,
                "当前本地模型仅支持文本输入；视觉模型版本将开放图片上传",
                Toast.LENGTH_SHORT
            ).show()
        },
        onOpenLibrary = { vm.setAppTab(com.minillama.AppTab.LIBRARY) },
        // ============ [v13.5.0] Token 管家 ============
        onQuerySavedKey = { pid -> tokenKeys.get(pid) },
        onQueryBalances = { withContext(Dispatchers.IO) { BalanceQuerier.queryAll(tokenKeys.all()) } }
    )

    // ============ [v13.0] Perplexity 资料库线程管理 ============

    /**
     * [v13.0] 把本轮联网搜索命中挂到助手消息上（Answer Card 引用来源）。
     * 搜索发生在生成早期、assistantIndex 已知；后续所有 .copy() 都会保留 sources 字段。
     * 切主线程改集合，与其余消息写入一致。
     */
    private fun attachSources(index: Int, hits: List<SearchHelper.SearchResult>) {
        if (hits.isEmpty()) return
        withContextMain {
            if (index in messages.indices) {
                messages[index] = messages[index].copy(sources = hits.toSourceRefs())
                publishUi()
            }
        }
    }

    /** 生成/发送后把当前对话快照存进资料库（节流：由调用点控制时机） */
    private fun persistCurrentThread() {
        if (messages.isEmpty()) return
        val snapshot = messages.toList()
        val id = currentThreadId.ifBlank { UUID.randomUUID().toString().also { currentThreadId = it } }
        // [v15.0.22] 首次保存生成 id 后同步给 UI，历史抽屉里「当前」高亮才准确
        vm.syncCurrentThreadId(id)
        val firstUser = snapshot.firstOrNull { it.isUser }?.content ?: ""
        val title = threads.firstOrNull { it.id == id }?.title
            ?: ChatThread.titleFrom(firstUser)
        val thread = ChatThread(
            id = id, title = title, mode = vm.devMode.value,
            messages = snapshot, updatedAt = System.currentTimeMillis(),
            starred = threads.firstOrNull { it.id == id }?.starred ?: false,
            collection = threads.firstOrNull { it.id == id }?.collection ?: ""
        )
        threads = threadStore.upsert(threads, thread)
        lifecycleScope.launch(Dispatchers.IO) {
            threadStore.save(this@MainActivity, threads)
            withContext(Dispatchers.Main) { vm.syncThreads(ThreadStore.sorted(threads)) }
        }
    }

    /** 新建对话：清空当前页 + 生成新线程 id（资料库旧线程保留）
     *  [v15.0.22] 新建前先把当前对话落盘一次，确保「新增后原对话保留」——
     *  即便用户在上一条生成刚结束、或还没轮到自动保存时就点新建，也不会丢。 */
    private fun newThread() {
        cancelGeneration()
        // [v15.0.22] 先保存当前对话快照（内部对空消息是 no-op）
        persistCurrentThread()
        messages.clear()
        appliedKotlin = null
        appliedHtml = null
        lastDraftCode = null
        currentThreadId = UUID.randomUUID().toString()
        vm.syncCurrentThreadId(currentThreadId)
        vm.setInputText("")
        vm.syncDevMode(DevMode.KOTLIN)
        prefs.edit().putString(KEY_DEV_MODE, DevMode.KOTLIN.name).apply()
        publishUi()
        vm.setAppTab(com.minillama.AppTab.SEARCH)
        withContextMain { vm.syncInputHint("输入编程需求…") }
    }

    /** 打开历史线程：恢复消息到当前页 */
    private fun openThread(id: String) {
        val thread = threads.firstOrNull { it.id == id } ?: return
        cancelGeneration()
        messages.clear()
        messages.addAll(thread.messages.map { it.copy() })
        currentThreadId = thread.id
        vm.syncCurrentThreadId(thread.id)
        vm.syncDevMode(thread.mode)
        publishUi()
        vm.setAppTab(com.minillama.AppTab.SEARCH)
        withContextMain { vm.syncInputHint("输入编程需求…") }
    }

    private fun deleteThread(id: String) {
        threads = threads.filterNot { it.id == id }
        lifecycleScope.launch(Dispatchers.IO) {
            threadStore.save(this@MainActivity, threads)
            withContext(Dispatchers.Main) { vm.syncThreads(ThreadStore.sorted(threads)) }
        }
        if (currentThreadId == id) currentThreadId = ""
    }

    private fun toggleThreadStar(id: String) {
        val idx = threads.indexOfFirst { it.id == id }
        if (idx < 0) return
        threads = threads.toMutableList().also { it[idx] = it[idx].copy(starred = !it[idx].starred) }
        lifecycleScope.launch(Dispatchers.IO) {
            threadStore.save(this@MainActivity, threads)
            withContext(Dispatchers.Main) { vm.syncThreads(ThreadStore.sorted(threads)) }
        }
    }

    // ========== [v12.35.0] 云端大模型配置 ==========

    /**
     * [v14.0] 退出模型（设置抽屉红色按钮）：
     * - 云端模式：仅关闭 enabled 开关（Key/配置保留），落盘并推 UI → 回到"未加载"；
     * - 本地模式：卸载 .gguf 释放内存。
     * 修复旧实现复用 onToggleModel 时云端模式 isModelReady=false 误打开文件选择器的问题。
     */
    private fun exitCurrentModel() {
        if (cloudConfig.enabled) {
            saveCloudConfig(cloudConfig.copy(enabled = false))
            Toast.makeText(this, "已退出云端模型，API Key 已保留", Toast.LENGTH_SHORT).show()
        } else if (isModelReady || systemPromptSet) {
            unloadModel()
        } else {
            Toast.makeText(this, R.string.no_model_to_unload, Toast.LENGTH_SHORT).show()
        }
    }

    /** 保存云端配置：落盘 + 推 UI。启用云端时释放本地模型省内存；关闭时恢复本地就绪提示。 */
    private fun saveCloudConfig(cfg: CloudConfig) {
        cloudStore.save(cfg)
        // [v13.5.0] Key 同时存入 Token 管家多平台库（本机混淆持久化，不上传）：
        // 供额度轮换直接取用其它平台密钥，切换服务商时也从此预填
        if (cfg.trimmedKey.isNotBlank()) tokenKeys.put(cfg.providerId, cfg.trimmedKey)
        cloudConfig = cloudStore.load()
        vm.syncCloudConfig(cloudConfig)
        CrashReporter.crumb(
            this,
            "KT_CLOUD_CONFIG_SAVED enabled=${cloudConfig.enabled} provider=${cloudConfig.providerId} model=${cloudConfig.model}"
        )
        if (cloudConfig.isReady) {
            // 云端就绪：输入可用（无需本地 .gguf），模型胶囊显示云端标识
            withContextMain { vm.syncInputEnabled(true) }
            vm.syncModelInfo(
                "☁️ ${cloudConfig.model}",
                "云端 · ${cloudConfig.provider?.name} · ${cloudConfig.model}（联网生成）",
                ModelStatus.READY, true
            )
        } else {
            vm.syncModelInfo(
                "未加载", "加载 .gguf 模型后即可离线生成", ModelStatus.IDLE, false
            )
            // 有本地模型则恢复输入；否则关掉（走原有本地门槛）
            vm.syncInputEnabled(isModelReady)
        }
    }

    /** 测试云端连接：发一条极短请求，成功返回 ✓，失败返回友好文案。IO 协程调用。 */
    private suspend fun testCloudConfig(cfg: CloudConfig): String {
        if (!cfg.isReady) {
            return if (cfg.keyOptional) "✗ 请填写接口地址并指定模型名"
            else "✗ 请先填 API Key 并选定模型"
        }
        val provider = cfg.provider ?: return "✗ 服务商配置无效"
        return withContext(Dispatchers.IO) {
            try {
                val sb = StringBuilder()
                CloudApiClient.streamChat(
                    endpoint = cfg.effectiveEndpoint,
                    apiKey = cfg.trimmedKey,
                    model = cfg.model.trim(),
                    systemPrompt = "你是连接测试助手。",
                    userPrompt = "只回复两个字：正常",
                    maxTokens = 16,
                    temperature = 0.1f,
                    extraHeaders = provider.extraHeaders
                ).collect { sb.append(it) }
                val out = sb.toString().trim()
                if (out.isBlank()) "✗ 连接成功但没有返回内容，请检查模型名是否正确"
                else "✓ 连接成功：${out.take(40)}"
            } catch (e: CloudApiClient.CloudApiException) {
                "✗ ${e.message}"
            } catch (e: Exception) {
                "✗ 连接失败：${e.message ?: e.javaClass.simpleName}（请检查网络与地址）"
            }
        }
    }

    /** 轻量主线程切换（避免到处写 lifecycleScope.launch） */
    private inline fun withContextMain(crossinline block: () -> Unit) {
        lifecycleScope.launch(Dispatchers.Main) { block() }
    }

    /** [v11.2] 统计 filesDir/models 里所有本地模型副本占用（MB） */
    private fun queryModelCacheMb(): Long = try {
        ensureModelsDirectory().listFiles()?.filter { it.isFile }?.sumOf { it.length() }?.div(1024L * 1024L) ?: 0L
    } catch (_: Exception) { 0L }

    /**
     * [v11.2] 加载新模型后，只保留当前这一份副本，删除目录里其余历史模型。
     * 这是 34GB 膨胀的根治点：过去每换一次模型就复制一份、从不删旧的。
     */
    private fun pruneOldModelCopies(keepName: String) {
        // [v12.24] 单模型：只保留当前这一份副本，其余历史模型全部删除。
        try {
            ensureModelsDirectory().listFiles()?.forEach { f ->
                if (f.isFile && f.name != keepName &&
                    f.name.endsWith(".gguf", ignoreCase = true)) {
                    val mb = f.length() / (1024L * 1024L)
                    if (f.delete()) {
                        CrashReporter.crumb(this, "KT_PRUNE_OLD_MODEL ${f.name} ${mb}MB")
                        Log.i(TAG, "pruneOldModelCopies: 删除旧副本 ${f.name} (${mb}MB)")
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "pruneOldModelCopies failed", e)
        }
    }

    /** [v11.2] 手动清理全部本地模型副本：先卸载，再删文件，最后清 prefs（下次需重新选模型） */
    private fun cleanModelCacheManually() {
        // [v12.24] 单模型：弹一次二次确认，展示模型副本 + 端侧打包产物占用后整体清理。
        lifecycleScope.launch(Dispatchers.IO) {
            val files = ensureModelsDirectory().listFiles()?.filter { it.isFile } ?: emptyList()
            val apkDir = File(cacheDir, "apkbuild")
            val apkMb = (apkDir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L)
                .div(1024L * 1024L)
            val extDir = getExternalFilesDir(null)
            val extApkMb = (extDir?.listFiles()?.filter { it.isFile && it.name.endsWith(".apk") }
                ?.sumOf { it.length() } ?: 0L).div(1024L * 1024L)

            withContext(Dispatchers.Main) {
                val totalModelMb = files.sumOf { it.length() } / 1024L / 1024L
                val totalGb = String.format("%.1f", totalModelMb / 1024f)
                val msg = buildString {
                    append("⚠ 这将删除约 $totalGb GB（$totalModelMb MB）的模型文件，是否继续？\n\n")
                    append("模型副本：${files.size} 个")
                    append("\n端侧打包产物：${apkMb + extApkMb} MB")
                    append("\n\n清理后需重新选择模型；聊天与编程共用同一个模型。")
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("清理模型缓存 · 二次确认")
                    .setMessage(msg)
                    .setPositiveButton("全部清理") { _, _ -> doCleanModels(files) }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
    }

    /**
     * [v12.12] 端侧打包产物只保留最新一份：
     * cacheDir/apkbuild 与外部 files 目录各保留 keepOut/keepExt，其余删除。
     */
    private fun cleanupApkBuildCache(keepOut: File, keepExt: File) {
        try {
            File(cacheDir, "apkbuild").listFiles()?.forEach { f ->
                if (f.isFile && f != keepOut && f.name.endsWith(".apk")) f.delete()
            }
            getExternalFilesDir(null)?.listFiles()?.forEach { f ->
                if (f.isFile && f != keepExt && f.name.endsWith(".apk")) f.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "cleanupApkBuildCache failed", e)
        }
    }

    /** [v12.24] 单模型：清理全部本地模型副本并清 prefs。 */
    private fun doCleanModels(files: List<File>) {
        lifecycleScope.launch(Dispatchers.IO) {
            if (files.isEmpty()) {
                withContext(Dispatchers.Main) { Toast.makeText(this@MainActivity, "本地没有模型副本", Toast.LENGTH_SHORT).show() }
                return@launch
            }
            // 若当前模型已加载，先卸载释放 native 层的 mmap 句柄，否则删除可能失败
            withContext(Dispatchers.Main) { if (isModelReady) unloadModel(silent = true) }
            val freedMb = files.sumOf { it.length() } / 1024L / 1024L
            files.forEach { it.delete() }
            prefs.edit().remove(KEY_MODEL_URI).remove(KEY_MODEL_NAME).apply()
            currentLoadedModelFile = null
            vm.setLoadedModelFile(null)
            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, "已释放 $freedMb MB", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** [v11.0] 在 App 内预览最后生成的 HTML（注入 iappyx 兼容桥接） */
    private fun previewLastHtml() {
        // [v12.27.0] 应用过排错修正版就预览修正版（与打包取码源保持一致）
        val html = appliedHtml?.takeIf { it.isNotBlank() } ?: messages.forMode(vm.devMode.value).filter { !it.isUser && !it.isError }
            .flatMap { CodeBlockParser.parse(it.content) }
            .filter { b ->
                val lang = b.language.lowercase(Locale.ROOT)
                lang == "html" || b.code.contains("<!DOCTYPE", ignoreCase = true) || b.code.contains("<html", ignoreCase = true)
            }
            .lastOrNull()?.code?.trim()
        if (html.isNullOrEmpty()) {
            Toast.makeText(this, "还没有可预览的 HTML，请先在 Web 模式生成", Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(Intent(this, HtmlPreviewActivity::class.java).apply {
            putExtra(HtmlPreviewActivity.EXTRA_HTML, html)
        })
    }

    /**
     * [v11.9] 端侧一键出包：把最后一段 HTML 组装成签名 APK，并拉起系统安装器。
     * 全程在手机完成，无需 PC / Java / Termux。
     */
    private fun buildAndInstallApk(pastedHtml: String? = null) {
        // [v12.26.0] pastedHtml 非空 → 贴码直接打包（不经对话）；否则按原逻辑取对话里最后一段 HTML
        // [v12.27.0] 中间插一层「应用到原代码」的修正版：排错后不必再手动复制
        // [v14.2] 左下角「另存为→打包为APK」与右上角代码块按钮统一取码：
        // 旧逻辑只认成对围栏，云端输出被截断/漏写结束围栏时解析为空 → 误报「还没有可打包的 HTML」。
        // 改用与「另存为源码」同一套容错提取（不依赖围栏），失败再退回旧围栏解析。
        val webScoped = messages.forMode(vm.devMode.value).filter { !it.isUser && !it.isError }
        // [v15.0.29] 排错后直接打包：对话里最新一段 HTML 优先于 appliedHtml。
        // 旧逻辑 appliedHtml 优先级最高，而排错产生的新代码只在对话消息里、appliedHtml 还是上一版，
        // 导致「排错后必须先点一次应用到原代码才能打包」。现在先从对话提取最新稿，取不到才回退 appliedHtml。
        // [v15.0.31] 左下角无参打包：先精确取对话里最后一个 HTML 代码块正文。
        // 旧逻辑把所有 AI 消息拼起来再按首尾标签截取，排错说明/折叠提示/截断旧稿都会
        // 混进结果，HtmlPayload.extract 于是报「内容里找不到 <!DOCTYPE」。新逻辑与
        // 右上角代码块按钮取同一份源码；精确提取失败才回退旧的拼接提取，保持兼容。
        val scopedTexts = webScoped.map { it.content }
        val latestHtmlFromChat = HtmlPayload.latestHtmlBlock(scopedTexts)
            ?: try {
                Html2ApkExporter.extractHtml(scopedTexts)
            } catch (_: IllegalArgumentException) {
                webScoped.flatMap { CodeBlockParser.parse(it.content) }
                    .filter { b ->
                        val lang = b.language.lowercase(Locale.ROOT)
                        lang == "html" || b.code.contains("<!DOCTYPE", ignoreCase = true) || b.code.contains("<html", ignoreCase = true)
                    }
                    .lastOrNull()?.code?.trim()
            }
        val html = if (!pastedHtml.isNullOrBlank()) pastedHtml.trim()
        else latestHtmlFromChat?.takeIf { it.isNotBlank() }
            ?: appliedHtml?.takeIf { it.isNotBlank() }
        if (html.isNullOrEmpty()) {
            Toast.makeText(this, "还没有可打包的 HTML，请先在 Web 模式生成", Toast.LENGTH_SHORT).show()
            return
        }
        // [v15.0.27] 打包即应用：Web 打包不改动既有流程，只把本次 HTML 同步为当前工作源码
        autoApplyForBuild(html, isHtml = true)
        // [v13.1] 贴码输入规范化：剥离围栏/前后解释文字，提取完整 HTML 片段，提升套壳成功率
        val payload = try {
            HtmlPayload.extract(html)
        } catch (e: HtmlPayload.HtmlContractException) {
            Toast.makeText(this, e.message, Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, "正在本地极简打包 APK（几秒）…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val ts = java.text.SimpleDateFormat("MMdd_HHmmss", Locale.getDefault()).format(java.util.Date())
                // [v12.17.1] 用向导软件名做文件名 + 唯一包名，避免同包名覆盖
                val webBase = currentAppName.replace(Regex("""[^\w\u4e00-\u9fa5-]"""), "_")
                    .take(24).ifBlank { "GeneratedApp" }
                val outFile = File(cacheDir, "apkbuild/${webBase}_$ts.apk")
                val result = OnDeviceApkBuilder.build(
                    this@MainActivity, payload, outFile, currentPackageName, currentAppName
                )

                // 复制一份到 Download，方便用户之后找到/分享
                val dl = File(getExternalFilesDir(null), "${webBase}_$ts.apk")
                try { outFile.copyTo(dl, overwrite = true) } catch (_: Exception) {}

                // [v12.12] 产物只保留最新一份，防止多次打包累积撑爆存储
                cleanupApkBuildCache(keepOut = outFile, keepExt = dl)
                withContext(Dispatchers.Main) { installApk(outFile) }
            } catch (e: Exception) {
                Log.w(TAG, "端侧打包 APK 失败，转 Termux 备用路线", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        "本地极简打包失败（${e.message?.take(60)}），已转 Termux 备份编译：极简 WebView 工程（无 npm）",
                        Toast.LENGTH_LONG
                    ).show()
                    // [v14.7] 备用路线：生成极简 WebView 工程 → Termux 编译 → 面板里安装/分享
                    vm.setTermuxOpen(true)
                    // [v15.0.2] 先确保 RUN_COMMAND 权限，再发编译命令
                    withTermuxPermission {
                        termuxBuild.buildWebView(payload, currentAppName.ifBlank { "Generated App" }, currentPackageName)
                    }
                }
            }
        }
    }

    /**
     * [v12.13 / 端侧真编译·测试版] Kotlin 模式：把 AI 生成的 Kotlin 源码在端侧真编译成 APK。
     * 工具链：kotlin-compiler-embeddable 2.1.0（D8 化 51MB，assets/compiler/kotlinc/）
     * + kfascade 门面 + D8 + apksig，全在手机，不依赖外部 App。
     * ⚠️ 真机注意：kotlinc 需要 1~2GB 内存（Manifest 已开 largeHeap）；首次解压
     * 51MB dex + dexopt 较慢；建议先「退出模型」释放内存再编译。
     * 出问题请用 logcat 标签 OnDeviceKotlinCompiler 反馈。
     */
    /**
     * [v14.6] 端侧快路径编不了（代码用了 androidx / R / Compose 等现代标准）时的出口：
     * 导出**完整现代 Android 工程** ZIP（plugins {} + 全量 androidx 依赖 + viewBinding + 资源桩）。
     *
     * 不再是"降级"也不是失败——生成侧已解封，这就是正解工程；保存后用 AIDE / Android Studio /
     * Termux 都能编译。想直接在手机出 APK，推荐走 Termux 联动面板的「一键编译 APK」。
     */
    private fun exportKotlinAsSourceZip(code: String, reason: String) {
        Toast.makeText(
            this,
            "$reason\n→ 已导出完整现代 Android 工程 ZIP（androidx / viewBinding / 资源桩齐全），不是失败。",
            Toast.LENGTH_LONG
        ).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val (bytes, fileName) = TermuxProjectBuilder.exportZip(
                    code,
                    currentAppName.ifBlank { "GeneratedApp" }
                )
                pendingZipBytes = bytes
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        "工程已打包，选择保存位置后用 AIDE / 电脑 / Termux 编译成 APK",
                        Toast.LENGTH_LONG
                    ).show()
                    createZipDocument.launch(fileName)
                }
            } catch (e: Exception) {
                Log.w(TAG, "导出完整工程 ZIP 失败", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "导出源码失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * [v14.3.0] 端侧编译自愈：让云端把不可编译的代码重写成「只用 android.*、单文件、纯代码 UI」的版本。
     *
     * 为什么必须在打包这一刻做：端侧 kotlinc 的 classpath 只有 android-stub.jar，没有 androidx、
     * 没有 aapt2 资源表——这不是提示词能百分百约束住的（qwen 等云端模型仍会写 AppCompatActivity、
     * Compose、R.layout）。与其给用户一句「打不了，请重新生成」，不如自动改写一次再编译。
     *
     * 只跑一轮（[kotlinAutoRepairTried]）：云端成本可控，也避免「改坏了→再改」的死循环。
     */
    private fun autoRepairKotlinForDevice(code: String, reason: String, compileError: String? = null) {
        val cfg = cloudConfig
        if (!cfg.isReady) {
            exportKotlinAsSourceZip(code, reason)
            return
        }
        Toast.makeText(
            this,
            "端侧无法直接编译：$reason\n正在用云端自动重写成可编译版本（约 10~30 秒）…",
            Toast.LENGTH_LONG
        ).show()
        CrashReporter.crumb(this, "KT_AUTO_REPAIR reason=${reason.take(40)}")
        lifecycleScope.launch(Dispatchers.IO) {
            val userPrompt = buildString {
                append("下面这份 Kotlin 无法在手机端侧编译：").append(reason).append("\n")
                if (!compileError.isNullOrBlank()) {
                    append("【必须先修好的编译报错】\n").append(compileError.take(600)).append("\n")
                }
                append(
                    """
【硬性要求】在修复上述问题的同时，改写后的代码必须依然不包含任何 androidx 依赖：
不得出现 androidx.*、AppCompatActivity、Fragment、RecyclerView、ViewBinding、Compose，
也不得新增任何 R 资源引用。只要引入一个 androidx 符号，这次改写就判定为失败。

请把它改写成功能等价、且能在「只有 android.jar、没有 androidx、没有 aapt2 资源表」的环境编译的版本：
1. 单文件，第一行 package com.example.webapp，主类 class MainActivity : Activity()，onCreate 里 setContentView(view)
2. 只用 android.* / java.* / kotlin 标准库；删除一切 androidx import 与用法
   （AppCompatActivity→Activity、RecyclerView→ListView、FloatingActionButton→Button、
    MaterialButton→Button、ViewCompat/WindowCompat→用标准 API 或直接省略）
3. 禁止出现 R.*：颜色/尺寸/文案写成字面量，布局全部用代码创建，不 inflate XML；
   禁止 ViewBinding，控件引用直接持有变量（或 findViewById(自己 View.generateViewId() 的 id)）
4. 保留原有全部功能与界面结构，不要占位、不要"此处省略"
5. 只输出一个 ```kotlin 代码块，代码块外不写解释

【原代码】
```kotlin
""".trimIndent()
                )
                append(code.take(14000))
                append("\n```")
            }
            val sb = StringBuilder()
            var failMsg: String? = null
            try {
                CloudApiClient.streamChat(
                    endpoint = cfg.effectiveEndpoint,
                    apiKey = cfg.trimmedKey,
                    model = cfg.model.trim(),
                    systemPrompt = cloudSystemPromptFor(DevMode.KOTLIN),
                    userPrompt = userPrompt,
                    maxTokens = 4096,
                    temperature = 0.2f,
                    extraHeaders = cfg.provider?.extraHeaders ?: emptyMap()
                ).collect { sb.append(it) }
            } catch (e: Exception) {
                failMsg = e.message
            }
            val raw = ThinkStripper.strip(sb.toString())
            var repaired = CodeBlockParser.parse(raw)
                .firstOrNull { it.language.lowercase(Locale.ROOT) in setOf("kotlin", "kt") }?.code
                ?: if (raw.isNotBlank()) KotlinCompileCompat.stripFence(raw) else ""
            if (repaired.isBlank()) {
                withContext(Dispatchers.Main) {
                    if (failMsg != null) {
                        Toast.makeText(this@MainActivity, "云端自动重写失败：$failMsg", Toast.LENGTH_LONG).show()
                    }
                    exportKotlinAsSourceZip(code, reason)
                }
                return@launch
            }
            // 包名归一到契约值（后续再按软件名替换成唯一包名）
            repaired = repaired.replace(
                Regex("""(?m)^\s*package\s+[\w.]+[^\n]*$"""),
                "package com.example.webapp"
            )
            if (!repaired.contains("package com.example.webapp")) {
                repaired = "package com.example.webapp\n\n$repaired"
            }
            val check = KotlinCompileCompat.sanitize(repaired)
            withContext(Dispatchers.Main) {
                if (check.blocker == null) {
                    appliedKotlin = check.code
                    CrashReporter.crumb(this@MainActivity, "KT_AUTO_REPAIR_OK len=${check.code.length}")
                    Toast.makeText(this@MainActivity, "已自动重写为端侧可编译版本，继续编译…", Toast.LENGTH_SHORT).show()
                    buildKotlinApkOnDevice(pastedCode = check.code)
                } else {
                    exportKotlinAsSourceZip(check.code, check.blocker)
                }
            }
        }
    }

    /**
     * [v15.0] 编译报错自愈闭环（优先级二-3）。
     *
     * Termux 编译失败 / 端侧编译抛异常时，不再让用户自己复制日志：
     *   ① BuildErrorParser 从日志里抽最后 50 行里的报错行；
     *   ② 拼成「我编译时遇到了以下错误：{日志}。请检查我刚才生成的代码并给出修复方案。」
     *   ③ 走现有排错模式（DebugPrompt.build：背景代码 + 错误描述）自动发起请求；
     *   ④ 生成完成后由 [autoApplyDebugResult] 标志驱动，把修好的代码自动应用到编辑器。
     *
     * 需要云端或本地模型至少一种就绪，否则无法发起 AI 请求，只给提示。
     */
    private fun onCompileFailedForAutoDebug(log: String) {
        if (log.isBlank()) return
        val mode = vm.devMode.value
        if (mode == DevMode.CHAT) return
        // [v15.0.12] 防死循环：若本次失败发生在「自动重编译」之后，说明 AI 修复没能解决，
        // 不再自动进入下一轮排错，交给用户手动处理（否则会无限修复→编译→失败）。
        if (autoRecompileDone) {
            withContextMain {
                Toast.makeText(
                    this,
                    "AI 修复后重新编译仍失败，已停止自动重试，避免死循环。请点「求助排错」手动排查。",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }
        val aiReady = cloudConfig.isReady || isModelReady
        if (!aiReady) {
            Toast.makeText(this, "编译失败，且没有可用的 AI（云端/本地模型）来自动排错。请先在设置里接入其一。", Toast.LENGTH_LONG).show()
            return
        }
        val errorPrompt = BuildErrorParser.autoDebugPrompt(log)
        val code = currentWorkingCode(mode)
        val debugPrompt = com.minillama.DebugPrompt.build(mode, code, errorPrompt)
        autoApplyDebugResult = true
        vm.setDebugOn(true)
        CrashReporter.crumb(this, "AUTO_DEBUG_BEGIN mode=$mode errLen=${errorPrompt.length} codeLen=${code?.length ?: 0}")
        withContextMain {
            Toast.makeText(this, "编译失败，已自动带着报错进入排错模式，AI 正在修复代码…", Toast.LENGTH_LONG).show()
        }
        sendPrompt(debugPrompt, "🔧 编译报错自动排错\n${BuildErrorParser.errorLines(log).take(300)}")
    }

    /** [v15.0] 生成完成后若本轮是自动排错，把结果里的代码块应用到编辑器（覆盖 appliedXxx） */
    private fun applyAutoDebugResultIfNeeded(content: String) {
        if (!autoApplyDebugResult) return
        autoApplyDebugResult = false
        // [v15.0.13] 异常隔离：这是生成完成后的「后处理」，它的任何异常都绝不能冒泡到
        // 云端/本地生成的 catch，否则会把整条 AI 回复替换成「生成出错」、代码气泡消失。
        // 用 runCatching 包住，失败只记日志、保留代码消息。
        runCatching { applyAutoDebugResultInner(content) }
            .onFailure { Log.w(TAG, "自动应用修复代码失败（不影响已生成代码）: ${it.message}") }
    }

    private fun applyAutoDebugResultInner(content: String) {
        val mode = vm.devMode.value
        // [v15.0.19] 宽松解析：AI 修复输出被 token 预算截断、结束围栏没写出来时，
        // 严格 parse 会返回空导致「未识别到代码块」死提示。parseLenient 先严格后宽松，
        // 能识别这种落单围栏的半截稿，让自愈闭环继续走下去。
        val blocks = CodeBlockParser.parseLenient(content)
        val picked = if (mode == DevMode.WEB)
            blocks.lastOrNull { isHtmlBlock(it.language, it.code) }
        else
            blocks.lastOrNull { isKotlinBlock(it.language, it.code) }
        if (picked != null && picked.code.isNotBlank()) {
            applyCodeToOriginal(picked.code, picked.language)
            // [v15.0.19] 截断检测：修复稿没有闭合围栏（半截）时如实告知，避免用户以为代码是完整的。
            // 半截代码仍会被应用并尝试重编——编译会再次失败并触发下一轮排错（受 autoRecompileDone 限一次）。
            val truncated = CodeBlockParser.parse(content).isEmpty()
            withContextMain {
                Toast.makeText(
                    this,
                    if (truncated)
                        "⚠️ AI 修复代码输出被截断（未写完），已尽量应用。将自动重编，若仍失败请让 AI 精简后重试。"
                    else
                        "✅ 修复代码已应用，正在自动重新编译…",
                    Toast.LENGTH_LONG
                ).show()
            }
            CrashReporter.crumb(this, "AUTO_DEBUG_APPLIED mode=$mode len=${picked.code.length} truncated=$truncated")
            // [v15.0.12] 自动重新编译：仅 Termux 编译通道 + Kotlin/非 CHAT 模式。
            // Web 模式走的是另一条端侧套壳链路，不在这里自动重编。
            if (mode == DevMode.KOTLIN) {
                autoRecompileDone = true
                withContextMain { startTermuxBuild(fromAutoRetry = true) }
            }
        } else {
            withContextMain {
                Toast.makeText(this, "AI 已给出修复方案，但未识别到代码块，请手动复制应用", Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * [v14.5.0] Termux 编译取码：与端侧打包同一优先级（应用过的修正版 > Kotlin 页所有代码块）。
     * 与端侧不同，这里**不做** androidx 过滤——Termux 有完整 SDK，AndroidX/Compose 都能编。
     */
    private fun collectKotlinForBuild(): String? {
        val blocks = appliedKotlin?.takeIf { it.isNotBlank() && vm.devMode.value == DevMode.KOTLIN }?.let { listOf(it) }
            ?: messages.forMode(DevMode.KOTLIN).filter { !it.isUser && !it.isError }
                .flatMap { CodeBlockParser.parse(it.content) }
                .filter { b ->
                    b.language.lowercase(Locale.ROOT) in setOf("kotlin", "kt") ||
                        (b.code.contains("class MainActivity") && b.code.contains("import android"))
                }
                .map { it.code.trim() }
                .filter { it.isNotBlank() }
        if (blocks.isEmpty()) return null
        return KotlinSourceMerger.merge(blocks)
    }

    /**
     * [v14.6] 导出完整现代 Android 工程 ZIP：含所有代码 / XML / 依赖配置，
     * 保存后用 AIDE / Android Studio / Termux 都能编译。不依赖 Termux 是否安装。
     */
    private fun exportModernProjectZip() {
        val code = collectKotlinForBuild()
        if (code.isNullOrBlank()) {
            Toast.makeText(this, "还没有 Kotlin 代码，请先在 Kotlin 模式生成", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val (bytes, fileName) = termuxBuild.exportProjectZip(code, currentAppName.ifBlank { "GeneratedApp" })
                pendingZipBytes = bytes
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        "完整工程已打包（含代码 / XML / Gradle 配置），选择保存位置即可用 AIDE / 电脑编译",
                        Toast.LENGTH_LONG
                    ).show()
                    createZipDocument.launch(fileName)
                }
            } catch (e: Exception) {
                Log.w(TAG, "导出完整工程 ZIP 失败", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "导出工程失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // ============ [v15.0] Termux 首次防呆向导 ============

    /**
     * [v15.0.33] 探测通过或跳过后置位，并持久化到 SharedPreferences。
     * 首次确认后 App 重启也不再弹冗长的配置向导，直接进编译面板。
     * 之后的重读不得再把就绪状态打回 false。
     */
    private var termuxCheckSkipped: Boolean = false

    /** 重读环境就绪标志并推给 VM，返回当前是否就绪 */
    private fun refreshTermuxEnvReady(): Boolean {
        if (termuxCheckSkipped) {
            vm.syncTermuxEnvReady(true)
            return true
        }
        val dir = getExternalFilesDir(null) ?: filesDir
        val ready = TermuxSetupWizard.isEnvironmentReady(dir) || TermuxSetupWizard.isProbeOk(dir)
        vm.syncTermuxEnvReady(ready)
        return ready
    }

    /** 向导「一键复制」：把 allow-external-apps 命令放进剪贴板 */
    private fun copyTermuxSetupCommand() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Termux 配置命令", TermuxSetupWizard.copyCommand(packageName)))
        Toast.makeText(this, "已复制，打开 Termux 长按粘贴运行", Toast.LENGTH_SHORT).show()
    }

    /**
     * 向导「我已配置，检测并继续」：[v15.0.1] 改用 Intent 状态探测。
     * 不再读 Termux 私有配置文件/依赖 setup 脚本末尾的标志——改为主动发一条 RUN_COMMAND
     * 让 Termux 写探测文件，App 轮询到即证明外部调用权限已打开。若旧标志已存在也直接放行。
     */
    private fun checkTermuxEnvFromWizard() {
        // 旧标志若已写好（例如完整跑过 setup），直接放行，省去探测等待
        val dir = getExternalFilesDir(null) ?: filesDir
        if (TermuxSetupWizard.isEnvironmentReady(dir) || TermuxSetupWizard.isProbeOk(dir)) {
            unlockTermuxWizard()
            return
        }
        // [v15.0.2] 先确保拿到 RUN_COMMAND 权限，再发探测命令
        withTermuxPermission {
            Toast.makeText(this, "正在向 Termux 发送权限探测（约 2 秒）…", Toast.LENGTH_SHORT).show()
            termuxBuild.probePermission { ok ->
                if (ok) {
                    unlockTermuxWizard()
                } else {
                    Toast.makeText(
                        this,
                        "探测失败：Termux 未执行。请确认已在 Termux 执行 allow-external-apps 配置且已授权存储权限，然后重试；或点「跳过检测」强制解锁后直接编译。",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    /** [v15.0.1] 探测通过后统一解锁：同步 VM 的就绪标志、关向导、开编译面板 */
    private fun unlockTermuxWizard() {
        markTermuxWizardDone()
        Toast.makeText(this, "✅ Termux 已就绪，以后可直接编译，无需再次配置。", Toast.LENGTH_SHORT).show()
    }

    /** [v15.0.1] 暴力跳过：用户确认已手动配置好，直接解锁；后续编译失败再弹窗报错 */
    private fun skipTermuxCheck() {
        markTermuxWizardDone()
        Toast.makeText(this, "已跳过检测，以后可直接编译。若随后编译失败，面板会显示具体报错。", Toast.LENGTH_LONG).show()
    }

    /**
     * [v15.0.33] 首次确认统一收口：内存置位 + 落盘持久化 + 同步 VM + 关向导开面板。
     * 落盘后 App 重启不再弹向导；需要重配时用 [resetTermuxWizard] 清标志。
     */
    private fun markTermuxWizardDone() {
        termuxCheckSkipped = true
        prefs.edit().putBoolean(TermuxSetupWizard.PREF_WIZARD_DONE, true).apply()
        vm.syncTermuxEnvReady(true)
        vm.setTermuxWizardOpen(false)
        vm.setTermuxOpen(true)
    }

    /** [v15.0.33] 重新配置入口：清掉持久化标志，下次进入编译重新弹精简向导 */
    private fun resetTermuxWizard() {
        termuxCheckSkipped = false
        prefs.edit().putBoolean(TermuxSetupWizard.PREF_WIZARD_DONE, false).apply()
        vm.syncTermuxEnvReady(false)
        vm.setTermuxOpen(false)
        vm.setTermuxWizardOpen(true)
        Toast.makeText(this, "已重置 Termux 配置状态，请按向导重新确认。", Toast.LENGTH_SHORT).show()
    }

    /**
     * [v15.0.4] 一键跳转「显示在其他应用上层」授权页。
     * Android 10+ Termux 从后台启动终端会话（响应 RUN_COMMAND 编译指令）必须开此权限，
     * 否则 Termux 弹 "requires Display over other apps permission"。权限属于 Termux，App 无法代授。
     */
    private fun grantTermuxOverlay() {
        val ok = TermuxManager.openOverlaySettings(this)
        Toast.makeText(
            this,
            if (ok) "请在打开的页面找到 Termux，打开「显示在其他应用上层」开关后回来继续"
            else "无法打开设置页，请手动到 设置 → 应用 → Termux → 显示在其他应用上层 开启",
            Toast.LENGTH_LONG
        ).show()
    }

    /** [v14.5.0] 设置抽屉 → Termux 面板 → 一键编译
     *  [v15.0.12] fromAutoRetry=false 表示用户主动发起，重置自动重编译计数。
     *  [v15.0.21] codeOverride：代码块/另存为入口传来的指定源码；为空时回落到收集全部 Kotlin 块。 */
    private fun startTermuxBuild(fromAutoRetry: Boolean = false, codeOverride: String? = null) {
        if (!fromAutoRetry) autoRecompileDone = false
        val code = codeOverride?.trim()?.takeIf { it.isNotBlank() } ?: collectKotlinForBuild()
        if (code.isNullOrBlank()) {
            Toast.makeText(this, "还没有 Kotlin 代码，请先在 Kotlin 模式生成", Toast.LENGTH_SHORT).show()
            return
        }
        // [v15.0.27] 点击打包 → 自动应用到源代码：把本次源码设为当前工作源码，
        // 后续排错/预览/再打包都以它为准，无需先手动点「应用到原代码」。
        autoApplyForBuild(code, isHtml = false)
        termuxBuild.build(code, currentAppName.ifBlank { "Generated App" })
    }

    /**
     * [v15.0.27] 打包 APK 时静默把这份源码设为「当前工作源码」（appliedKotlin / appliedHtml）。
     * 与代码块「应用到原代码」按钮等效，但不弹 toast（打包链自身有提示），
     * 保证打包、排错、预览、下一轮生成引用的都是同一份代码。
     */
    private fun autoApplyForBuild(code: String, isHtml: Boolean) {
        val trimmed = code.trim()
        if (trimmed.isBlank()) return
        if (isHtml) appliedHtml = trimmed else appliedKotlin = trimmed
        CrashReporter.crumb(this, "KT_AUTO_APPLY_FOR_BUILD html=$isHtml len=${trimmed.length}")
    }

    /**
     * [v15.0.21] Kotlin 打包统一走 Termux 联动编译（取代原端侧简易打包 buildKotlinApkOnDevice）。
     * 先申请 RUN_COMMAND 权限，再进入 Termux 编译链；codeOverride 非空时只编这一块代码。
     * 注意：Web 模式的「套壳打包 APK」仍走 buildAndInstallApk，本函数只服务 Kotlin。
     */
    private fun buildKotlinViaTermux(codeOverride: String? = null) {
        withTermuxPermission {
            startTermuxBuild(codeOverride = codeOverride)
        }
    }

    private fun buildKotlinApkOnDevice(pastedCode: String? = null) {
        // [v14.3.0] 用户主动发起的新一轮打包：允许一次自动重写；带 pastedCode 的重入（自动重写
        // 完成后回打）不再复位，避免无限循环。
        if (pastedCode == null) kotlinAutoRepairTried = false
        // [v14.3.0] 闲聊页没有打包目标。旧实现会拿上一次 Kotlin 会话残留的 appliedKotlin 去打包，
        // 导出一个跟当前对话毫不相干的 ZIP —— 用户看到的就是「我只是闲聊，怎么突然要打包」。
        if (pastedCode == null && vm.devMode.value == DevMode.CHAT) {
            Toast.makeText(
                this,
                "闲聊模式不打包。要出 APK 请切到 Kotlin/Web 模式生成；聊天里的代码块下方有「打包 APK」按钮",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        // [v12.26.0] pastedCode 非空 → 贴码直接打包（不经对话，单块即完整源码）；
        // 否则按原逻辑收集对话里全部 Kotlin 块。两条来源都走 KotlinSourceMerger 合并/规范化。
        val kotlinBlocks = if (!pastedCode.isNullOrBlank()) listOf(pastedCode.trim())
        else appliedKotlin?.takeIf { it.isNotBlank() && vm.devMode.value == DevMode.KOTLIN }?.let { listOf(it) }
            ?: messages.forMode(vm.devMode.value).filter { !it.isUser && !it.isError }
            .flatMap { CodeBlockParser.parse(it.content) }
            .filter { b ->
                b.language.lowercase(Locale.ROOT) in setOf("kotlin", "kt") ||
                    (b.code.contains("package com.example.webapp") && b.code.contains("class MainActivity"))
            }
            .map { it.code.trim() }
            .filter { it.isNotBlank() }
        if (kotlinBlocks.isEmpty()) {
            Toast.makeText(this, "还没有 Kotlin 代码，请先在 Kotlin 模式生成", Toast.LENGTH_SHORT).show()
            return
        }
        var fixedCode = KotlinSourceMerger.merge(kotlinBlocks)
        // [v14.3.0] 机械兼容层：AppCompatActivity/ComponentActivity/androidx.annotation 先就地等价改写，
        // 改完能编就直接编（省一次云端往返）。剩下的硬障碍（Compose / R 资源 / 缺主类）交给
        // autoRepairKotlinForDevice 用云端重写一次，再不行才降级源码 ZIP。
        val compat = KotlinCompileCompat.sanitize(fixedCode)
        if (compat.fixes.isNotEmpty()) {
            Log.i(TAG, "[apk] 机械兼容改写: ${compat.fixes.joinToString()}")
        }
        fixedCode = compat.code
        if (compat.blocker != null) {
            if (cloudConfig.isReady && !kotlinAutoRepairTried) {
                kotlinAutoRepairTried = true
                autoRepairKotlinForDevice(fixedCode, compat.blocker)
            } else {
                exportKotlinAsSourceZip(fixedCode, compat.blocker)
            }
            return
        }
        // [v12.21.1] 缺 package 行 → 机械补上（与审查器 applyMechanicalFixes 同源策略）。
        // 真机实证：小模型偶尔漏写这一行，旧逻辑直接拦截"无法端侧编译"，其实纯增量可修。
        if (!fixedCode.contains("package com.example.webapp")) {
            fixedCode = "package com.example.webapp\n\n" + fixedCode.trimStart()
            Log.i(TAG, "[apk] 合并稿缺 package 行，已自动补上")
        }
        // [v12.25.2] 修正 SYSTEM_UI_FLAG_* 常量归属：小模型高频写成
        // `WindowManager.LayoutParams.SYSTEM_UI_FLAG_FULLSCREEN`，但该常量实际定义在
        // android.view.View 上，kotlinc 报 unresolved reference 编译失败（12-05 真机
        // 记事本稿实证，错误行还被 PROBE 探测日志淹没，只看到 "PROBE missing java.beans"）。
        // 机械替换为 `View.SYSTEM_UI_FLAG_*`，语义等价、零风险。
        val reWrongFlag = Regex("""\bWindowManager\.LayoutParams\.(SYSTEM_UI_FLAG_\w+)""")
        if (reWrongFlag.containsMatchIn(fixedCode)) {
            fixedCode = reWrongFlag.replace(fixedCode) { "View.${it.groupValues[1]}" }
            Log.i(TAG, "[apk] 修正 WindowManager.LayoutParams.SYSTEM_UI_FLAG_* → View.*")
        }
        // [v12.13.1] 自动补缺失的常用 import：小模型常漏 import（截图 65927 用了
        // View.generateViewId() 却没 import android.view.View），端侧编译零容错必失败。
        // 只补「代码确实用到且无对应 import」的最常见项，不做激进改写。
        if (!fixedCode.contains(Regex("""\bimport\s+android\.view\.View\b""")) &&
            Regex("""\bView\.\w""").containsMatchIn(fixedCode)
        ) {
            val pkg = Regex("""(?m)^package\s+[\w.]+[^\n]*$""").find(fixedCode)
            if (pkg != null) {
                val insertAt = pkg.range.last + 1
                fixedCode = fixedCode.substring(0, insertAt) +
                    "\n\nimport android.view.View" +
                    fixedCode.substring(insertAt)
            }
        }
        // [v12.17.1] 按向导软件名替换源码 package，使编译出的 dex 类名与唯一包名一致。
        // 必须在上面的契约快检（要求 com.example.webapp）之后、编译之前做。
        // [v12.18.2·L3] 正则容忍行尾注释/分号：旧版只匹配精确的 "package com.example.webapp" 行，
        // 模型行尾带注释就替换失败 → dex 包名与 manifest patch 不一致，装不上。
        val targetPkg = currentPackageName
        if (targetPkg != "com.example.webapp") {
            fixedCode = fixedCode.replace(
                Regex("""(?m)^(\s*)package\s+com\.example\.webapp\b[^\n]*$"""),
                "$1package $targetPkg"
            )
        }
        // 文件名用软件名（清洗成合法文件名），同一软件多次打包仍带时间戳区分
        val fileBase = currentAppName.replace(Regex("""[^\w\u4e00-\u9fa5-]"""), "_")
            .take(24).ifBlank { "KotlinApp" }
        Toast.makeText(this, "正在端侧编译 Kotlin → APK（首次解压编译器约需 1~2 分钟）…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            // [v15.0] 内存闸门：低于 800MB 直接拒编；否则挂起本地模型释放 1.5GB+ 再编
            val ticket = suspendModelForCompile()
            if (ticket == null) return@launch
            try {
                val sources = mapOf("MainActivity.kt" to fixedCode)
                val compiled = OnDeviceKotlinCompiler.compile(this@MainActivity, sources)
                Log.i(TAG, "端侧 Kotlin 编译日志: ${compiled.log.take(400)}")

                val ts = java.text.SimpleDateFormat("MMdd_HHmmss", Locale.getDefault()).format(java.util.Date())
                val outFile = File(cacheDir, "apkbuild/${fileBase}_$ts.apk")
                // [v12.18.0] 传唯一包名 + 应用名（manifest/arsc 由 BinaryResPatcher 安全 patch）
                val result = OnDeviceApkBuilder.buildFromDex(
                    this@MainActivity, compiled.dexBytes, outFile, targetPkg, currentAppName
                )

                // 存一份到外部目录方便查找
                val dl = File(getExternalFilesDir(null), "${fileBase}_$ts.apk")
                try { outFile.copyTo(dl, overwrite = true) } catch (_: Exception) {}

                // [v12.12] 产物只保留最新一份，防止多次打包累积撑爆存储
                cleanupApkBuildCache(keepOut = outFile, keepExt = dl)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "端侧编译成功（${result.sizeBytes / 1024}KB），正在安装…", Toast.LENGTH_SHORT).show()
                    installApk(outFile)
                }
            } catch (e: Exception) {
                Log.e(TAG, "端侧 Kotlin 真编译 APK 失败", e)
                val err = (e.message ?: "").take(600)
                withContext(Dispatchers.Main) {
                    // [v14.3.0] 真编译报错（unresolved reference / 语法错）也走一次云端自愈：
                    // 契约检查只能拦「已知的」androidx/R，编译器才知道剩下的坑。
                    // 只处理代码类错误；缺 dex/内存不足这类环境错误照旧提示，不浪费云端调用。
                    val looksLikeCodeError = err.contains("error:", ignoreCase = true) ||
                        err.contains("unresolved", ignoreCase = true) ||
                        err.contains("未解析")
                    if (looksLikeCodeError && !kotlinAutoRepairTried && cloudConfig.isReady) {
                        kotlinAutoRepairTried = true
                        autoRepairKotlinForDevice(fixedCode, "kotlinc 编译报错", err)
                    } else {
                        Toast.makeText(
                            this@MainActivity,
                            "端侧编译失败：$err\n（测试版，真机兼容性请用 logcat 标签 OnDeviceKotlinCompiler 反馈）",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } finally {
                // [v15.0] 编译结束（成功或失败）后恢复模型：按预设自动重载或提示
                restoreModelAfterCompile(ticket)
            }
        }
    }

    /**
     * [v13.1] Java 源码端侧真编译 → APK。
     * 工具链复用 Kotlin 模式那套：KFascade 门面 → K2JVMCompiler（原生混合编译 .java）
     * → D8 → apksig。classpath 链接 android-stub.jar（等价于 android.jar）。零新增资产。
     *
     * 限制：端侧绕开 aapt2，无法 inflate activity_main.xml；代码须用纯代码创建 UI。
     * JavaSourceGuard 会拦截 R.layout 引用并给出明确提示，避免打出一个安装即闪退的包。
     */
    private fun buildJavaApkOnDevice(pastedCode: String) {
        // [v15.0.27] 打包即应用：Java 与 Kotlin 同属一个工程，同步为当前工作源码
        autoApplyForBuild(pastedCode, isHtml = false)
        var fixedCode: String
        try {
            fixedCode = JavaSourceGuard.prepare(pastedCode)
        } catch (e: JavaSourceGuard.JavaContractException) {
            Toast.makeText(this, e.message, Toast.LENGTH_LONG).show()
            return
        }
        // 源码 package → 唯一包名（与 dex 类名、manifest patch 一致）
        // [v13.1] Java 的 package 语句需保留结尾分号
        val targetPkg = currentPackageName
        if (targetPkg != "com.example.webapp") {
            fixedCode = fixedCode.replace(
                Regex("""(?m)^(\s*)package\s+com\.example\.webapp\b[^\n]*$"""),
                "$1package $targetPkg;"
            )
        }
        val fileBase = currentAppName.replace(Regex("""[^\w\u4e00-\u9fa5-]"""), "_")
            .take(24).ifBlank { "JavaApp" }
        Toast.makeText(this, "正在端侧编译 Java → APK（首次解压编译器约需 1~2 分钟）…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                // [v13.1] 加一个空 .kt 占位：确保 K2 编译器进入「有源文件」的编译流程，
                // 从而连带把同目录的 .java 作为 Java source roots 一起编译（纯 .java 目录
                // 在部分 kotlinc 版本会被判为无源而跳过）。占位类不进 menu、不影响产物。
                val sources = mapOf(
                    "MainActivity.java" to fixedCode,
                    "__JavaBridge.kt" to "package com.example.webapp\n"
                )
                val compiled = OnDeviceKotlinCompiler.compile(this@MainActivity, sources)
                Log.i(TAG, "端侧 Java 编译日志: ${compiled.log.take(400)}")
                val ts = java.text.SimpleDateFormat("MMdd_HHmmss", Locale.getDefault()).format(java.util.Date())
                val outFile = File(cacheDir, "apkbuild/${fileBase}_$ts.apk")
                val result = OnDeviceApkBuilder.buildFromDex(
                    this@MainActivity, compiled.dexBytes, outFile, targetPkg, currentAppName
                )
                val dl = File(getExternalFilesDir(null), "${fileBase}_$ts.apk")
                try { outFile.copyTo(dl, overwrite = true) } catch (_: Exception) {}
                cleanupApkBuildCache(keepOut = outFile, keepExt = dl)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "Java 端侧编译成功（${result.sizeBytes / 1024}KB），正在安装…", Toast.LENGTH_SHORT).show()
                    installApk(outFile)
                }
            } catch (e: Exception) {
                Log.e(TAG, "端侧 Java 真编译 APK 失败", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        "Java 端侧编译失败：${e.message}\n（测试版，真机兼容性请用 logcat 标签 OnDeviceKotlinCompiler 反馈）",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    /**
     * [v12.26.0] 贴码直接打包入口：设置唯一包名/应用名后分派到两条既有编译链路。
     * Kotlin 源码可能自带任意 package 行，这里统一改写为 com.example.webapp，
     * 好让 buildKotlinApkOnDevice 里既有的「契约快检 + 包名替换 + 机械修复」原样接管。
     */
    private fun buildFromPastedCode(code: String, kind: String, appName: String) {
        val name = appName.trim().ifBlank { "Generated App" }
        currentAppName = name
        // 用代码文本作种子 → 同一软件名贴不同代码也得到不同包名，避免互相覆盖
        currentPackageName = com.minillama.uniquePackageName(name, code)
        if (kind == "java") {
            // [v13.1] Java 源码：K2JVMCompiler 混合编译 .java，复用同一套门面/D8/签名链
            buildJavaApkOnDevice(pastedCode = code)
        } else if (kind == "kotlin") {
            // 去掉可能的代码围栏（用户从网页/IDE 复制常带 ```kotlin ```）
            var src = code.trim()
            if (src.startsWith("```")) {
                // [v15.0.24] [清单22] 复用预编译围栏正则，剥离行为不变
                src = src.replaceFirst(RE_FENCE_HEAD, "").replaceFirst(RE_FENCE_TAIL, "")
            }
            // 任意 package 行 → com.example.webapp（契约快检与替换逻辑只认这个包名）
            src = src.replace(
                Regex("""(?m)^\s*package\s+[\w.]+[^\n]*$"""),
                "package com.example.webapp"
            )
            kotlinAutoRepairTried = false   // [v14.3.0] 新的显式打包请求，允许一次自动重写
            buildKotlinApkOnDevice(pastedCode = src)
        } else {
            var html = code.trim()
            if (html.startsWith("```")) {
                // [v15.0.24] [清单22] 复用预编译围栏正则，剥离行为不变
                html = html.replaceFirst(RE_FENCE_HEAD, "").replaceFirst(RE_FENCE_TAIL, "")
            }
            buildAndInstallApk(pastedHtml = html)
        }
    }

    /**
     * [v13.7] 源码 ZIP 上传打包：解包后按优先级取主源码文件（MainActivity.kt >
     * MainActivity.java > index.html > 首个源码），复用 buildFromPastedCode 既有编译链。
     * 支持 Kotlin / Java / HTML；ZIP 内其它辅助文件不参与端侧编译（限 60 个 / 单文件 2MB）。
     */
    private fun buildFromSourceZip(uri: Uri, appName: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val entries = linkedMapOf<String, String>()
                contentResolver.openInputStream(uri)?.use { input ->
                    java.util.zip.ZipInputStream(input).use { zip ->
                        var entry = zip.nextEntry
                        while (entry != null && entries.size < 60) {
                            if (!entry.isDirectory) {
                                val fileName = entry.name.substringAfterLast('/')
                                if (listOf("kt", "java", "html", "htm").any { fileName.endsWith(".$it", true) }) {
                                    val bytes = zip.readBytes()
                                    if (bytes.size <= 2_000_000) {
                                        entries[entry.name] = String(bytes, Charsets.UTF_8)
                                    }
                                }
                            }
                            zip.closeEntry()
                            entry = zip.nextEntry
                        }
                    }
                }
                if (entries.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, "ZIP 内没有 .kt / .java / .html 源码文件", Toast.LENGTH_LONG).show()
                    }
                    return@launch
                }
                val mainName = entries.keys.firstOrNull { it.endsWith("MainActivity.kt", true) }
                    ?: entries.keys.firstOrNull { it.endsWith("MainActivity.java", true) }
                    ?: entries.keys.firstOrNull { it.endsWith("index.html", true) }
                    ?: entries.keys.first()
                val code = entries[mainName].orEmpty()
                val kind = when {
                    mainName.endsWith(".kt", true) -> "kotlin"
                    mainName.endsWith(".java", true) -> "java"
                    else -> "html"
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        "已从 ZIP 读取 ${entries.size} 个源码文件，使用 ${mainName.substringAfterLast('/')} 打包",
                        Toast.LENGTH_LONG
                    ).show()
                    buildFromPastedCode(code, kind, appName)
                }
            } catch (e: Exception) {
                Log.e(TAG, "源码 ZIP 解包失败", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "ZIP 解包失败：${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * [v12.27.0] 代码块是不是 Kotlin：看语言标签，标签为空时按内容兜底。
     * 端侧打包只认 Kotlin，所以这里判错会把 HTML 塞进 kotlinc。
     */
    private fun isKotlinBlock(language: String, code: String): Boolean {
        val lang = language.lowercase(Locale.ROOT)
        if (lang in setOf("kotlin", "kt")) return true
        if (lang.isNotBlank() && lang !in setOf("code", "txt", "text")) return false
        return code.contains("fun ") && (code.contains("class ") || code.contains("import android"))
    }

    /** [v12.27.0] 代码块是不是 HTML：看语言标签，标签为空时按内容兜底 */
    private fun isHtmlBlock(language: String, code: String): Boolean {
        if (language.lowercase(Locale.ROOT) == "html") return true
        val head = code.take(400)
        return head.contains("<!DOCTYPE", ignoreCase = true) || head.contains("<html", ignoreCase = true)
    }

    /**
     * [v12.27.0] 取「当前界面上一次生成的代码」，作为排错模式的【背景代码】。
     *
     * 优先级：应用到原代码的修正版 → 历史消息里最后一个同语言代码块。
     * 只取助手消息且跳过错误气泡（拦截提示里没有可用代码）。
     */
    private fun currentWorkingCode(mode: DevMode): String? {
        if (mode == DevMode.KOTLIN) appliedKotlin?.takeIf { it.isNotBlank() }?.let { return it }
        if (mode == DevMode.WEB) appliedHtml?.takeIf { it.isNotBlank() }?.let { return it }
        val blocks = messages.forMode(mode).filter { !it.isUser && !it.isError }
            .flatMap { CodeBlockParser.parse(it.content) }
        val picked = if (mode == DevMode.WEB)
            blocks.lastOrNull { isHtmlBlock(it.language, it.code) }
        else
            blocks.lastOrNull { isKotlinBlock(it.language, it.code) }
        // [v12.29.0] 兜底：流式重写中界面上只有半截新稿（还没闭合围栏，解析不出块），
        // 这时用上一份完整稿（含审查未通过的草稿），别把半截代码当【背景代码】发出去。
        return picked?.code?.trim()?.takeIf { it.isNotBlank() }
            ?: lastDraftCode?.takeIf { it.isNotBlank() }
    }

    /**
     * [v12.27.0] 代码块上的「应用到原代码」：把排错后的整份文件设为当前工作代码。
     * 不删历史（用户随时能翻旧版对照），只把打包 / 预览 / 下一轮排错的取码源切到新版。
     */
    private fun applyCodeToOriginal(code: String, language: String) {
        val kotlin = isKotlinBlock(language, code)
        if (kotlin) appliedKotlin = code.trim() else appliedHtml = code.trim()
        // [v15.0.13] Toast 线程安全：本函数既被点击按钮（主线程）调用，
        // 也被云端自动排错（后台协程）调用。后台线程直接 show() 会抛
        // "Can't toast on a thread that has not called Looper.prepare()"，
        // 异常冒泡到云端生成的 catch，把整条 AI 回复替换成「云端生成出错」，代码随之消失。
        // 统一用主线程 Handler post，任何线程调用都安全。
        val msg = if (kotlin) "已应用到原代码，可直接「编译打包 APK」" else "已应用到原代码，可直接「套壳打包 APK」"
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
        CrashReporter.crumb(this, "KT_APPLY_CODE len=${code.length} kotlin=$kotlin")
    }

    /**
     * [v12.29.0] 审查未通过草稿上的「🐞 带着问题排错」。
     *
     * 用户真正想要的闭环是：审查发现问题 → 别把代码收走 → 让我拿着问题清单直接修。
     * 所以这里一次性做完三件事：
     * 1) 把草稿设为当前工作代码（排错时它就是【背景代码】，不必再让用户复制）；
     * 2) 把气泡顶部的审查问题清单填进输入框（省掉手抄）；
     * 3) 打开排错子模式，用户点发送即可。
     */
    private fun debugFromDraft(draftText: String, code: String, language: String) {
        if (vm.devMode.value == DevMode.CHAT) return
        if (code.isNotBlank()) {
            if (isKotlinBlock(language, code)) appliedKotlin = code.trim() else appliedHtml = code.trim()
        }
        val issues = draftText.substringBefore("```").trim()
            .ifBlank { "代码审查未通过，请修好上述问题并给出完整代码" }
        vm.setDebugOn(true)
        vm.setInputText(issues)
        Toast.makeText(this, "已进入排错模式，审查意见已填进输入框，点发送开始修复", Toast.LENGTH_LONG).show()
        CrashReporter.crumb(this, "KT_DEBUG_FROM_DRAFT codeLen=${code.length} issues=${issues.length}")
    }

    /**
     * [v12.27.0] 代码块上的「编译/套壳打包 APK」：直接拿这一块去打，不必先应用。
     *
     * 与贴码链路的区别：**沿用当前软件名与包名**，修好一版重新打包是「覆盖升级」，
     * 而不是又装出一个新 App（贴码是外部代码，才需要按代码文本重新派生唯一包名）。
     */
    private fun buildCodeBlockApk(code: String, language: String) {
        var src = code.trim()
        if (src.startsWith("```")) {
            // [v15.0.24] [清单22] 复用预编译围栏正则，剥离行为不变
            src = src.replaceFirst(RE_FENCE_HEAD, "").replaceFirst(RE_FENCE_TAIL, "")
        }
        if (isJavaBlock(language, code)) {
            // Java 代码块走独立的 K2 混合编译链，不属于「Kotlin 简易打包」，保持原样
            buildJavaApkOnDevice(pastedCode = src)
        } else if (isKotlinBlock(language, code)) {
            // [v15.0.21] Kotlin 代码块 → Termux 联动编译，直接以这一块为源码。
            // package 行交由 TermuxProjectBuilder.ensurePackage 统一归一化，无需再手动替换。
            buildKotlinViaTermux(codeOverride = src)
        } else {
            // [v15.0.21] Web/HTML 套壳打包：保持不变，这条链路非常好用
            buildAndInstallApk(pastedHtml = src)
        }
    }

    /** [v13.1] 代码块是不是 Java：看语言标签，标签为空时按内容兜底 */
    private fun isJavaBlock(language: String, code: String): Boolean {
        val lang = language.lowercase(Locale.ROOT)
        if (lang in setOf("java")) return true
        if (lang.isNotBlank() && lang !in setOf("code", "txt", "text")) return false
        return code.contains("public class MainActivity") && code.contains("import android")
    }

    /** 用 FileProvider 把 APK 以 content URI 交给系统安装器 */
    private fun installApk(apk: File) {
        try {
            val uri: Uri = androidx.core.content.FileProvider.getUriForFile(
                this, "$packageName.fileprovider", apk
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (intent.resolveActivity(packageManager) != null) {
                startActivity(intent)
            } else {
                Toast.makeText(this, "没有找到系统安装器，APK 已存到应用目录", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "无法拉起安装器：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /** 把本类业务状态一次性同步到 ViewModel UI 镜像 */
    private fun syncAllUiFromState() {
        // [v12.21.0] vm.devMode.value 已单源于 VM（onCreate 恢复时写入），此处不再重复同步
        // [v11.5] 所有模式默认联网（开关仍在设置抽屉，可手动关）
        vm.syncSearchOn(true)
        // [v12.16.1] 默认全部分步关闭；仅游戏/复杂交互输入时主动开启（见 handleUserInput）
        vm.syncStepOn(false)
        vm.syncGpuLayers(nGpuLayers)
        // [v15.0] 恢复「编译后自动重载模型」预设
        vm.syncReloadAfterCompile(prefs.getBoolean(KEY_RELOAD_AFTER_COMPILE, false))
        publishUi()
    }

    // ========== [v10.0] UI 状态同步助手（业务逻辑 → ViewModel 镜像） ==========

    /** 模型信息文本（加载进度/搜索提示）——主线程调用 */
    private fun setModelText(text: String) {
        lifecycleScope.launch(Dispatchers.Main) { vm.syncModelText(text) }
    }

    /** 分步条状态同步 */
    private fun syncStepBar() {
        val visible = vm.stepOn.value && vm.devMode.value == DevMode.KOTLIN
        vm.syncStepInfo(
            com.minillama.StepInfo(
                visible = visible,
                text = if (visible) getString(R.string.step_idle) else "",
                progress = if (visible) stepStage.toFloat() / stepTemplates.size else 0f,
                nextEnabled = false
            )
        )
    }

    private fun setStepText(text: String, nextEnabled: Boolean? = null) {
        val cur = vm.stepInfo.value
        vm.syncStepInfo(cur.copy(
            text = text,
            nextEnabled = nextEnabled ?: cur.nextEnabled,
            progress = stepStage.coerceAtLeast(0).toFloat() / stepTemplates.size
        ))
    }

    /** 发送入口：把 Compose 传来的文本灌入输入框业务变量，再走原逻辑 */
    private fun submitText(text: String) {
        vm.setInputText(text)
        handleUserInput()
    }

    private fun cycleGpu() {
        customGpuLayers = null   // [v13.3] 回到预设档位轮换
        gpuLayerIndex = (gpuLayerIndex + 1) % gpuLayerOptions.size
        vm.syncGpuLayers(nGpuLayers)
        // [v12.22.8] 高档位 GPU 在部分 Adreno 设备会计算溢出产生复读乱码（实测 20 层必现）。
        // 用户手动切到 >=16 层时明确提示，出现乱码可切回 0 层。
        if (nGpuLayers >= 16) {
            Toast.makeText(this,
                "已切到 $nGpuLayers 层 GPU：若回答出现复读乱码，请再点切回 0 层（纯 CPU 最稳）",
                Toast.LENGTH_LONG).show()
        }
        mainModelUri?.let {
            unloadModel(silent = true)
            handleSelectedModel(it)
        } ?: Toast.makeText(this, "请先加载模型，切换后自动生效", Toast.LENGTH_SHORT).show()
    }

    /**
     * [v13.3] 设置页 Slider 直接设定 GPU 层数（0-20 档位，onValueChangeFinished 防抖后调用）。
     * 与 cycleGpu 相同的重载链路：unloadModel → handleSelectedModel。
     */
    private fun setGpuLayers(n: Int) {
        val v = n.coerceIn(0, 20)   // [v13.4] 上限 20 层：与底层档位一致，防 Adreno 显存溢出乱码
        customGpuLayers = v
        vm.syncGpuLayers(v)
        if (v >= 16) {
            Toast.makeText(this,
                "GPU $v 层：若出现复读乱码，请调回 0 层（纯 CPU 最稳）",
                Toast.LENGTH_LONG).show()
        }
        mainModelUri?.let {
            unloadModel(silent = true)
            handleSelectedModel(it)
        } ?: Toast.makeText(this, "未加载模型，层数将在加载时生效", Toast.LENGTH_SHORT).show()
    }

    private fun setStepEnabled(checked: Boolean) {
        vm.syncStepOn(checked)
        if (!checked) {
            stepStage = 0
            stepTask = ""
            autoDecompose = false
        }
        syncStepBar()
    }

    private fun clearChat() {
        generationJob?.cancel()
        // [v12.31.0] 「清空对话」只清当前模式页，其它页的历史与代码保留
        messages.removeAll { it.mode == vm.devMode.value }
        lastAssistantMsg.clear()
        publishUi()
        // [v12.24.7] 清空对话时连自动分步开关一起复位，避免残留分步条闪烁
        setStepEnabled(false)
        // [v12.31.0] 只复位当前页的工作代码缓存，别把别的页「应用到原代码」的版本清掉
        vm.setDebugOn(false)
        when (vm.devMode.value) {
            DevMode.KOTLIN -> appliedKotlin = null
            DevMode.WEB -> appliedHtml = null
            DevMode.CHAT -> Unit
        }
        if (isModelReady) {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val sp = systemPromptFor(vm.devMode.value, vm.stepOn.value && vm.devMode.value == DevMode.KOTLIN)
                    systemPromptOpGen++   // [v12.18.8] 任何注入都会改变 native 前缀，取消在途预热提交
                    engine.resetConversation(sp)
                    activeSystemPrompt = sp
                    systemPromptApplied = true
                    Log.i(TAG, "KV cache 已清空，system prompt 已重新注入")
                } catch (e: Exception) {
                    Log.w(TAG, "清空底层会话失败", e)
                }
            }
        }
    }

    private val getContent = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        mainModelUri = uri
        // 申请「长期可读」权限：否则 App 重启后这个 URI 就失效了，
        // 只能再手动选一次文件（这正是「每次都要重新载入模型」的原因之一）。
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            Log.w(TAG, "takePersistableUriPermission 失败，将依赖本地副本兜底", e)
        }
        // [v12.17] 若这个单文件落在已授权目录里，顺手把它并入索引
        addUriToIndexIfUnderAuthorizedTree(uri)
        handleSelectedModel(uri)
    }

    // [v12.17] 授权模型文件夹：一次性拿到整个目录树的长期读权限，随后建库
    private val openModelTreeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@registerForActivityResult
            try {
                contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                prefs.edit().putString(KEY_MODEL_TREE_URI, uri.toString()).apply()
                buildModelIndexFromTree(uri)
            } catch (e: Exception) {
                Log.e(TAG, "授权文件夹失败", e)
                Toast.makeText(this, "授权文件夹失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }

    // ==================== [v12.17] 文件夹授权 + 一次性建库 ====================

    /** 读取持久化的模型索引（文件名 → documentUri + 大小） */
    private fun readModelIndex(): List<ModelIndexEntry> = try {
        val raw = prefs.getString(KEY_MODEL_INDEX_JSON, null) ?: return emptyList()
        val arr = org.json.JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val name = o.optString("name", "")
            val uri = o.optString("uri", "")
            if (name.isBlank() || uri.isBlank()) null
            else ModelIndexEntry(name, uri, o.optLong("size", 0L))
        }
    } catch (_: Exception) { emptyList() }

    /** 写回模型索引 */
    private fun writeModelIndex(list: List<ModelIndexEntry>) {
        val arr = org.json.JSONArray()
        list.sortedBy { it.name }.forEach { e ->
            arr.put(org.json.JSONObject().apply {
                put("name", e.name); put("uri", e.uri); put("size", e.size)
            })
        }
        prefs.edit().putString(KEY_MODEL_INDEX_JSON, arr.toString()).apply()
    }

    /**
     * 授权文件夹后一次性建库：递归扫描目录树内所有 .gguf，
     * 记录「文件名 → documentUri」，之后按文件名原地加载，不再逐次手动选文件。
     */
    private fun buildModelIndexFromTree(treeUri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, "正在扫描模型文件夹并建库…", Toast.LENGTH_SHORT).show()
            }
            val found = mutableListOf<ModelIndexEntry>()
            try {
                val rootId = DocumentsContract.getTreeDocumentId(treeUri)
                scanTreeForGguf(treeUri, rootId, found, depth = 0)
                // [v15.0.26] 以当前授权文件夹为准「全量替换」索引。
                // 旧版把旧索引和新扫描结果合并，换文件夹/删模型后旧 .gguf 条目一直残留，
                // 于是用户只扫描了一个文件夹，下拉里却累积出好几个早已不存在的模型。
                val latest = found.distinctBy { it.name }
                writeModelIndex(latest)
                pruneStaleLocalCopies(latest.map { it.name }.toSet())
                CrashReporter.crumb(this@MainActivity, "KT_MODEL_INDEX_BUILD count=${latest.size}")
                withContext(Dispatchers.Main) {
                    refreshModelDropdown()
                    Toast.makeText(
                        this@MainActivity,
                        "建库完成：索引到 ${found.size} 个 .gguf 模型，之后可直接从下拉选择",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (e: Exception) {
                Log.e(TAG, "扫描模型文件夹失败", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "扫描失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * [v15.0.26] 启动时静默重扫已授权文件夹，让老用户升级后也能清掉历史累积的索引条目：
     * 扫描成功才全量替换索引并清旧副本；授权失效/扫描为空时原样保留，绝不会误删模型。
     */
    private fun resyncModelIndexOnStart() {
        val treeStr = prefs.getString(KEY_MODEL_TREE_URI, null) ?: return
        val treeUri = try { Uri.parse(treeStr) } catch (_: Exception) { return }
        lifecycleScope.launch(Dispatchers.IO) {
            val found = mutableListOf<ModelIndexEntry>()
            try {
                val rootId = DocumentsContract.getTreeDocumentId(treeUri)
                scanTreeForGguf(treeUri, rootId, found, depth = 0)
                if (found.isEmpty()) return@launch
                val latest = found.distinctBy { it.name }
                writeModelIndex(latest)
                pruneStaleLocalCopies(latest.map { it.name }.toSet())
                withContext(Dispatchers.Main) { refreshModelDropdown() }
                Log.i(TAG, "启动重扫模型索引完成：${latest.size} 个")
            } catch (e: Exception) {
                Log.w(TAG, "启动重扫模型索引失败，保留原索引", e)
            }
        }
    }

    /**
     * [v15.0.26] 删除 filesDir/models 中已不在授权文件夹索引里的旧 .gguf 副本。
     * 当前正在用的、以及上次记住的模型一律保留，避免把正在加载的文件删掉。
     */
    private fun pruneStaleLocalCopies(validNames: Set<String>) {
        try {
            val keep = setOfNotNull(
                currentLoadedModelFile,
                prefs.getString(KEY_MODEL_NAME, null)
            )
            ensureModelsDirectory().listFiles()?.forEach { f ->
                if (!f.isFile || !f.name.endsWith(".gguf", true)) return@forEach
                val inIndex = validNames.any { it.equals(f.name, ignoreCase = true) }
                val shouldKeep = keep.any { it.equals(f.name, ignoreCase = true) }
                if (!inIndex && !shouldKeep) {
                    val mb = f.length() / (1024L * 1024L)
                    if (f.delete()) Log.i(TAG, "清理旧本地副本 ${f.name} ($mb MB)")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "清理旧本地副本失败", e)
        }
    }

    /** 递归遍历 SAF 目录树，收集 .gguf 文件的 documentUri */
    private fun scanTreeForGguf(
        treeUri: Uri, parentId: String, out: MutableList<ModelIndexEntry>, depth: Int
    ) {
        if (depth > 12) return  // 防止异常深的目录导致栈溢出
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val cursor = try {
            contentResolver.query(childrenUri, projection, null, null, null)
        } catch (e: Exception) {
            Log.w(TAG, "query children 失败 parent=$parentId", e); null
        } ?: return
        cursor.use { c ->
            while (c.moveToNext()) {
                val docId = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val size = if (c.isNull(2)) 0L else c.getLong(2)
                val mime = c.getString(3)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    scanTreeForGguf(treeUri, docId, out, depth + 1)
                } else if (name.endsWith(".gguf", ignoreCase = true)) {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    out.add(ModelIndexEntry(name, docUri.toString(), size))
                }
            }
        }
    }

    /** 单文件选择时：若它落在已授权目录树内，补进索引（便于下次直接按名加载） */
    private fun addUriToIndexIfUnderAuthorizedTree(uri: Uri) {
        val treeStr = prefs.getString(KEY_MODEL_TREE_URI, null) ?: return
        try {
            val name = uri.lastPathSegment?.substringAfterLast('/') ?: return
            if (!name.endsWith(".gguf", true)) return
            val idx = readModelIndex().toMutableList()
            if (idx.none { it.name.equals(name, ignoreCase = true) }) {
                idx.add(ModelIndexEntry(name, uri.toString(), 0L))
                writeModelIndex(idx)
            }
        } catch (_: Exception) {}
    }

    /** 按文件名从索引解析出可持久读取的 documentUri（找不到返回 null） */
    private fun uriForIndexedModel(name: String): Uri? =
        readModelIndex().firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?.uri?.let { try { Uri.parse(it) } catch (_: Exception) { null } }

    /** 供 UI 调用的入口：授权文件夹建库；已授权则重新扫描 */
    private fun authorizeModelFolder() {
        openModelTreeLauncher.launch(null)
    }

    /**
     * [v12.16.1 / v12.17] 底栏模型下拉清单 = 本地副本 ∪ 建库索引。
     * [v12.22.0] 修「第 4 个模型没识别」：老版遗留的 Q4_K_M 名称过滤删除——
     * 它是常见标准量化命名（如 Nanbeige4.1-3B-Q4_K_M.gguf），被静默排除等于丢模型。
     * 仅排除 mmproj-*.gguf 视觉投影器：它是主模型的附件而非对话模型，列出会误导用户点它。
     */
    private fun availableModels(): List<String> = try {
        val local = ensureModelsDirectory()
            .listFiles { f -> f.isFile && f.name.endsWith(".gguf", true) }
            ?.map { it.name } ?: emptyList()
        val indexed = readModelIndex().map { it.name }
        (local + indexed)
            .filterNot { it.startsWith("mmproj", ignoreCase = true) }
            .distinct()
            .sorted()
    } catch (_: Exception) { emptyList() }

    /** 建库后刷新底栏下拉（触发一次空消息重推，UI 会重新调用 onQueryModels） */
    private fun refreshModelDropdown() {
        vm.syncModelText(vm.modelInfo.value.detail)
    }

    /**
     * [v12.24] 底栏模型 chip 手动切换：卸载当前 → 装载目标（互斥，内存不叠加）。
     * 单模型方案：聊天与编程共用同一个模型，不再有槽位/意图自动切换。
     */
    private fun switchToModelFile(name: String) {
        if (name == currentLoadedModelFile) {
            Toast.makeText(this, "当前已在用该模型", Toast.LENGTH_SHORT).show()
            return
        }
        if (isGenerating) generationJob?.cancel()
        // [v12.22.8] 与 handleSelectedModel 共享装载序号：后发起的操作让先前的作废，
        // 配合 modelLoadMutex 保证任何时刻只有一个装载协程在跑，杜绝并发撞状态崩溃。
        val mySeq = modelLoadSeq.incrementAndGet()
        lifecycleScope.launch(Dispatchers.IO) {
            modelLoadMutex.withLock {
            if (mySeq != modelLoadSeq.get()) {
                Log.i(TAG, "[switch] 请求 #$mySeq 已被更新的装载请求取代，跳过")
                return@withLock
            }
            withContext(Dispatchers.Main) {
                setModelStatusDot("loading")
                val t = "正在切换模型：$name"
                setModelText(t); vm.syncInputHint(t)
            }
            // [v12.17] 本地副本缺失时，按建库索引找到 documentUri，原地读取并复制一次到本地。
            // 这样之后每次切换/重开都不再需要用户手动选文件（一次性建库的价值所在）。
            var targetFile = File(ensureModelsDirectory(), name)
            if (!targetFile.exists()) {
                val indexedUri = uriForIndexedModel(name)
                if (indexedUri == null) {
                    withContext(Dispatchers.Main) {
                        setModelStatusDot("idle")
                        Toast.makeText(this@MainActivity, "模型文件不存在：$name", Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }
                try {
                    val src = contentResolver.openInputStream(indexedUri)
                        ?: throw java.io.IOException("无法读取已授权模型：$name（授权可能已失效，请到设置重新授权文件夹）")
                    src.use { input ->
                        targetFile = ensureModelFile(name, input) { copiedMb ->
                            withContext(Dispatchers.Main) {
                                setModelText("正在从模型库载入：$name（$copiedMb MB）")
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "从索引载入模型失败：$name", e)
                    withContext(Dispatchers.Main) {
                        setModelStatusDot("idle")
                        Toast.makeText(this@MainActivity, "载入失败：${e.message}", Toast.LENGTH_LONG).show()
                    }
                    return@launch
                }
            }
            try { engine.cleanUp() } catch (_: Exception) {}
            isModelReady = false
            systemPromptSet = false
            systemPromptApplied = false
            try {
                val ticker = startLoadProgressTicker(name)
                engine.loadModel(targetFile.path, null, nGpuLayers, onStage = { stage -> })
                ticker.cancel()
                currentLoadedModelFile = name
                isModelReady = true
                vm.setLoadedModelFile(name)
                mainModelUri = Uri.fromFile(targetFile)
                CrashReporter.crumb(this@MainActivity, "KT_MANUAL_SWITCH model=$name")
                withContext(Dispatchers.Main) {
                    setModelStatusDot("ready")
                    // [v12.17.2] 修复：切换模型后顶部/底部胶囊必须同步显示新模型名。
                    // 旧代码只调 setModelText（仅更新 detail），label 一直是上次加载的旧值 →
                    // 下拉蓝点已切到新模型，但胶囊仍显示旧模型。这里一次性同步 label/detail/status/ready。
                    val newLabel = formatModelLabel(null, null, null, name)
                    vm.syncModelInfo(newLabel, name, com.minillama.ModelStatus.READY, true)
                    vm.syncInputHint(getString(
                        if (vm.devMode.value == DevMode.CHAT) R.string.hint_ready_chat else R.string.hint_ready
                    ))
                    vm.syncInputEnabled(true)
                    Toast.makeText(this@MainActivity, "已切换到 $name · $newLabel", Toast.LENGTH_SHORT).show()
                }
                // [v12.25.1] 关键修复：手动切模型后必须和「加载模型」一样后台预热 system prompt。
                // 原实现漏了这步 → 首次发送同步 prefill 2000-token system，4B 模型 + swap 上
                // 冻结进程约 20 秒（KT_PROCESS_FROZEN），用户点屏幕即 ANR（12-05 真机复现）。
                recordAndPrewarmSystemPrompt()
            } catch (e: Exception) {
                Log.e(TAG, "手动切换模型失败：$name", e)
                withContext(Dispatchers.Main) {
                    setModelStatusDot("idle")
                    setModelText("切换失败：${e.message ?: "未知错误"}")
                }
            }
            } // [v12.22.8] modelLoadMutex.withLock 结束
        }
    }

    /** 启动时自动装载上次用过的模型：URI 优先，权限失效则用 filesDir/models 里的本地副本。 */
    private fun restoreLastModel() {
        if (isModelReady) return
        val savedUri  = prefs.getString(KEY_MODEL_URI, null)
        val savedName = prefs.getString(KEY_MODEL_NAME, null)
        if (savedUri == null && savedName == null) return
        val local = savedName?.let { File(ensureModelsDirectory(), it) }?.takeIf { it.exists() }
        // [v12.17] 本地副本没了、且原 URI 权限可能失效时，用建库索引按文件名兜底恢复，
        // 避免「重开 App 又要手动选一次模型」。
        val indexedUri = if (local == null && savedName != null) uriForIndexedModel(savedName) else null
        when {
            local != null -> {
                Log.i(TAG, "自动装载上次的模型（本地副本）：${local.absolutePath}")
                handleSelectedModel(Uri.parse("file://${local.absolutePath}"))
            }
            indexedUri != null -> {
                Log.i(TAG, "自动装载上次的模型（建库索引）：$savedName")
                handleSelectedModel(indexedUri)
            }
            savedUri != null -> {
                Log.i(TAG, "自动装载上次的模型（历史 URI）：$savedUri")
                handleSelectedModel(Uri.parse(savedUri))
            }
        }
    }

    /** [v10.0] 模式/输入提示随模式变化同步到 Compose */
    private fun updateModeBtn() {
        if (!isGenerating) {
            vm.syncInputHint(getString(
                if (vm.devMode.value == DevMode.CHAT) R.string.hint_ready_chat else R.string.hint_ready
            ))
        }
        syncStepBar()
    }

    /**
     * [v6.4] 系统提示词统一出口：聊天模式动态注入当前日期与离线声明。
     * 小模型回答「今天几号」会吐训练数据里的固定日期（实测 2025年7月27日），
     * 有了真实日期就能如实回答；同时明确「无联网能力」，避免编造天气/新闻。
     * 日期按天变化，switchSystemPrompt 一天只会 MISS 重算一次 KV，开销可忽略。
     */
    private fun systemPromptFor(mode: DevMode, stepMode: Boolean = false): String {
        // [v6.5] 分步走精简版（无 few-shot），把 2048 上下文尽量留给生成
        var base = if (stepMode && mode.briefPrompt.isNotBlank()) mode.briefPrompt else mode.prompt
        // [v12.18.7] 黄金范例并入 System Prompt：原来 FewShotTemplates.wrap 把 ~350 token
        // 的范例垫在每条用户消息前，分步每步都要重复 prefill 一遍（首字慢一倍以上）。
        // 移入 system 后只在会话开始算一次，后续步骤增量复用前缀。闲聊无范例不追加。
        if (mode != DevMode.CHAT) base += FewShotTemplates.goldenSystemSection(mode)
        if (mode != DevMode.CHAT) return base
        // [v15.0.24] [清单16] 复用线程安全的预编译格式器，替代每次 new SimpleDateFormat
        val now = java.time.LocalDateTime.now()
        val date = FMT_PROMPT_DATE.format(now)
        val time = FMT_PROMPT_TIME.format(now)
        val week = FMT_PROMPT_WEEK.format(now)
        return base + "\n\n【环境信息】当前时间：$date $time（$week）。" +
            "回答「现在几点」「今天几号」「星期几」「哪一年」时，直接以这个时间为准，" +
            "不要说不知道，也不要让用户自己去看时钟。" +
            "你具备联网检索能力：当系统给出【联网搜索结果】时，优先采用其中的信息并简要注明来源；" +
            "若标记为【联网搜索没有返回可用结果】，就如实说没查到，可以补充常识性回答但不要编造" +
            "链接、数据或日期。"
    }

    /**
     * [v13.8] 云端专用 System Prompt：不加载端侧编码规则。
     * [v14.6] 生成侧全面解封：代码会组装成标准 Gradle 工程交给 Termux 的完整 Android SDK 编译，
     * androidx / aapt2 / R 资源 / ViewBinding 全部可用，不再为端侧编译器做任何降级约束。
     */
    private fun cloudSystemPromptFor(mode: DevMode): String = when (mode) {
        DevMode.KOTLIN ->
            // [v14.6] 鼓励现代 Android 标准，只保留「能组装成标准工程」的最低格式契约。
            "你是资深 Android Kotlin 开发专家。代码会组装成标准 Android Gradle 工程，" +
            "用完整 Android SDK + Gradle 编译，androidx / aapt2 资源表 / ViewBinding / R 资源全部可用。" +
            "鼓励使用 androidx.appcompat.app.AppCompatActivity、ViewBinding、RecyclerView、Material 等现代标准，" +
            "不要为端侧编译器做降级、不要写纯原生兜底。" +
            "入口为 package com.example.webapp / class MainActivity : AppCompatActivity()，" +
            "以 ```kotlin 代码块包裹，代码块前一行写「文件：MainActivity.kt」；" +
            "如确需多个类，可用多个代码块并各自标注「文件：类名.kt」。" +
            "【编译硬契约，违反必失败】import 必须逐条写全、严禁通配符（import java.util.* 禁止，要写具体类名）；" +
            "代码中用到的每个类都必须写 import（ConstraintLayout/RecyclerView/LinearLayout/TextView/Button/Toast/Bundle/Intent/Color/Canvas 等），" +
            "尤其 ConstraintLayout 必须 import androidx.constraintlayout.widget.ConstraintLayout，" +
            "且布局常量写全限定 ConstraintLayout.LayoutParams.TOP_TO_TOP / PARENT_ID / MATCH_PARENT，禁止裸写 topToTop/topToBottom/startToEnd；" +
            "禁止裸写 ThemeOverlay_AppCompat_Light 等资源常量；自定义常量必须在 companion object 用 const val 定义。" +
            "【LayoutParams 必须 new 对象】MATCH_PARENT/WRAP_CONTENT 是 Int 常量，绝不可直接赋给 layoutParams：" +
            "错误 view.layoutParams = LinearLayout.LayoutParams.MATCH_PARENT；" +
            "正确 view.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)；" +
            "addView 传参也必须是 LinearLayout.LayoutParams(w, h) 对象而非裸常量。" +
            "data class / class 构造函数的每个参数都必须带类型注解（如 data class Note(val id: Long, val title: String)，" +
            "禁止 data class Note(id, title) 这种无类型写法）；每个函数必须有名字+完整参数列表，" +
            "override 方法必须写在类体内且签名完整；所有 () 和 {} 成对闭合，不许省略或用省略号跳过。" +
            "【Missing '}' 是头号编译错误】每个类/函数/when/if/for 的 { 都要有对应的 }，从文件末尾往前数一遍，" +
            "确认最外层 MainActivity 类已闭合再写结束围栏，绝不能把代码写到一半就停笔导致输出被截断。" +
            "优先用纯代码 LinearLayout/TextView 构建 UI，避免 ConstraintLayout 裸常量与 ViewBinding+多类+RecyclerView 复杂组合。" +
            "输出完整、可编译、真实实现用户需求的代码，不要占位示例，代码块外不写前言或解释。"
        DevMode.WEB ->
            "你是资深前端开发专家。根据用户要求输出完整、可运行的单文件 HTML（CSS/JS 内联），" +
            "用 ```html 代码块包裹，代码块外不要写任何前言或解释。代码要真实实现用户所需功能，不要占位示例。"
        DevMode.CHAT -> systemPromptFor(mode, false)   // 闲聊无编码规则，保留环境信息
    }

    /** [v12.18.7] 顶栏模式 chips 点击直切，模式弹窗（showModeDialog/ModeDialog）已删除 */

    /**
     * 切换开发模式：动态替换 System Prompt。
     *
     * 关键点：不重载模型。调用 engine.switchSystemPrompt() 后，native 侧会发现前缀文本
     * 变化（MISS）→ 清空 chat_msgs 与 KV cache → 按新提示词重算 → 采样器复位。
     * 效果等价于「开了一个带新语法的全新会话」，切换只需 1–3 秒（取决于提示词长度）。
     */
    private fun switchMode(mode: DevMode) {
        if (mode == vm.devMode.value) return
        // [v12.32.0] 排错/生成期间锁定模式：日志里出现过「🐞 排错中切到闲聊」——
        // 本轮已快照 debugTurn=true、system prompt 已是排错专家，却被切模式重置成 CHAT，
        // 造成 mode=CHAT 串味、消息归属错页。排错和生成都是模式内事务，做完再切。
        if (DevMode.modeSwitchLocked(vm.debugOn.value, isGenerating)) {
            Toast.makeText(
                this,
                if (vm.debugOn.value) "排错进行中，请先完成排错（再点一次🐞退出）再切换模式"
                else "生成中不能切换模式，等本轮结束或点停止后再切",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        vm.syncDevMode(mode)
        updateModeBtn()
        prefs.edit().putString(KEY_DEV_MODE, mode.name).apply()

        // [v12.24.7] 分步不随模式自动开：仅在 Kotlin 模式按需求性质自动触发（见 handleUserInput）。
        // Web/聊天要求单文件输出，分步会把文件拆散——切到这些模式时把残留的分步状态一并关闭。
        if (mode != DevMode.KOTLIN && vm.stepOn.value) {
            setStepEnabled(false)
            Toast.makeText(this, R.string.mode_step_off, Toast.LENGTH_SHORT).show()
        }

        resetModeState()
        if (!isModelReady) {
            Toast.makeText(this, getString(R.string.mode_switched_no_model, mode.shortName), Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            // 先等上一轮生成真正结束，避免 state 还停在 Generating 导致切换被拒绝
            try { generationJob?.cancelAndJoin() } catch (e: Exception) { Log.w(TAG, "cancel job", e) }
            try {
                // [v12.18.7] stepMode 参数必须与生成期（systemPromptFor(vm.devMode.value, stepOn)）
                // 完全一致：否则首条消息生成时 wantedPrompt != activeSystemPrompt 必然 MISS，
                // 刚算完的 KV 整段重付一遍 prefill（纯 CPU 上又是几十秒）。
                // [v12.24.7] 分步默认关，仅在 Kotlin 模式遇到游戏/复杂需求时自动为 true。
                val sp = systemPromptFor(mode, vm.stepOn.value && mode == DevMode.KOTLIN)
                systemPromptOpGen++   // [v12.18.8] 取消在途预热提交
                engine.switchSystemPrompt(sp)
                activeSystemPrompt = sp
                systemPromptSet = true
                systemPromptApplied = true   // [v8.0 B2] 已真正注入
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, getString(R.string.mode_switched, mode.shortName),
                        Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Log.e(TAG, "切换模式失败", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "切换模式失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * [v12.28.0] 切模式只重置「模式内状态」，**不再清空对话记录**。
     *
     * 用户反馈：Kotlin 生成完点「闲聊」，代码整条消失，既没法对照也没法打包。
     * 旧实现把气泡一起清掉，是为了避免上一模式的代码污染下一模式——但 native 侧
     * 上下文本来就会随 switchSystemPrompt 重建（前缀文本变化 → 清 chat_msgs + KV），
     * 所以保留气泡只是留一份可读、可取码的历史，不会让新模式的生成看到旧提示词。
     * 打包/保存/预览本来就是按语言过滤消息列表的，混排不会串。
     */
    private fun resetModeState() {
        wizardStepsSpecs = null    // [v12.15] 向导分步模板一并复位
        lastIntent = null          // [v6.3] 切模式后不继承上一模式的意图（默认 CODE 会串台）
        // [v12.24.7] 切模式连自动分步开关一起复位，不跨模式继承分步状态
        setStepEnabled(false)
        // [v12.27.0] 排错是模式内的子状态，不跨模式继承
        vm.setDebugOn(false)
    }

    /** [v12.27.0] 全清：清空对话 / 卸载模型时连「应用到原代码」的修正版一起丢弃 */
    private fun resetDebugAndApplied() {
        vm.setDebugOn(false)
        appliedKotlin = null
        appliedHtml = null
        lastDraftCode = null
    }

    /** [v10.0] 模型状态灯 → Compose 胶囊 */
    private fun setModelStatusDot(state: String) {
        vm.syncModelStatus(when (state) {
            "loading" -> com.minillama.ModelStatus.LOADING
            "ready" -> com.minillama.ModelStatus.READY
            else -> com.minillama.ModelStatus.IDLE
        })
    }

    private fun updateGpuLayerBtn() {
        vm.syncGpuLayers(nGpuLayers)
    }

    /**
     * 卸载当前模型并复位对话状态。
     * @param silent true 时静默（供 GPU 层数切换重载使用），不弹 toast。
     */
    /**
     * [v12.25.1] 记录 + 后台预热 system prompt，避免首次发送时同步 prefill 冻结进程。
     *
     * 背景：黄金模板并入 system 后约 2000 token，在 4B 模型 + swap 的真机上同步 prefill
     * 会把整个进程冻结十几秒（KT_PROCESS_FROZEN），用户点屏幕即 ANR。因此「加载模型」
     * 与「手动切换模型」两条路径都要调用本方法：UI 立刻显示就绪，真正的 prefill 在后台
     * 静默完成；发送时若还没热完则等待（有提示，不像卡死）。
     *
     * [v12.25.1] 抽出原因：原实现只在「加载模型」路径做预热，手动切换模型路径只重置了
     * systemPromptSet=false 却漏了预热 → 首次发送同步 prefill → 进程冻结 → ANR（12-05 真机）。
     */
    private fun recordAndPrewarmSystemPrompt() {
        if (systemPromptSet) return
        CrashReporter.crumb(this@MainActivity, "KT_RECORD_SYSTEM_PROMPT_DEFERRED")
        val sp = systemPromptFor(
            vm.devMode.value, vm.stepOn.value && vm.devMode.value == DevMode.KOTLIN
        )
        activeSystemPrompt = sp
        systemPromptSet = true
        systemPromptApplied = false
        systemPromptOpGen++
        val myGen = systemPromptOpGen
        systemPromptPrewarming = true
        val prewarmStart = System.currentTimeMillis()

        // [v12.34.1 B] native prefill（engine.switchSystemPrompt）会一次性分配大量 KV/native
        // 内存，在纯 CPU 的 3B 模型上可持续数十秒（04:34 真机日志：2770 字前缀 begin 后
        // 46s 主线程才被判 ANR）。若与「切模型后的 UI 重组 + 用户点击」的 native 分配叠加，
        // 会把主线程的 notifyNativeAllocationsInternal 拖死（栈已由 R8 retrace 证实）。
        // 改为：过 2 秒静默期、再等主线程消息队列空闲才真正启动 prefill，与交互高峰错开。
        // 发送路径已有「prewarming 时等待 + 未 applied 时兜底注入」双重保险，不影响正确性。
        val prewarmLaunched = java.util.concurrent.atomic.AtomicBoolean(false)
        fun launchPrewarm() {
            if (!prewarmLaunched.compareAndSet(false, true)) return   // 只启动一次
            if (systemPromptOpGen != myGen) { systemPromptPrewarming = false; return }
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    withContext(Dispatchers.Main) {
                        vm.syncInputHint("上下文预热中…（不阻塞输入，可直接发消息排队）")
                    }
                    CrashReporter.crumb(this@MainActivity, "KT_SYSTEM_PREWARM_BEGIN len=${sp.length}")
                    engine.switchSystemPrompt(sp)
                    if (systemPromptOpGen == myGen) {
                        systemPromptApplied = true
                        CrashReporter.crumb(
                            this@MainActivity,
                            "KT_SYSTEM_PREWARMED ms=${System.currentTimeMillis() - prewarmStart}"
                        )
                    }
                } catch (e: Exception) {
                    CrashReporter.crumb(this@MainActivity, "KT_SYSTEM_PREWARM_FAILED: ${e.javaClass.simpleName}")
                    systemPromptSet = false
                } finally {
                    systemPromptPrewarming = false
                    withContext(Dispatchers.Main) {
                        vm.syncInputHint(getString(
                            if (vm.devMode.value == DevMode.CHAT) R.string.hint_ready_chat else R.string.hint_ready
                        ))
                    }
                }
            }
        }
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        // [v15.0.24] [清单29] 两个定时器用具名 Runnable，便于 IdleHandler 触发后取消兜底任务
        val fallbackPrewarm = Runnable { launchPrewarm() }
        val idlePrewarm = Runnable { launchPrewarm() }
        // 静默期结束后，主线程首次空闲时启动 prefill（IdleHandler 一次性）
        mainHandler.looper.queue.addIdleHandler(object : android.os.MessageQueue.IdleHandler {
            override fun queueIdle(): Boolean {
                mainHandler.removeCallbacks(fallbackPrewarm)   // [v15.0.24] 取消尚未执行的 8 秒空跑定时器
                mainHandler.postDelayed(idlePrewarm, 2_000L)
                return false
            }
        })
        // 兜底：8 秒后无论忙闲都启动，避免主线程持续繁忙导致发送路径长等待
        mainHandler.postDelayed(fallbackPrewarm, 8_000L)
    }

    /**
     * [v15.0] 端侧编译前的内存闸门 + 模型挂起。
     *
     * 返回一个"恢复票据"：记录挂起前是否有模型、URI。编译结束后调用
     * [restoreModelAfterCompile] 决定重载还是提示。只释放 native 内存，
     * 不清 messages / 应用状态（与 unloadModel 的语义不同——那会清空对话）。
     *
     * 返回 null 表示内存不足、调用方应终止编译。
     */
    private data class CompileSuspendTicket(val hadModel: Boolean, val uri: android.net.Uri?)

    private suspend fun suspendModelForCompile(): CompileSuspendTicket? {
        if (!MemoryGuard.canCompile(this@MainActivity)) {
            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, MemoryGuard.blockedReason(this@MainActivity), Toast.LENGTH_LONG).show()
            }
            return null
        }
        val hadModel = isModelReady && mainModelUri != null
        if (hadModel) {
            CrashReporter.crumb(this@MainActivity, "MEM_GUARD_SUSPEND model=${mainModelUri}")
            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, "端侧编译需要内存，已临时释放本地模型（编译后可重新加载）", Toast.LENGTH_SHORT).show()
            }
            try { generationJob?.cancel() } catch (_: Exception) {}
            try { engine.cleanUp() } catch (e: Exception) { Log.w(TAG, "suspendModelForCompile: cleanUp failed", e) }
            isModelReady = false
            systemPromptSet = false
            systemPromptApplied = false
            setModelStatusDot("idle")
            vm.syncInputEnabled(false)
        }
        return CompileSuspendTicket(hadModel, mainModelUri)
    }

    /** 编译结束后按用户预设恢复模型：自动重载 or 提示手动点模型标签重载 */
    private fun restoreModelAfterCompile(ticket: CompileSuspendTicket?) {
        if (ticket == null || !ticket.hadModel) return
        val autoReload = prefs.getBoolean(KEY_RELOAD_AFTER_COMPILE, false)
        if (autoReload && ticket.uri != null) {
            Toast.makeText(this, "编译完成，正在重新加载模型…", Toast.LENGTH_SHORT).show()
            handleSelectedModel(ticket.uri)
        } else {
            Toast.makeText(
                this,
                "编译完成，模型已释放。点底部模型标签即可重新加载（设置里可开启「编译后自动重载」）",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun unloadModel(silent: Boolean = false) {
        generationJob?.cancel()
        if (!isModelReady && !systemPromptSet) {
            if (!silent) Toast.makeText(this, R.string.no_model_to_unload, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            engine.cleanUp()
        } catch (e: Exception) {
            Log.w(TAG, "unloadModel: cleanUp failed", e)
        }
        isModelReady = false
        systemPromptSet = false
        systemPromptApplied = false   // [v8.0 B2] 下次加载后需重新注入
        setModelStatusDot("idle")     // [v10.0] 卸载=灰灯
        messages.clear()
        lastAssistantMsg.clear()
        publishUi()
        vm.setInputText("")
        vm.syncInputEnabled(false)
        modelInfoText = ""
        vm.syncModelInfo("未加载", "加载 .gguf 模型后即可离线生成", com.minillama.ModelStatus.IDLE, false)
        updateGpuLayerBtn()
        // [v12.24.7] 分步状态一并复位（含开关），避免卸载后残留分步条/「下一步」按钮误触
        setStepEnabled(false)
        // [v12.27.0] 排错子模式 / 已应用的修正版随模型一起清掉
        resetDebugAndApplied()
        if (!silent) Toast.makeText(this, R.string.unloaded_toast, Toast.LENGTH_SHORT).show()
    }

    /** 保存代码：用 SAF 让用户选目标位置 */
    private val createDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        uri?.let { target ->
            pendingSaveCode?.let { code ->
                lifecycleScope.launch(Dispatchers.IO) {
                    contentResolver.openOutputStream(target)?.use { out ->
                        out.write(code.toByteArray(Charsets.UTF_8))
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, R.string.saved_toast, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            pendingSaveCode = null
        }
    }
    private var pendingSaveCode: String? = null

    /** [v9.0] 导出完整 Android 项目 ZIP：用 SAF 选目标位置写入字节 */
    private val createZipDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let { target ->
            pendingZipBytes?.let { bytes ->
                lifecycleScope.launch(Dispatchers.IO) {
                    contentResolver.openOutputStream(target)?.use { out ->
                        out.write(bytes)
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, R.string.zip_exported_toast, Toast.LENGTH_SHORT).show()
                        // [v11.0] 保存成功后询问是否交给手机 IDE 编译成 APK
                        showIdeOpenDialog(target, pendingZipIsHtml)
                    }
                }
            }
            pendingZipBytes = null
        }
    }
    private var pendingZipBytes: ByteArray? = null

    /**
     * [v11.0] 导出成功后弹出选择：让手机 IDE / Termux 打开项目编译成 APK。
     * 这些 IDE 是独立 App，无法内嵌，只能通过分享 / Intent 联动。
     */
    private fun showIdeOpenDialog(zipUri: Uri, isHtml: Boolean) {
        val installed = PhoneIdeLauncher.detectInstalled(this)
        val kind = if (isHtml) "HTML 套壳项目" else "Android 项目"
        val names = mutableListOf<String>()
        // 已安装的 IDE 优先
        installed.forEach { names += "用 ${it.name} 打开（${it.desc}）" }
        names += "分享给其他应用 / 文件管理器"
        AlertDialog.Builder(this)
            .setTitle("项目已导出（$kind）")
            .setMessage("项目 ZIP 已保存。交给手机上的 IDE 即可编译成 APK：CodeAssist / AIDE 打开项目目录，Termux 用 build.sh 一键编译。若未安装，可先从应用商店安装。")
            .setItems(names.toTypedArray()) { _, which ->
                if (which < installed.size) {
                    val app = installed[which]
                    if (app.packageName == "com.termux") {
                        // Termux 用 RUN_COMMAND；失败则退回通用分享
                        val path = uriToPath(zipUri)
                        if (path == null || !PhoneIdeLauncher.buildWithTermux(this, path, "llama_app_${System.currentTimeMillis() % 100000}")) {
                            PhoneIdeLauncher.shareZip(this, zipUri, "project.zip")
                        } else {
                            Toast.makeText(this, "已发送编译命令到 Termux，请在 Termux 中查看", Toast.LENGTH_SHORT).show()
                        }
                    } else if (app.packageName == PhoneIdeLauncher.PACKAGE_CODEASSIST) {
                        // [v12.0] CodeAssist 走精确 ACTION_VIEW + zip 导入（其 SEND 不收 zip）
                        if (!PhoneIdeLauncher.openZipInCodeAssist(this, zipUri, "project.zip")) {
                            PhoneIdeLauncher.shareZip(this, zipUri, "project.zip")
                        }
                    } else {
                        // AIDE 等从文件管理器打开项目，统一走分享让用户选目标 App
                        PhoneIdeLauncher.shareZip(this, zipUri, "project.zip")
                    }
                } else {
                    PhoneIdeLauncher.shareZip(this, zipUri, "project.zip")
                }
            }
            .setNegativeButton("稍后", null)
            .show()
    }

    /** 从 SAF content Uri 尽力解析出绝对路径（仅用于 Termux 命令行；失败返回 null 走分享兜底） */
    private fun uriToPath(uri: Uri): String? {
        return try {
            val cursor = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            val name = cursor?.use { c ->
                if (c.moveToFirst()) c.getString(c.getColumnIndexOrThrow(android.provider.OpenableColumns.DISPLAY_NAME)) else null
            } ?: return null
            // SAF 保存的下载目录通常在 /storage/emulated/0/Download
            val download = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
            val candidate = java.io.File(download, name)
            if (candidate.exists()) candidate.absolutePath else null
        } catch (_: Exception) { null }
    }

    /**
     * [v12.16] 装载进度轮询：每 500ms 读 native 回写进度并显示百分比，调用方在装载结束后 cancel。
     */
    private fun startLoadProgressTicker(label: String): kotlinx.coroutines.Job =
        lifecycleScope.launch(Dispatchers.Main) {
            var lastText = ""
            while (isActive) {
                var text: String? = null
                val p = engine.currentLoadProgress()
                val pct = (p * 100).toInt()
                if (p > 0f && p < 1f) text = "装载权重 $pct%：$label"
                else if (p >= 1f && lastText.isNotEmpty()) break   // 见过了进度再到 1 才算完成
                if (text != null && text != lastText) {
                    lastText = text
                    setModelText(text); vm.syncInputHint(text)
                }
                kotlinx.coroutines.delay(500)
            }
        }

    private fun handleSelectedModel(uri: Uri) {
        // [v12.22.8] 每次请求分配递增序号；只有最后一次操作会真正装载，
        // 快速连点切 GPU/切模型时旧的在途请求拿到锁后发现序号过期会立即放弃。
        val mySeq = modelLoadSeq.incrementAndGet()
        vm.syncInputEnabled(false)
        vm.syncInputHint(getString(R.string.hint_parsing))
        setModelText(getString(R.string.hint_parsing))
        setModelStatusDot("loading")   // [v10.0] 加载中=橙灯

        lifecycleScope.launch(Dispatchers.IO) {
            // [v12.22.8] 串行化整段装载：任何时刻只有一个协程在跑 engine.loadModel，
            // 彻底杜绝「并发装载 → 第二个撞 LoadingModel 状态 → FATAL EXCEPTION」。
            modelLoadMutex.withLock {
            if (mySeq != modelLoadSeq.get()) {
                Log.i(TAG, "[load] 请求 #$mySeq 已被更新的装载请求取代，跳过")
                return@withLock
            }
            // SAF 的读权限只在当次会话有效；重启后 openInputStream 可能返回 null。
            // 但首次加载时已经把 .gguf 复制进 filesDir/models，所以这里做二级兜底：
            // URI 读不到就读本地副本，保证「重开 App 自动装载」在权限失效时仍然成立。
            val localCopy = prefs.getString(KEY_MODEL_NAME, null)
                ?.let { File(ensureModelsDirectory(), it) }
                ?.takeIf { it.exists() }

            // [v15.0.24] [清单8] 同一 URI 只打开一次：缓存流 + mark/reset，
            // 元数据读完后复位给复制阶段复用，避免二次 openInputStream；兜底/异常语义保持原样。
            var cachedSource: java.io.InputStream? = null
            fun openSource(): java.io.InputStream? {
                if (cachedSource == null) {
                    cachedSource = (try { contentResolver.openInputStream(uri) } catch (e: Exception) { null })
                        ?: localCopy?.inputStream()
                }
                return cachedSource
            }
            val input = openSource()?.buffered()
            val metadata = try {
                input?.let {
                    it.mark(Int.MAX_VALUE)   // 标记设在元数据读取前，读完复位到文件头
                    val m = GgufMetadataReader.create().readStructuredMetadata(it)
                    it.reset()
                    m
                }
            } catch (e: Exception) {
                input?.close()
                throw e
            }
            if (metadata == null) {
                input?.close()
                prefs.edit().remove(KEY_MODEL_URI).remove(KEY_MODEL_NAME).apply()
                withContext(Dispatchers.Main) {
                    setModelStatusDot("idle")
                    setModelText("无法解析该文件的 GGUF 元数据，请重新选择模型")
                }
                return@launch
            }

            val modelName = metadata.filename() + ".gguf"
            // [v8.0 B1] 复制阶段：实时反馈已复制 MB，消除「卡死感」
            val modelFile = try {
                localCopy?.takeIf { it.name == modelName } ?: input?.let { src ->
                    ensureModelFile(modelName, src) { copiedMb ->
                        withContext(Dispatchers.Main) {
                            val t = getString(R.string.hint_copying_progress, copiedMb)
                            setModelText(t)
                            vm.syncInputHint(t)
                        }
                    }
                }
            } finally {
                input?.close()   // [v15.0.24] 复用完毕统一关闭，异常路径也释放
            }
            if (modelFile == null) {
                withContext(Dispatchers.Main) { setModelStatusDot("idle") }
                return@launch
            }

            // 单模型加载，GPU 卸载层数固化为 40；system prompt 在头部注入一次，
            // native 层按文本做 KV 前缀缓存，后续每轮对话复用，降低首字延迟。
            CrashReporter.crumb(this@MainActivity, "KT_LOAD_MODEL_BEGIN path=${modelFile.path} gpu=$nGpuLayers")
            // [v8.0 B1] 装载分阶段：0=装载权重 1=准备上下文 2=就绪
            // [v12.16] 装载期间轮询 native 进度回调，实时显示百分比
            val loadTicker = startLoadProgressTicker(modelFile.name)
            // [v12.22.8] 兜底：即使装载因并发/状态异常抛错，也在这里捕获并恢复 UI，
            // 绝不让 IllegalStateException 冒泡成 FATAL EXCEPTION 杀进程。
            try {
                engine.loadModel(modelFile.path, null, nGpuLayers, onStage = { stage ->
                    when (stage) {
                        0 -> { val t = getString(R.string.hint_loading_weights); setModelText(t); vm.syncInputHint(t) }
                        1 -> { val t = getString(R.string.hint_preparing_ctx); setModelText(t); vm.syncInputHint(t) }
                    }
                })
            } catch (e: Exception) {
                Log.e(TAG, "[load] 装载异常（已兜底，不崩溃）：${modelFile.name}", e)
                CrashReporter.crumb(this@MainActivity, "KT_LOAD_CAUGHT err=${e.message}")
                withContext(Dispatchers.Main) {
                    setModelStatusDot("idle")
                    setModelText("装载失败：${e.message ?: "未知错误"}")
                    vm.syncInputEnabled(true)
                }
                return@withLock
            } finally {
                loadTicker.cancel()
            }
            CrashReporter.crumb(this@MainActivity, "KT_LOAD_MODEL_DONE")

            // [v12.25.1] 加载模型后的 system prompt 预热统一走 recordAndPrewarmSystemPrompt()，
            // 与「手动切换模型」路径共用，避免任一条路径漏预热导致首次发送同步 prefill 冻结进程。
            recordAndPrewarmSystemPrompt()

            // 查询推理后端（含失败原因）与量化类型，展示给用户。
            // v5.5：后端显示如实反映卸载层数——OpenCL 库加载与否只说明"计算库"，
            // 0 层时矩阵运算全在 CPU，再显示"GPU"会误导用户以为在用 GPU 跑。
            val backendRaw = engine.gpuBackendStatus()
            val backendLabel = if (nGpuLayers == 0)
                "CPU（GPU卸载 0 层；OpenCL 库虽在，仅少量算子走 GPU）"
            else
                "GPU (OpenCL) · 卸载 ${nGpuLayers} 层 · $backendRaw"
            val quant = quantName(metadata.architecture?.fileType)
            // 只展示有用的三行：模型名、后端+量化、架构+参数规模。不再把原始 GgufMetadata
            // 直接 toString 上屏——那是一大坨括号套括号的调试内容，还会把对话区挤下去。
            val archLabel = metadata.basic.nameLabel ?: metadata.basic.name
                ?: metadata.architecture?.architecture ?: "未知架构"
            val sizeLabel = metadata.basic.sizeLabel
            val summary = buildString {
                append("架构：$archLabel")
                if (!sizeLabel.isNullOrBlank()) append(" · 参数：$sizeLabel")
            }
            // 记住这次用的模型，供下次启动自动装载
            prefs.edit()
                .putString(KEY_MODEL_URI, uri.toString())
                .putString(KEY_MODEL_NAME, modelFile.name)
                .apply()
            // [v12.11] 记录当前加载的模型文件名（双模型切换判定用）
            currentLoadedModelFile = modelFile.name
            vm.setLoadedModelFile(modelFile.name)   // [v12.16] 底栏模型 chip 选中标记
            // [v11.2] 根治存储膨胀：只保留当前副本，删除历史加载过的其他模型
            pruneOldModelCopies(modelFile.name)

            withContext(Dispatchers.Main) {
                isModelReady = true
                setModelStatusDot("ready")   // [v10.0] 就绪=绿灯
                vm.syncInputHint(getString(
                    if (vm.devMode.value == DevMode.CHAT) R.string.hint_ready_chat else R.string.hint_ready
                ))
                vm.syncInputEnabled(true)
                modelInfoText = "${modelFile.name} · $backendLabel · 量化：$quant · $summary"
                // [v11.7] 结构化显示名：前缀-参数 量化（如 Qwen3-4B Q4_K_M），不再显示带时间戳的原始文件名
                val pillLabel = formatModelLabel(
                    familyRaw = metadata.basic.nameLabel ?: metadata.basic.name,
                    sizeLabel = sizeLabel,
                    quantRaw = quant,
                    fileFallback = modelFile.name
                )
                vm.syncModelInfo(pillLabel, modelInfoText, com.minillama.ModelStatus.READY, true)
            }
            } // [v12.22.8] modelLoadMutex.withLock 结束
        }
    }

    /**
     * [v8.0 B1] 复制模型文件到应用目录，按已复制 MB 实时回调进度。
     * 用 FileChannel.transferTo 零拷贝；每累计 8 MB 回调一次，避免刷新过频。
     * onProgress 回调运行在 IO 线程，UI 更新由调用方 withContext(Main) 完成。
     */
    private suspend fun ensureModelFile(
        modelName: String,
        input: InputStream,
        onProgress: suspend (Long) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        File(ensureModelsDirectory(), modelName).also { file ->
            if (!file.exists()) {
                withContext(Dispatchers.Main) { vm.syncInputHint(getString(R.string.hint_copying)) }
                FileOutputStream(file).use { out ->
                    val buf = ByteArray(256 * 1024)
                    var total = 0L
                    var nextReport = 8L * 1024 * 1024   // 每 8 MB 报一次
                    var n: Int
                    while (input.read(buf).also { n = it } != -1) {
                        out.write(buf, 0, n)
                        total += n
                        if (total >= nextReport) {
                            onProgress(total / (1024 * 1024))
                            nextReport += 8L * 1024 * 1024
                        }
                    }
                    onProgress(total / (1024 * 1024))   // 收尾必报一次最终值
                }
            } else {
                onProgress(file.length() / (1024 * 1024))  // 本地副本已存在，直接报完整大小
            }
        }
    }

    /**
     * [v12.27.0] 输入框旁的【🐞 求助排错】开关。
     *
     * 打开后：输入框提示词变「请粘贴报错日志…」；发送时 system prompt 换成
     * [com.minillama.DebugPrompt] 的资深排错专家，并自动把最近一次生成的代码
     * 作为【背景代码】随消息带上（见 handleUserInput 的排错分支）。
     * 闲聊模式绝对独立，不提供排错入口。
     */
    private fun toggleDebugMode() {
        if (vm.devMode.value == DevMode.CHAT) {
            Toast.makeText(this, "闲聊模式不提供排错，请切到 Kotlin 或 Web 模式", Toast.LENGTH_SHORT).show()
            return
        }
        val next = !vm.debugOn.value
        vm.setDebugOn(next)
        CrashReporter.crumb(this, "KT_DEBUG_TOGGLE on=$next mode=${vm.devMode.value}")
        val hasCode = currentWorkingCode(vm.devMode.value) != null
        Toast.makeText(
            this,
            when {
                !next -> "已退出排错模式，恢复正常生成"
                hasCode -> "已进入排错模式：贴上报错日志即可，会自动带上最近生成的代码"
                else -> "已进入排错模式：当前还没有代码，请先贴日志或直接贴代码"
            },
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun handleUserInput() {
        val userMsg = vm.inputText.value.trim()
        if (userMsg.isEmpty()) {
            Toast.makeText(this, "输入内容为空", Toast.LENGTH_SHORT).show()
            return
        }
        // [v12.15] 普通输入不走向导分步模板
        wizardStepsSpecs = null
        vm.setInputText("")
        // [v12.27.0] 排错子模式优先：不弹命名框、不触发分步，直接把「背景代码 + 报错日志」
        // 拼成自包含消息发出去。代码取自 appliedXxx（若用户点过「应用到原代码」）或
        // 最近一条助手消息里的代码块；native 侧切 system 会清历史，所以代码必须随消息带上。
        if (vm.devMode.value != DevMode.CHAT && vm.debugOn.value) {
            // [v12.29.0] 排错模式下又发了一个「新需求」：先退出排错，按正常生成走。
            // 否则新需求会被套进【背景代码 + 报错信息】模板，模型只能拿旧代码硬改，
            // 出一堆四不像（"排错中"却输入「制作一款计算器」正是这种串台）。
            if (com.minillama.DebugPrompt.looksLikeNewRequest(userMsg) &&
                !com.minillama.DebugPrompt.looksLikeErrorLog(userMsg)
            ) {
                vm.setDebugOn(false)
                Toast.makeText(this, "检测到新需求，已退出排错模式，按正常生成处理", Toast.LENGTH_SHORT).show()
            } else {
                val code = currentWorkingCode(vm.devMode.value)
                if (code == null) {
                    Toast.makeText(
                        this,
                        "当前会话还没有代码，将直接按报错信息给出完整代码",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                CrashReporter.crumb(
                    this, "KT_DEBUG_SEND mode=${vm.devMode.value} codeLen=${code?.length ?: 0} errLen=${userMsg.length}"
                )
                sendPrompt(
                    com.minillama.DebugPrompt.build(vm.devMode.value, code, userMsg),
                    "🐞 求助排错\n" + userMsg
                )
                return
            }
        }
        // [v12.25.0] 新建软件需求：先弹极简命名框（软件名 + 约束），确认后再拼接 prompt 发送。
        // 仅 Kotlin/Web 代码模式的新建需求触发；闲聊、追问、分步中间步不打断。
        if (vm.devMode.value != DevMode.CHAT &&
            com.minillama.PromptBuilder.isNewAppRequest(userMsg)
        ) {
            pendingNameFeature = userMsg
            val suggested = com.minillama.PromptBuilder.inferAppName(userMsg)
            vm.openNameDialog(userMsg, suggested)
            return
        }
        // [v12.24.7] 恢复自动分步：手动开关已隐藏，改由需求性质自动触发。
        // 仅 Kotlin 模式下，游戏 / 复杂宏观需求自动开分步（防截断）；普通需求一律单次生成，
        // 且把上一次残留的自动分步关掉，避免记事本/计算器等常规需求被拆成游戏骨架。
        if (vm.devMode.value == DevMode.KOTLIN) {
            val needStep = IntentRouter.isGameRequest(userMsg) || isMacroRequest(userMsg)
            if (needStep && !vm.stepOn.value) {
                setStepEnabled(true)
                Toast.makeText(this, "检测到游戏/复杂需求，已自动开启分步生成", Toast.LENGTH_SHORT).show()
            } else if (!needStep && vm.stepOn.value) {
                setStepEnabled(false)
            }
        }
        // [v6.3] 分步拆解只对 Kotlin 原生模式有意义（Point→GameView→Activity）。
        // 聊天/Web 模式即使开关被手动打开也不走三步模板。
        val stepMode = vm.stepOn.value && vm.devMode.value == DevMode.KOTLIN
        // v4.6 宏观需求自动拆解：识别"游戏/贪吃蛇/做一个 App"等大需求后，
        // 自动按 Point → GameView → Activity 三问连续生成，无需手动点"下一步"。
        // [v6.4] 必须受 stepMode 约束：原实现 `if (stepMode || macro)` 让"分步：关"
        // 时输入「制作一款贪吃蛇游戏」仍被强制三步拆解，还把分步条强行显示出来
        //（截图：开关明明是关，顶栏却是「第 1/3 步未通过审查」）。用户关掉分步
        // 就是要一次性生成，尊重开关，不再背着用户拆三步。
        val macro = stepMode && isMacroRequest(userMsg)
        // [v6.1] 分步开启但还没有任务时，「继续/接着写」这类模糊词没有上下文可续，
        // 原逻辑会把 stepTask 设成"继续"当任务名，浪费一轮生成。直接提示。
        if (stepMode && stepTask.isBlank() && !macro &&
            IntentRouter.isVagueFollowUp(userMsg)
        ) {
            Toast.makeText(this, "请先输入编程需求，再点「继续」", Toast.LENGTH_SHORT).show()
            return
        }
        // [v6.0] 分步进行中收到「继续/接着写」等模糊追问：不当作新任务。
        // 原逻辑会把 stepTask 覆盖成"继续"、stepStage 重置为 0→1，
        // 模型收到「继续+第一问（只生成 Point）」，而历史里 Point 已经有了，
        // 于是只输出文字解释不输出代码 → 3 稿全被敷衍闸拦截、顶栏退回"第 1/3 步"。
        // 正确做法：沿用原 stepTask 重试当前步。
        if (stepMode && stepTask.isNotBlank() && !macro &&
            IntentRouter.isVagueFollowUp(userMsg)
        ) {
            val stage = stepStage.coerceIn(1, stepTemplates.size)
            setStepText(getString(R.string.step_progress, stage, stepTemplates.size))
            sendPrompt(
                stepTask + "\n\n" + stepTemplates[stage - 1],
                getString(R.string.step_bubble, stage, stepTemplates.size)
            )
            return
        }
        if (stepMode) {
            autoDecompose = macro
            stepTask = userMsg
            stepStage = 0
            setStepText(getString(R.string.step_progress, 1, stepTemplates.size), nextEnabled = false)
            vm.syncStepInfo(vm.stepInfo.value.copy(visible = true))
            startNextStep(firstBubble = userMsg)
        } else {
            autoDecompose = false
            stepTask = ""
            stepStage = 0
            vm.syncStepInfo(vm.stepInfo.value.copy(visible = false))   // v6.4：关分步时绝不留残条
            // [v12.24.7] 分步已改为自动触发、手动开关隐藏：游戏/复杂需求在上面已自动开分步，
            // 走到这里的都是普通需求，不再提示"建议开启分步"（用户已无处可开），避免误导。
            sendPrompt(userMsg, userMsg)
        }
    }

    /** [v12.34.1] 宏观需求关键词——纯 contains，去掉函数体内 new Regex（主线程 ANR 源）。 */
    private fun isMacroRequest(text: String): Boolean {
        if (vm.devMode.value != DevMode.KOTLIN) return false
        val lower = text.lowercase()
        // 等价于原正则 完整(的)?(应用|app)、开发(一)?个 的长/短两种写法，用 contains 覆盖
        // [v15.0.24] [清单21] 关键词表提为顶层常量，只复用不收紧（"app"/"应用" 行为不变）
        return MACRO_KEYWORDS.any { lower.contains(it) }
    }

    /**
     * [v12.15] 需求向导生成入口（第一/二/四模块的主接线）。
     * ① 防呆校验（PromptBuilder.validate：空描述/超长/平台冲突）；
     * ② 自动切换到表单目标平台（系统提示词同步重建，等价全新会话）；
     * ③ PromptBuilder.build 按「关键类已填/留空」双策略拼接，绝不把表单原文丢给模型；
     * ④ Web → 单次生成；Kotlin → 4 步分步引擎（留空类名走「自动推导」分步策略）；
     * ⑤ forceCleanNext：向导首稿强制重置上下文。
     * ⑤ 静态审查兜底沿用既有拦截网（kotlinx.synthetic / Java 串台 / 反引号缺失
     *    由 LanguageGuard + CodeQualityGate + 审查重写循环继续负责）。
     */
    /**
     * [v12.25.0] 命名框「确定并生成」：用 WizardSpec 承载（需求原文 + 用户填的软件名 + 勾选约束，
     * 平台取当前模式），PromptBuilder.build 拼出结构化 prompt，再直接发送（不再走命名框判断，
     * 避免重复弹窗）。软件名 + 唯一包名同步写入，供端侧打包 APK 使用。
     */
    private fun confirmNameAndSend(appName: String, tags: Set<String>) {
        val feature = pendingNameFeature
        if (feature.isBlank()) return
        pendingNameFeature = ""
        val platform = if (vm.devMode.value == DevMode.WEB)
            com.minillama.WizardPlatform.WEB else com.minillama.WizardPlatform.KOTLIN
        val spec = com.minillama.WizardSpec(
            platform = platform,
            feature = feature,
            keyClasses = "",   // 留空 → build 走「架构建议」，不再让用户填类名
            tags = tags,
            extraConstraint = "",
            appName = appName
        )
        // 记下软件名与唯一包名（空名 → 默认 Generated App），端侧打包据此避免同包名覆盖
        currentAppName = spec.safeAppName
        currentPackageName = spec.packageName
        val prompt = com.minillama.PromptBuilder.build(spec)
        val bubble = "【$currentAppName】\n$feature"
        forceCleanNext = true   // 首稿强制重置上下文，保证干净
        wizardStepsSpecs = null
        // 命名框结构化需求统一单次生成（游戏类如需分步由自由输入路径负责），清理残留分步
        if (vm.stepOn.value) setStepEnabled(false)
        sendPrompt(prompt, bubble)
    }

    /**
     * 强制拆解的三阶段指令（拦截网第 4 道：不让 1.5B 一次写整个 App）。
     * v5.1：针对 3B 实测三个顽疾加固——
     *   ① 第 1 步被 System Prompt 里的 GameView 范例带偏，输出整坨 GameView 而非 Point；
     *   ② 第 2 步不自带 Point、draw/move 留注释空壳；
     *   ③ 第 3 步画蛇添足用 .apply{} 访问 GameView 的 private 字段。
     * 对策：每步自带可独立编译的类型定义 + 正面写清"本步只做什么" + 方法体给真实实现要求。
     */
    /**
     * [v7.0] 细粒度分步模板。每一步是一个 StepSpec（标题 + 给模型的指令 + 本步必须出现的符号）。
     * 2.6B 一次写 6 个方法必然胡言乱语（实测 @Throws/new/destiny 等乱入），
     * 拆到每步只写 1~2 个方法可显著提升成功率。步数档位：3 快速 / 8 推荐 / 20 极细。
     */
    private data class StepSpec(
        val title: String,
        val instruction: String,
        val required: Set<String>,
        /** true = 本步只输出方法片段，需由 App 合成回骨架后再审查 */
        val incremental: Boolean = false
    )

    // 骨架（所有档位共享的第 1 步）
    private val specSkeleton = StepSpec(
        "类骨架",
        "本步只输出一个 kotlin 代码块，内容只有四部分：" +
            "① import（Context / Canvas / Color / Paint / MotionEvent / SurfaceHolder / SurfaceView）；" +
            "② data class Point(val x: Int, val y: Int)；" +
            "③ enum class Direction { UP, DOWN, LEFT, RIGHT }（必须定义，下一步要用）；" +
            "④ class GameView(context: Context) : SurfaceView(context), SurfaceHolder.Callback, Runnable 的类头，" +
            "以及全部字段：renderThread: Thread?、running: Boolean、paint: Paint、snake: MutableList<Point>、" +
            "direction: Direction、score: Int、food: Point。字段一律 private，类型必须在本步定义或 import。" +
            "不要写任何方法、不要写 init 块、不要写 Activity。类体到字段结束就闭合。" +
            "第一行写 ```kotlin，整个输出控制在 30 行以内。",
        setOf("data class Point", "enum class Direction", "class GameView")
    )

    // 8 步档位的 8 个后续步骤定义（每步只做一件事）
    private val specInit = StepSpec(
        "初始化与线程",
        "本步只输出 GameView 的 init 块与 helper：init 里 holder.addCallback(this)、初始化 paint（颜色/抗锯齿）、food = Point(20, 20)。" +
            "只写 init 这一个块，不要写其他方法。输出一个 kotlin 代码块，只写 init { ... } 的内容。",
        setOf("init"), incremental = true
    )
    private val specSurfaceCreated = StepSpec(
        "surfaceCreated",
        "本步只输出一个方法：override fun surfaceCreated(holder: SurfaceHolder) { ... }。" +
            "方法体置 running=true，若 renderThread 未存活则 start()。回调名必须精确是 surfaceCreated，" +
            "禁止写成 onSurfaceCreated。只输出这一个方法，不要写类声明、import 或其他方法。",
        setOf("surfaceCreated"), incremental = true
    )
    private val specSurfaceChanged = StepSpec(
        "surfaceChanged",
        "本步只输出一个方法：override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) { ... }。" +
            "方法体可留空（官方允许），但签名必须完整正确。只输出这一个方法。",
        setOf("surfaceChanged"), incremental = true
    )
    private val specSurfaceDestroyed = StepSpec(
        "surfaceDestroyed",
        "本步只输出一个方法：override fun surfaceDestroyed(holder: SurfaceHolder) { ... }。" +
            "方法体置 running=false，然后 try { renderThread.join() } catch (_: InterruptedException) {}。" +
            "回调名必须精确是 surfaceDestroyed，禁止写成 onSurfaceDestroyed。只输出这一个方法。",
        setOf("surfaceDestroyed"), incremental = true
    )
    private val specRun = StepSpec(
        "渲染循环",
        // [v7.1] F：绘制方法（draw）已在前几步写好并入骨架，这里直接调用它，
        // 不再留"…绘制…"占位——截图第 6 步就是因 draw 还没生成才写出"// 绘制逻辑占位"。
        "本步只输出一个方法：override fun run()。骨架里已经有绘制方法 draw(canvas, pointSize)，" +
            "方法体直接调用它：while (running) { val canvas = holder.lockCanvas() ?: continue; " +
            "try { draw(canvas, 40f) } finally { holder.unlockCanvasAndPost(canvas) }; Thread.sleep(16) }。" +
            "禁止写\"…绘制…\"占位或注释说明，绘制语句就是真实的一行 draw(canvas, 40f)。" +
            "必须用 holder.lockCanvas() 和 unlockCanvasAndPost()（注意是 unlock 不是 lock），禁止用普通 View 的 onDraw。" +
            "只输出这一个方法，不要写类声明或其他方法。",
        setOf("while (running)", "lockCanvas", "unlockCanvasAndPost", "Thread.sleep", "draw("), incremental = true
    )
    private val specDraw = StepSpec(
        "绘制",
        "本步只输出一个私有方法：private fun draw(canvas: Canvas, pointSize: Float)。" +
            "方法体用 canvas.drawColor 清屏，用 canvas.drawRect 循环画出 snake 里每个 Point（坐标乘以 pointSize），" +
            "用 canvas.drawCircle 画 food，用 canvas.drawText 画 score。每个 Point 都要转成实际像素再画。" +
            // [v7.3] A：明确画字的 Paint 和坐标来源，杜绝模型自造 textPaint/textX/textY。
            "画 score 时只能复用骨架里已有的 paint（不要新建 textPaint/paintText 之类变量），" +
            "坐标直接用数字字面量（如 canvas.drawText(score.toString(), 20f, 60f, paint)），" +
            "禁止使用任何没有用 val/var 声明过的变量。" +
            "run() 会调用这个 draw(canvas, 40f)。只输出这一个方法，禁止空壳或 TODO。",
        setOf("drawRect", "drawCircle", "drawText"), incremental = true
    )
    private val specTouch = StepSpec(
        "触摸控制",
        "本步只输出两个方法：" +
            "① override fun onTouchEvent(event: MotionEvent): Boolean —— 记录按下坐标 ACTION_DOWN、抬起 ACTION_MOVE 时" +
            "比较 dx/dy 判断滑动方向，更新 direction（Direction.UP/DOWN/LEFT/RIGHT），返回 true；" +
            "② private fun moveSnake() —— 根据 direction 算新头坐标 nx/ny，snake.add(0, Point(nx, ny))，" +
            "撞墙或撞自己则重置 snake，否则删尾。两个方法都要真实实现。只输出这两个方法。",
        setOf("onTouchEvent", "moveSnake"), incremental = true
    )
    private val specActivity = StepSpec(
        "界面挂载",
        "本步只生成 MainActivity.kt。GameView 自己管理渲染线程，Activity 不要调用 start()/stop()、" +
            "不要读写它的 private 字段。onCreate 里只做两件事：super.onCreate(savedInstanceState)，" +
            "然后 setContentView(GameView(this))。不要写 .apply{}、不要声明多余变量。" +
            "代码要完整：import android.app.Activity、import android.os.Bundle、class MainActivity : Activity()。" +
            "第一行写 ```kotlin，代码后不要任何解释。",
        setOf("MainActivity", "onCreate", "setContentView")
    )

    // ===== [v7.4] 4 步黄金切分：最适合 2.6B，步数少、上下文连贯 =====
    private val specDataClasses = StepSpec(
        "基础数据类",
        "本步只输出数据类定义，不输出任何 View 或 Activity。" +
            "写出 data class Point(val x: Int, val y: Int) 和 enum class Direction { UP, DOWN, LEFT, RIGHT }。" +
            "不要写 import、不要写 GameView、不要写方法。第一行写 ```kotlin。",
        setOf("data class Point", "enum class Direction")
    )
    private val specViewLifecycle = StepSpec(
        "View骨架与生命周期",
        "本步输出 GameView 的完整骨架（不含 run/draw 与触摸逻辑）。内容依次是：" +
            "① import（Context/Canvas/Color/Paint/MotionEvent/SurfaceHolder/SurfaceView）；" +
            "② data class Point 与 enum class Direction（上一步已给出就照抄，务必和字段名一致）；" +
            "③ class GameView(context: Context) : SurfaceView(context), SurfaceHolder.Callback, Runnable 类头；" +
            "④ 全部 private 字段 renderThread/running/paint/snake/direction/score/food；" +
            "⑤ init 块（holder.addCallback(this)、初始化 paint、food=Point(20,20)）；" +
            "⑥ surfaceCreated（running=true、启动线程）与 surfaceDestroyed（running=false、join 线程）。" +
            "严格模仿系统提示里给出的 SurfaceView 标准模板，只用真实存在的 API，" +
            "禁止发明 colorToColor/toInt 之类不存在的方法。回调名必须精确是 surfaceCreated/surfaceDestroyed，" +
            "不要写 onSurfaceXxx。第一行写 ```kotlin，只输出这一个文件。",
        setOf("class GameView", "surfaceCreated", "surfaceDestroyed", "init")
    )
    private val specCoreLoop = StepSpec(
        "核心循环与绘制",
        "本步只输出两个方法：override fun run() 和 private fun draw(canvas: Canvas, pointSize: Float)。" +
            "run() 用 while (running) { val c = holder.lockCanvas() ?: continue; " +
            "try { draw(c, 40f) } finally { holder.unlockCanvasAndPost(c) }; Thread.sleep(16) }。" +
            "draw() 只负责绘制、不做任何移动计算，严格照抄下面的写法（snake 是 ArrayList<Point>，Point 只有 x/y 两个坐标，" +
            "direction 枚举在本步用不到，Point 绝不能当方向用，禁止发明 toIntPointXOfY/yOfPoint/intToDouble 等辅助函数）：\n" +
            "private fun draw(canvas: Canvas, pointSize: Float) {\n" +
            "  canvas.drawColor(Color.WHITE)\n" +
            "  for (p in snake) { canvas.drawRect(p.x * pointSize, p.y * pointSize, (p.x + 1) * pointSize, (p.y + 1) * pointSize, paint) }\n" +
            "  canvas.drawCircle(food.x * pointSize + pointSize / 2, food.y * pointSize + pointSize / 2, pointSize / 2, paint)\n" +
            "  canvas.drawText(score.toString(), 20f, 60f, paint)\n" +
            "}\n" +
            "坐标直接用 p.x * pointSize 这样的表达式，不要任何变量中转；drawRect 是 5 个参数(左,上,右,下,paint)，" +
            "drawCircle 是 4 个参数(圆心x,圆心y,半径,paint)，都必须带 paint。只输出 run 和 draw 两个方法，" +
            "不要写类声明/import/占位说明。",
        setOf("while (running)", "lockCanvas", "unlockCanvasAndPost", "drawRect", "drawCircle", "drawText"),
        incremental = true
    )

    /**
     * [v7.4] 任务2：SurfaceView 标准模板前置注入（Few-Shot）。
     * 2.6B 总爱发明 colorToColor/toInt 之类不存在的 API，因为它脑子里没有官方骨架。
     * 第 2 步把这段"完美初始化代码"贴进 prompt，明确要求严格模仿、禁止自创 API。
     */
    private val surfaceViewTemplate = """class GameView(context: Context) : SurfaceView(context), SurfaceHolder.Callback, Runnable {
    private val holder: SurfaceHolder = surfaceHolder
    private var running = false
    private var renderThread: Thread? = null
    private val paint = Paint().apply { color = Color.RED; isAntiAlias = true }
    init { holder.addCallback(this) }
    override fun surfaceCreated(h: SurfaceHolder) { running = true; renderThread = Thread(this); renderThread?.start() }
    override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
    override fun surfaceDestroyed(h: SurfaceHolder) { running = false; renderThread?.join() }
}""".trimIndent()

    /** [v7.4] 4 步黄金切分档位：基础数据类 → View骨架与生命周期 → 核心循环 → Activity */
    private val fourStepSpecs = listOf(specDataClasses, specViewLifecycle, specCoreLoop, specActivity)

    // ===== [v12.15.1] 通用游戏 4 步规格：不再写死贪吃蛇 =====
    // 此前所有游戏需求都被蛇管线硬拽成贪吃蛇（真机证据：做俄罗斯方块被审查器打回
    // 「缺 moveSnake/draw 蛇/食物」）。现在只守住「数据层 → SurfaceView 渲染骨架 →
    // 核心玩法循环 → Activity 挂载」的通用结构，类名/玩法由模型按需求自定；
    // 贪吃蛇任务仍走黄金验证过的蛇管线（isSnakeTask 判定）。
    private val genericGameData = StepSpec(
        "游戏数据与状态",
        "本步只输出游戏的数据层：一个 ```kotlin 代码块，内容只含 data class / enum class / object 常量。" +
            "根据任务需求自行设计游戏状态（如棋盘、方块、关卡、得分、方向等），字段与类型完整、" +
            "命名符合 Kotlin 官方规范。不要写任何 Activity、View、方法体或 import。" +
            "第一行写 ```kotlin，30 行以内。",
        setOf("class")
    )
    private val genericGameView = StepSpec(
        "游戏视图骨架",
        "本步输出游戏视图类的骨架（不含核心玩法逻辑）：一个 ```kotlin 代码块，" +
            "包含 import、上一步的数据类（原样沿用，严禁改名）、自定义游戏视图类类头" +
            "（用 class 游戏视图名(context: Context) : SurfaceView(context), SurfaceHolder.Callback, Runnable 的标准写法）、" +
            "全部 private 字段、init 块（holder.addCallback(this)）、" +
            "surfaceCreated（running=true 并启动渲染线程）与 surfaceDestroyed（running=false 并 join 线程）。" +
            "回调名必须精确是 surfaceCreated/surfaceDestroyed，禁止 onSurfaceXxx；" +
            "只用真实存在的 Android API，禁止发明不存在的方法。只输出这一个代码块。",
        setOf("class", "surfacecreated")
    )
    private val genericGamePlay = StepSpec(
        "核心玩法与绘制",
        "本步只输出游戏视图类的核心方法：一个 ```kotlin 代码块，包含：" +
            "① override fun run() —— 标准渲染循环 while (running) { val c = holder.lockCanvas() ?: continue; " +
            "try { update(); draw(c) } finally { holder.unlockCanvasAndPost(c) }; Thread.sleep(16) }；" +
            "② private fun update() —— 按任务需求实现真实玩法逻辑（移动/碰撞/消除/得分等）；" +
            "③ private fun draw(canvas: Canvas) —— 用 canvas.drawColor/drawRect/drawCircle/drawText 真实绘制游戏画面；" +
            "④ override fun onTouchEvent(event: MotionEvent) —— 真实的触摸控制逻辑。" +
            "严格沿用上一步的类名/字段名/类型，方法体必须写真实语句，禁止 TODO/注释空壳。只输出这一个代码块。",
        setOf("run", "lockcanvas", "ontouchevent", "draw")
    )
    private val genericGameActivity = StepSpec(
        "主入口挂载",
        "本步只输出 MainActivity.kt：一个 ```kotlin 代码块，class MainActivity : Activity()，" +
            "onCreate 里只做两件事：super.onCreate(savedInstanceState)，然后 setContentView(前面设计的游戏视图(this))。" +
            "不要 .apply{}、不要读写视图类的 private 字段。import 齐全（android.app.Activity / android.os.Bundle），" +
            "代码完整闭合、可直接编译。第一行写 ```kotlin，代码后不要任何解释。",
        setOf("MainActivity", "onCreate", "setContentView")
    )
    private val genericGameSpecs = listOf(genericGameData, genericGameView, genericGamePlay, genericGameActivity)

    /** [v12.15.1] 当前分步任务是否贪吃蛇类需求（蛇走黄金管线，其余游戏走通用管线） */
    private fun isSnakeTask(): Boolean =
        // [v15.0.24] [清单15] 复用预编译正则，避免每次调用都构造 Regex
        RE_SNAKE_TASK.containsMatchIn(stepTask)

    /** [v12.16.2] 分步固定 4 步：贪吃蛇任务保留原黄金管线，其余一律通用游戏管线 */
    private fun specsForStepCount(count: Int): List<StepSpec> =
        if (isSnakeTask()) fourStepSpecs else genericGameSpecs


    /** [v7.0] 按当前档位生成模板字符串列表；每个模板自动带上"第 X/N 步"前缀 */
    private val stepTemplates: List<String>
        get() {
            // [v12.15] 向导分步优先：需求向导发起时用自己的 4 步模板（数据类→视图→逻辑→主入口）
            val wizard = wizardStepsSpecs
            val specs = when {
                wizard != null -> wizard.map {
                    StepSpec(it.title, it.instruction, emptySet(), incremental = false)
                }
                // [v12.15.1] 非蛇任务走通用游戏管线，不再被贪吃蛇模板硬拽
                else -> specsForStepCount(stepCount)
            }
            return specs.mapIndexed { i, spec ->
                "第 ${i + 1}/${specs.size} 步（${spec.title}）：${spec.instruction}"
            }
        }

    /** [v7.0] 当前档位每步的必须符号（供审查器做内容完整性检查） */
    private val stepRequiredSymbols: List<Set<String>>
        get() {
            val wizard = wizardStepsSpecs
            // [v12.15.1] 向导路径必须给非空泛化符号：留空会落进审查器的内置贪吃蛇契约
            // （真机证据：做俄罗斯方块被硬打回「缺 moveSnake」）。按阶段给通用要求，
            // 走 requiredSymbols 分支后审查器提前 return，永远不碰蛇契约。
            if (wizard != null) return wizard.mapIndexed { i, _ ->
                when (i) {
                    0 -> setOf("class")                 // 第1步：数据类/枚举也是 class 定义
                    1 -> setOf("class")                 // 第2步：视图/组件类结构
                    2 -> setOf("fun")                   // 第3步：必须有真实方法
                    else -> setOf("MainActivity", "onCreate", "setContentView")
                }
            }
            return specsForStepCount(stepCount).map { it.required }
        }

    /** [v7.0] 当前档位各步骤是否为"增量片段"步骤 */
    private val stepIncrementalFlags: List<Boolean>
        get() {
            val wizard = wizardStepsSpecs
            if (wizard != null) return wizard.map { false }
            return specsForStepCount(stepCount).map { it.incremental }
        }

    private fun isIncrementalStep(stage: Int): Boolean =
        stage in 1..stepIncrementalFlags.size && stepIncrementalFlags[stage - 1]

    /**
     * [v6.8] 取上一步已通过的真实代码，拼进下一步 prompt。
     * v6.5 因怕截断而在第 2 步首稿清历史，但 prompt 里只有模板文字，
     * 模型看不到第 1 步生成的实际字段，只能凭文字重新发明——
     * 于是出现 direction 字段在 String/Int/Enum 之间漂移、snakeList 变成只读 List。
     * 修法：把上一步代码显式拼进 prompt（自包含），清历史也不怕丢上下文。
     */
    private fun priorStepCode(forStage: Int): String {
        // [v12.15] 向导分步：把前面所有已通过步骤的完整代码带上（4 步而已，体量小，
        // 完整代码比"契约摘要"更稳，模型不会重新发明字段）
        if (wizardStepsSpecs != null) {
            if (stepCodeLedger.isEmpty()) return ""
            return stepCodeLedger.toSortedMap().values.flatten()
                .joinToString("\n\n") { "```${it.language}\n${it.code}\n```" }
        }
        // [v7.0] 从账本取"契约"而非整段代码滚雪球：
        // 早期步骤带完整代码（定地基），后期步骤只带类头/字段签名/已完成方法名，
        // 避免 20 步时每步都把前面所有代码重复塞进 prompt 导致上下文爆炸。
        if (stepCodeLedger.isEmpty()) return ""
        val allCode = stepCodeLedger.values.flatten().joinToString("\n") { it.code }
        // 提取类头 + 字段声明（契约的地基，所有后续步骤都需要）
        val contract = StringBuilder()
        // [v15.0.24] [清单15] 三个正则改为复用预编译单例，匹配行为不变
        RE_GAME_VIEW_CLASS.find(allCode)?.let {
            contract.append(it.value.trim()).append('\n')
        }
        RE_FIELD_DECL.findAll(allCode).take(20).forEach { contract.append(it.value.trim()).append('\n') }
        // 已完成的方法签名（只签名，不带方法体）
        val doneFuns = RE_DONE_FUN.findAll(allCode)
            .map { it.value.trim() }.distinct().toList()
        if (doneFuns.isNotEmpty()) {
            contract.append("// 已完成的方法（不要重复定义）：\n")
            doneFuns.forEach { contract.append("//   $it\n") }
        }
        val base = contract.toString().trim()
        // 第 1 步后紧跟的步骤带完整骨架（字段命名要有依据）；再往后只带契约
        return if (forStage == 2) {
            val skeleton = stepCodeLedger[1]?.joinToString("\n") { "```${it.language}\n${it.code}\n```" }.orEmpty()
            if (skeleton.isNotBlank()) skeleton else base
        } else base
    }

    /**
     * [v12.16.2] 固定 4 步：第 1 步是数据类，真正骨架在第 2 步（View 骨架与生命周期）。
     */
    private val skeletonStage: Int = 2

    /**
     * [v7.1] A：骨架锁定——返回账本里最新的完整骨架（骨架步存档，增量步骤会不断把
     * 已通过的方法并入其中）。给增量步骤看完整骨架而不是"签名契约"，让模型明确知道
     * 类名/父类/字段/已有方法，避免另起炉灶写 class SnakeView : View。
     * [v7.4] 4 步档：骨架里若没有 data class Point，把第 1 步的数据类前置拼进来，
     * 否则模型审查看不到 Point 定义会误报"未定义类型"。
     */
    private fun fullSkeleton(): String {
        val frame = stepCodeLedger[skeletonStage]?.joinToString("\n") { it.code }?.trim().orEmpty()
        if (frame.isBlank()) return frame
        // [v15.0.24] [清单15] 复用预编译正则，避免分步热路径反复构造
        if (RE_POINT_CLASS.containsMatchIn(frame)) return frame
        val dataPart = stepCodeLedger[1]?.joinToString("\n") { it.code }?.trim().orEmpty()
        return if (dataPart.isBlank()) frame else "$dataPart\n$frame"
    }

    /** [v7.0] 每步审查通过后写入账本，作为后续步骤的契约来源 */
    private fun recordStepCode(stage: Int, text: String) {
        val blocks = CodeBlockParser.parse(text)
        if (blocks.isNotEmpty()) stepCodeLedger[stage] = blocks
    }

    /**
     * [v7.0] 把"本步输出的方法片段"合成回"骨架"，形成一份完整、可独立审查的 GameView.kt。
     * 关键：模型每步只写 1 个方法（2.6B 负担小、不易胡言乱语），但审查与展示必须是完整类，
     * 否则审查器会因"无类声明/未定义"把正确的片段打回。这里用括号配平定位类体闭合 }，
     * 把方法插进去，并按方法名去重（重复步骤不产生重复定义）。
     *
     * @param frame 上一步累积的骨架完整代码（来自账本最新一份）
     * @param stepText 本步模型输出（可能带 ``` 围栏，也可能裸片段）
     * @return 合成后的完整代码；若无法识别方法片段则返回原 frame
     */
    private fun mergeIncrementalStep(frame: String, stepText: String): String {
        if (frame.isBlank()) return stepText
        // 取本步输出里的代码（围栏内优先，否则整段）
        val blocks = CodeBlockParser.parse(stepText)
        val snippet = if (blocks.isNotEmpty()) blocks.joinToString("\n") { it.code }
                      else stepText.replace(Regex("^\\s*```[\\w+#.-]*\\s*"), "").replace(Regex("```\\s*$"), "")
        // 提取方法片段：从 fun 关键字起，括号配平取到方法体结尾 }
        val methodRegex = Regex("""(?:(?:override|private|public|protected)\s+)?fun\s+\w+\s*\([^)]*\)""")
        val methods = mutableListOf<Pair<String, String>>() // name -> 完整方法文本
        for (m in methodRegex.findAll(snippet)) {
            // int 块里可能还有 init { ... }
            val start = m.range.first
            var i = m.range.last + 1
            // 跳过返回类型到第一个 {
            while (i < snippet.length && snippet[i] != '{' && snippet[i] != '\n') i++
            if (i >= snippet.length || snippet[i] != '{') continue
            var depth = 0; var end = -1
            for (j in i until snippet.length) {
                when (snippet[j]) {
                    '{' -> depth++
                    '}' -> { depth--; if (depth == 0) { end = j; break } }
                }
            }
            if (end > i) {
                val full = snippet.substring(start, end + 1).trim()
                val name = Regex("""fun\s+(\w+)""").find(full)?.groupValues?.get(1) ?: continue
                methods += name to full
            }
        }
        // 也处理 init { ... } 块
        val initIdx = snippet.indexOf("init")
        if (initIdx >= 0 && !Regex("""fun\s+init\b""").containsMatchIn(snippet)) {
            var i = initIdx
            while (i < snippet.length && snippet[i] != '{') i++
            if (i < snippet.length) {
                var depth = 0; var end = -1
                for (j in i until snippet.length) {
                    when (snippet[j]) {
                        '{' -> depth++
                        '}' -> { depth--; if (depth == 0) { end = j; break } }
                    }
                }
                if (end > i) methods += "init" to snippet.substring(initIdx, end + 1).trim()
            }
        }
        if (methods.isEmpty()) return frame
        // 定位 GameView 类体的闭合 }
        val classMatch = Regex("""class\s+GameView[^\{]*\{""").find(frame)
            ?: return frame
        var depth = 0; var close = -1
        for (i in classMatch.range.last until frame.length) {
            when (frame[i]) {
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) { close = i; break } }
            }
        }
        if (close < 0) return frame
        // 去重：跳过 frame 里已有同名方法
        val added = methods.filter { (name, _) ->
            val exists = if (name == "init") Regex("""\binit\s*\{""").containsMatchIn(frame)
                         else Regex("""\bfun\s+$name\s*\(""").containsMatchIn(frame)
            !exists
        }
        if (added.isEmpty()) return frame
        val insertion = added.joinToString("\n\n") { (_, code) -> code.prependIndent("    ") }
        return frame.substring(0, close).trimEnd() + "\n\n" + insertion + "\n" + frame.substring(close)
    }

    /** 推进到下一步；模型未通过审查时不允许继续，避免错误层层叠加 */
    private fun startNextStep(firstBubble: String? = null) {
        if (stepStage >= stepTemplates.size) return
        stepStage++
        // [v7.0] 从第 1 步开始新任务时清空代码账本（所有"开始新任务"路径都经此，
        // stepStage 均由 0→1）。点"下一步"推进到 2/3/… 时不清，账本持续累积。
        if (stepStage == 1) stepCodeLedger.clear()
        setStepText(getString(R.string.step_progress, stepStage, stepTemplates.size), nextEnabled = false)
        // [v7.1] A：增量步骤用完整骨架作"只读底座"注入（含类名/父类/字段/已有方法），
        // 并加硬指令禁止另起炉灶写新类。非增量步骤仍用签名契约，避免上下文膨胀。
        val incremental = isIncrementalStep(stepStage)
        val prior = if (incremental) fullSkeleton() else priorStepCode(stepStage)
        val prompt = buildString {
            append(stepTask).append("\n\n").append(stepTemplates[stepStage - 1])
            // [v7.4] 任务2：第 2 步前置注入 SurfaceView 标准模板（Few-Shot）。
            // 明确要求严格模仿生命周期格式，禁止发明 colorToColor/toInt 之类幻觉 API。
            // [v12.15] 向导分步不走贪吃蛇模板（需求无关）
            if (wizardStepsSpecs == null && stepStage == 2) {
                append("\n\n【标准模板——请严格模仿下面这份 SurfaceView 初始化代码的写法与 API，" +
                    "不要自己发明不存在的方法（如 colorToColor / Color.BLACK.toInt() 之类）】\n")
                append("```kotlin\n").append(surfaceViewTemplate).append("\n```\n")
                append("你输出的生命周期方法（init / surfaceCreated / surfaceDestroyed）必须和上面模板" +
                    "用同样的真实 API，只按本步任务补充字段与逻辑。\n")
            }
            if (prior.isNotBlank()) {
                if (incremental) {
                    append("\n\n【已完成的骨架，只读！严禁输出下面的任何 class/package/import，严禁改类名或父类】\n")
                    append("【你只能输出本步要求的一个方法片段：从 override fun 或 private fun 开头，到方法体闭合 } 结束】\n")
                    append("【骨架里已有的方法不要重写，App 会自动把你写的新方法并入对应类】\n")
                } else {
                    append("\n\n【上一步已通过的代码，请严格沿用其中的类名、字段名与类型，不要改名】\n")
                }
                append("```kotlin\n").append(prior).append("\n```")
            }
        }
        val bubble = firstBubble ?: getString(R.string.step_bubble, stepStage, stepTemplates.size)
        sendPrompt(prompt, bubble)
    }

    /** 统一的发送入口：插入用户气泡 + 助手占位气泡，然后跑「生成→审查→打回重写」循环 */
    private fun sendPrompt(promptText: String, bubbleText: String) {
        // [v4.9.5] 并发根因修复：启动新生成前，先停掉上一条生成线。
        // 日志铁证：attempt=3 生成途中插入 len=2 的新生成，两条线并发操作 native
        // 全局状态（g_context/g_batch/current_position）导致 KV 踩踏 SIGSEGV。
        // 双保险：① 置 native 停止标志让旧 generateNextToken 循环尽快退出；
        //        ② cancel 旧协程停止拉取 token；
        //        ③ native 侧全局互斥锁保证即便有重叠，也不会同时操作 KV。
        // 不用 runBlocking 阻塞主线程（有 ANR 风险）——串行化交给 native 锁完成。
        generationJob?.let { old ->
            if (old.isActive) {
                try { engine.requestCancel() } catch (e: Exception) { Log.w(TAG, "pre-send cancel failed", e) }
                old.cancel()
            }
        }
        setGeneratingUi(true)
        acquireWakeLock()
        // [v12.27.0] 新一轮正常生成开始 → 上一轮「应用到原代码」的修正版作废，
        // 否则打包/预览会取到被新代码取代的旧版（排错轮例外：它以应用版为背景代码）。
        val isDebugSend = vm.debugOn.value && vm.devMode.value != DevMode.CHAT
        if (!isDebugSend) {
            when (vm.devMode.value) {
                DevMode.KOTLIN -> appliedKotlin = null
                DevMode.WEB -> appliedHtml = null
                DevMode.CHAT -> Unit
            }
        }
        // [v12.31.0] 模式页归属在「发送瞬间」快照：生成途中用户切到别页，
        // 这一轮的消息仍留在原来的页，不会跑到 Kotlin/Web/闲聊里串味。
        val sendMode = vm.devMode.value
        messages.add(Message(UUID.randomUUID().toString(), bubbleText, true, mode = sendMode))
        lastAssistantMsg.clear()
        messages.add(Message(UUID.randomUUID().toString(), "", false, mode = sendMode))
        val assistantIndex = messages.lastIndex
        publishUi()
        // [v12.35.0] 云端分流：本轮是否走云端在发送瞬间快照，中途改配置不影响在途生成。
        cloudTurn = cloudConfig.isReady
        generationJob = lifecycleScope.launch(Dispatchers.IO) {
            if (cloudTurn) runCloudGeneration(promptText, assistantIndex)
            else runGeneration(promptText, assistantIndex)
        }
    }

    /**
     * [v12.35.0] 云端简化生成链路：OpenAI 兼容流式 → 清洗 → 审查 → 打回重写。
     * 与本地 [runGeneration] 完全独立：不加载 .gguf、不碰 KV/GPU/低内存闸。
     * 复用思考剥离、提示词清洗、CodeReviewer 审查与排错 prompt，保证输出质量与本地一致。
     * 失败就地给友好提示并引导「设置里关闭云端、切回本地」。
     */
    private suspend fun runCloudGeneration(basePrompt: String, assistantIndex: Int) {
        val cfg = cloudConfig
        val provider = cfg.provider
        if (!cfg.isReady || provider == null) {
            withContext(Dispatchers.Main) {
                if (assistantIndex in messages.indices) {
                    messages[assistantIndex] = messages[assistantIndex].copy(
                        content = "☁️ 云端配置不完整，请到「设置 → 云端大模型」检查密钥和模型。",
                        isError = true
                    )
                    publishUi()
                }
                setGeneratingUi(false)
            }
            return
        }
        CrashReporter.crumb(this, "KT_CLOUD_GEN_BEGIN model=${cfg.model} len=${basePrompt.length}")
        var totalTokens = 0
        var firstTokenAt = 0L
        var prevTokenAt = 0L
        var activeMs = 0L
        var finishedNormally = false
        var passed = false
        var finalText = ""
        var finalIsError = false
        var finalIsDraft = false
        val attemptLimit = 2  // 云端按量计费：比本地少一稿，审查打回只重写一次
        var critiqued: String? = null

        // 意图与 system prompt：分类复用本地链路；[v13.8] 云端不加载端侧编码规则
        // （本地靠 DevMode 硬契约 + 黄金范例才产出可编译代码；云端准确率高，用轻量提示词）
        val debugTurn = withContext(Dispatchers.Main) {
            vm.debugOn.value && vm.devMode.value != DevMode.CHAT
        }
        val intent = if (debugTurn) IntentRouter.Intent.CODE
            else if (vm.devMode.value == DevMode.CHAT) IntentRouter.Intent.CHAT
            else IntentRouter.classify(basePrompt, lastIntent).also { lastIntent = it }
        val systemPrompt = when {
            debugTurn -> DebugPrompt.systemFor(vm.devMode.value)
            vm.devMode.value == DevMode.CHAT -> systemPromptFor(vm.devMode.value, false)
            intent == IntentRouter.Intent.GREETING -> IntentRouter.GREETING_PROMPT
            intent == IntentRouter.Intent.CODE -> cloudSystemPromptFor(vm.devMode.value)
            else -> IntentRouter.CHAT_PROMPT
        }

        // [v14.3.0] 多轮上下文：把本页（Kotlin/Web/闲聊）的历史消息带上，云端才知道
        // 「它」指什么。旧实现每轮只发 system+user，闲聊第二句就断片。
        val pageMode = withContext(Dispatchers.Main) {
            messages.getOrNull(assistantIndex)?.mode ?: vm.devMode.value
        }
        val history = CloudHistory.build(withContext(Dispatchers.Main) { messages.toList() }, pageMode)
        if (history.isNotEmpty()) {
            CrashReporter.crumb(this, "KT_CLOUD_HISTORY turns=${history.size} chars=${history.sumOf { it.text.length }}")
        }

        try {
            var attempt = 0
            while (attempt < attemptLimit) {
                attempt++
                val userPrompt = if (critiqued == null) basePrompt else basePrompt + "\n\n【上一稿的问题清单，请针对性重写，输出完整代码】\n" + critiqued
                val buf = StringBuilder()
                // [v15.0.24] token 增量估算：每 chunk 只统计新增正文的字符，避免对每个 chunk
                // 都 buf.toString() 全量重扫的 O(n²)。累加到 cjk/ascii 后用统一公式换算。
                var cjkCount = 0
                var asciiCount = 0
                val temp = if (attempt == 1) 0.6f else 0.8f
                // [v13.5.0] Token 管家额度轮换：请求遇 402/429/欠费类错误时，
                // 标记当前 (服务商,模型) 耗尽，按「当前服务商其它模型 → 其它已填 Key 服务商」
                // 顺序自动切换并重发同一请求，直到有可用模型或池空（保留原错误上屏）。
                var activeCfg = cfg
                while (true) {
                    try {
                CloudApiClient.streamChat(
                    endpoint = activeCfg.effectiveEndpoint,
                    apiKey = activeCfg.trimmedKey,
                    model = activeCfg.model.trim(),
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    // [v15.0.30] Web 带完整 JS 的 HTML 常需 4~6k token，2048 会腰斩导致按键无绑定
                    maxTokens = com.minillama.HtmlContinuation.maxTokensFor(
                        withContext(Dispatchers.Main) { vm.devMode.value } == DevMode.WEB
                    ),
                    temperature = temp,
                    extraHeaders = activeCfg.provider?.extraHeaders ?: emptyMap(),
                    history = history
                ).collect { token ->
                    val now = System.currentTimeMillis()
                    if (firstTokenAt == 0L) firstTokenAt = now
                    if (prevTokenAt > 0L) {
                        val gap = now - prevTokenAt
                        if (gap <= 1500L) activeMs += gap
                    }
                    prevTokenAt = now
                    // [v15.0.20] 不再按「SSE chunk 数」计数（qwen-plus 一个 chunk 含多个字符，
                    // 289 行代码只算成 410 → 严重低估）。改为按累计正文字符数估算 token。
                    buf.append(token)
                    // [v15.0.24] 增量累加字符分类，避免每 chunk 对全文重扫（O(n²)→O(1)/chunk）
                    for (ch in token) {
                        if (com.minillama.CloudApiClient.isCjkChar(ch)) cjkCount++ else asciiCount++
                    }
                    totalTokens = com.minillama.CloudApiClient.estimateTokensFromCounts(cjkCount, asciiCount)
                    val text = buf.toString()
                    if (assistantIndex in messages.indices) {
                        messages[assistantIndex] = messages[assistantIndex].copy(
                            content = text, status = "", draft = false
                        )
                        // [v15.0.20] 实时速度也用「活跃推理时间 activeMs」而非含等待的墙钟，
                        // 口径与完成态一致（旧版墙钟把首字前的 prefill 等待算进去，虚低速度）。
                        val liveSpeed = if (activeMs > 0 && totalTokens > 0)
                            totalTokens * 1000f / activeMs else 0f
                        vm.updateStreamAndLive(
                            messages,
                            com.minillama.LiveInfo(
                                visible = true,
                                text = if (attempt == 1)
                                    getString(R.string.status_generating, totalTokens, "☁️")
                                else
                                    getString(R.string.status_rewriting, attempt, totalTokens, "☁️"),
                                speed = liveSpeed,
                                progress = -1f, tokens = totalTokens
                            )
                        )
                    }
                }
                // [v15.0.20] 服务端若在 usage 帧回报了真实 completion_tokens，以它为准覆盖估算值。
                val usageTokens = com.minillama.CloudApiClient.lastCompletionTokens
                if (usageTokens > 0) totalTokens = usageTokens
                break  // 流式正常完成，跳出额度轮换重试
                    } catch (e: CloudApiClient.CloudApiException) {
                        if (!cfg.rotationEnabled || !QuotaRotator.isQuotaError(e.code, e.message ?: "")) throw e
                        // 标记耗尽并取下一个候选；池空则把原错误抛给上层统一上屏
                        exhaustedStore.mark(activeCfg.providerId, activeCfg.model)
                        val pool = QuotaRotator.buildPoolEx(
                            currentProviderId = activeCfg.providerId,
                            currentModel = activeCfg.model.trim(),
                            keyedKeys = tokenKeys.all(),
                            keyedModels = emptyMap(),
                            exclude = exhaustedStore.excluded()
                        )
                        val next = QuotaRotator.nextCandidate(pool) ?: throw e
                        val fromLabel = "${activeCfg.provider?.name ?: activeCfg.providerId} · ${activeCfg.model}"
                        activeCfg = next.toCloudConfig(cfg.rotationEnabled)
                        buf.append("⚡ $fromLabel 额度不足，已自动切换 → ${next.providerName} · ${next.model}\n\n")
                        // [v13.9] 速度计时重置：切换后的首字/活跃时间从新请求重新起算
                        firstTokenAt = 0L
                        prevTokenAt = 0L
                        CrashReporter.crumb(this, "KT_TOKEN_ROTATE from=$fromLabel to=${next.providerId}:${next.model}")
                        withContext(Dispatchers.Main) {
                            // 切换即生效：同步 VM/持久化，模型胶囊立即显示新模型
                            cloudConfig = activeCfg
                            cloudStore.save(activeCfg)
                            vm.syncCloudConfig(activeCfg)
                            vm.syncModelInfo(
                                "☁️ ${activeCfg.model}",
                                "云端 · ${activeCfg.provider?.name} · ${activeCfg.model}（额度轮换）",
                                ModelStatus.READY, true
                            )
                            if (assistantIndex in messages.indices) {
                                messages[assistantIndex] = messages[assistantIndex].copy(content = buf.toString())
                                publishUi()
                            }
                        }
                    }
                }

                // 清洗：与本地链路同一套（思考剥离 → 提示词泄露 → 幻觉 import → 废话折叠 → 围栏规范化）
                val thinkStripped = ThinkStripper.strip(buf.toString())
                var text = ProseTrimmer.trim(
                    PromptLeakSanitizer.cleanHallucinatedImports(PromptLeakSanitizer.clean(thinkStripped))
                )
                val (normalized, _) = CodeReviewer.normalizeForReview(text)
                text = normalized
                val junk = ProseTrimmer.dropJunkLines(text)
                if (junk.isNotBlank()) text = junk

                // [v15.0.30] Web 截断治本：HTML 未闭合（缺 </html> 或 <script> 没关）时，
                // 自动发一次续写请求补齐事件绑定/结束标签——用户反复点「修复」其实每次都撞同一个
                // token 上限，续写才能真正把半截页面补完整（本地链路早有续写，云端此前缺失）。
                if (withContext(Dispatchers.Main) { vm.devMode.value } == DevMode.WEB &&
                    text.isNotBlank() && !com.minillama.HtmlContinuation.isComplete(text)
                ) {
                    val baseText = text
                    val contPrompt = com.minillama.HtmlContinuation.buildContinuationPrompt(baseText)
                    val contSb = StringBuilder()
                    try {
                        CloudApiClient.streamChat(
                            endpoint = activeCfg.effectiveEndpoint,
                            apiKey = activeCfg.trimmedKey,
                            model = activeCfg.model.trim(),
                            systemPrompt = systemPrompt,
                            userPrompt = contPrompt,
                            maxTokens = 4096,
                            temperature = 0.3f,
                            extraHeaders = activeCfg.provider?.extraHeaders ?: emptyMap(),
                            history = emptyList()
                        ).collect { contSb.append(it) }
                        val contText = ThinkStripper.strip(contSb.toString())
                        val merged = com.minillama.HtmlContinuation.merge(baseText, contText)
                        if (merged.length > baseText.length) {
                            text = merged
                            totalTokens += com.minillama.CloudApiClient.lastCompletionTokens
                            withContext(Dispatchers.Main) {
                                if (assistantIndex in messages.indices) {
                                    messages[assistantIndex] = messages[assistantIndex].copy(
                                        content = text, status = "", draft = false
                                    )
                                    publishUi()
                                }
                            }
                            CrashReporter.crumb(this@MainActivity, "KT_WEB_CONTINUE merged=${text.length}")
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Web 截断续写失败，保留原稿", e)
                    }
                }

                // [v13.9] 云端跳过 CodeReviewer 硬审查：审查规则按端侧契约设计（禁 R/禁 androidx/
                // 单文件），云端准确率高且不再加载编码规则，用同一套审查反而会把优质实现判为
                // 「不合格」打回重写。清洗后直接定稿；可编译兜底保留在打包那一刻的契约快检。
                finalText = text.ifBlank { "云端没有返回内容，请重试。" }
                finalIsError = text.isBlank()
                passed = text.isNotBlank()
                break
            }
            finishedNormally = true
            withContext(Dispatchers.Main) {
                if (assistantIndex in messages.indices) {
                    messages[assistantIndex] = messages[assistantIndex].copy(
                        content = finalText, isError = finalIsError, draft = finalIsDraft
                    )
                    publishUi()
                }
            }
            // [v15.0] 自愈闭环：云端修复完成后自动应用到编辑器
            if (autoApplyDebugResult) applyAutoDebugResultIfNeeded(finalText)
            lastAssistantMsg.clear(); lastAssistantMsg.append(finalText)
        } catch (e: CancellationException) {
            CrashReporter.crumb(this, "KT_CLOUD_GEN_CANCELLED")
            throw e
        } catch (e: CloudApiClient.CloudApiException) {
            Log.w(TAG, "云端生成失败：${e.message}")
            withContext(Dispatchers.Main) {
                if (assistantIndex in messages.indices) {
                    messages[assistantIndex] = messages[assistantIndex].copy(
                        content = "☁️ ${e.message}\n\n如需继续，请到「设置 → 云端大模型」关闭云端，切回本地模型。",
                        isError = true
                    )
                    publishUi()
                }
                Toast.makeText(this@MainActivity, "云端请求失败，可切回本地模型", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            Log.e(TAG, "云端生成异常", e)
            withContext(Dispatchers.Main) {
                if (assistantIndex in messages.indices) {
                    messages[assistantIndex] = messages[assistantIndex].copy(
                        content = "☁️ 云端生成出错：${e.message}\n\n可到「设置 → 云端大模型」关闭云端，切回本地。",
                        isError = true
                    )
                    publishUi()
                }
            }
        } finally {
            // [v13.9] 云端完成状态显示真实平均速度（此前占位符只会显示「☁️ token/s」）
            val cloudAvg = if (activeMs > 0 && totalTokens > 0)
                String.format(java.util.Locale.US, "%.1f", totalTokens * 1000f / activeMs) else "—"
            val status = when {
                !finishedNormally || totalTokens == 0 -> getString(R.string.status_cancelled)
                else -> "已完成 · 共 $totalTokens tokens · 平均 $cloudAvg token/s" +
                    if (passed) " · ✅" else " · ⚠️"
            }
            lifecycleScope.launch(Dispatchers.Main) {
                if (assistantIndex in messages.indices) {
                    messages[assistantIndex] = messages[assistantIndex].copy(status = status)
                    publishUi()
                }
                setGeneratingUi(false)
                releaseWakeLock()
                // [v13.0] 本轮结束：保存对话快照到资料库
                persistCurrentThread()
            }
        }
    }

    /**
     * 生成 + 自我审查 + 打回重写。
     * 第 3 道拦截网：模型输出不直接上屏定稿，先过 [CodeReviewer]；不通过就把问题清单
     * 作为追问发回去让它重写，最多 [maxAttempts] 稿。全程只展示「当前稿」的实时输出，
     * 被拦下的稿会被问题清单替换，避免把废弃 API 当成成品交给用户。
     */
    private suspend fun runGeneration(basePrompt: String, assistantIndex: Int) {
        CrashReporter.crumb(this@MainActivity, "KT_GENERATION_BEGIN len=${basePrompt.length}")
        // [v12.18.3] 低内存闸：12-03 真机证据——模型装载后 availMB 仅 1131（吃掉 3.4GB），
        // 生成开始 48 秒后主线程 native 崩溃（疑似 OpenCL 驱动在内存高压下出错）。
        // 这里在生成前显式标记内存状态：低于临界值记面包屑 + 提示用户（不拦截生成，
        // 让用户自行决定关后台或继续赌一把），面包屑供崩溃后归因。
        try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val mi = android.app.ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val availMB = mi.availMem / 1048576
            if (availMB < 900) {
                CrashReporter.crumb(this@MainActivity, "KT_LOW_MEMORY_BEFORE_GEN availMB=$availMB")
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        "⚠️ 可用内存偏低（${availMB}MB），生成中崩溃风险高。建议先关闭后台大应用，或换更小的量化模型",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        } catch (_: Throwable) { }
        var totalTokens = 0
        var firstTokenTime = 0L
        var lastTokenTime = 0L
        // [v6.8] 活跃推理时间：相邻 token 间隔 > 500ms 视为切后台冻结，不计入分母。
        // 之前用 lastTokenTime - firstTokenTime 的墙钟跨度，后台冻结 10 分钟也算进去，
        // 330 tokens 显示 0.2 token/s，严重误导。
        var activeElapsedMs = 0L
        var prevTokenTime = 0L
        var everPaused = false
        var finishedNormally = false
        var passed = false
        var attemptsUsed = 0
        var finalText = ""
        var finalIsError = false
        /** [v12.29.0] 定稿是「审查未通过草稿」：代码照留，但气泡标注未通过并提供排错入口 */
        var finalIsDraft = false
        var lastTruncated = false
        // [v6.4] 是否真正跑过代码审查。声明在 try 外，finally 才能用来挑状态行文案
        var reviewed = false
        // [v6.5] 本次生成对应的步号快照：即使生成过程中开关/清空把 stepStage 改了，
        // 顶栏也只会显示「第 1/3 步」，不会出现「第 0/3 步」这种诡异数字。
        val (stepOn, stageSnapshot) = withContext(Dispatchers.Main) {
            (vm.stepOn.value && vm.devMode.value == DevMode.KOTLIN) to
                stepStage.coerceIn(1, stepTemplates.size)
        }
        // [v12.27.0] 本轮是否为排错子模式：决定 system prompt（资深排错专家）、跳过审查、
        // 放宽 prediction 与看门狗。打开发送后即快照固定，中途切开关不影响本轮。
        val debugTurn = withContext(Dispatchers.Main) {
            vm.debugOn.value && vm.devMode.value != DevMode.CHAT
        }
        /** [v12.29.0] 最近一次「被审查拦下的完整草稿」视图：重写途中点停止时还回气泡 */
        var lastRejectedView: String? = null
        try {
            // 联网搜索：编程模式只对首轮有意义；聊天模式对所有实时类问题开放。
            // [v12.27.0] 排错轮不联网：报错日志拿去搜只会把无关网页塞进本来就紧的上下文。
            var prompt0 = basePrompt
            val searchOn = withContext(Dispatchers.Main) { vm.searchOn.value } && !debugTurn
            if (vm.devMode.value == DevMode.CHAT) {
                // [v6.7] 纯时间问题直接用设备时钟回答，不必联网（System Prompt 已注入当前时间）
                val sq = if (searchOn && !SearchHelper.isTimeQuery(basePrompt) &&
                    SearchHelper.shouldSearchChat(basePrompt)
                ) SearchHelper.searchableQuery(basePrompt) else null
                if (sq != null) {
                    withContext(Dispatchers.Main) { setModelText(getString(R.string.searching)) }
                    val hits = SearchHelper.searchWeb(sq)
                    attachSources(assistantIndex, hits)
                    val ctx = SearchHelper.formatChatContext(hits)
                    prompt0 = if (ctx.isNotBlank()) ctx + basePrompt
                    else "【联网搜索没有返回可用结果】请如实说明没查到，不要编造。" +
                        "如果问题可以靠常识或已有知识回答，就直接回答并说明未经联网核实。\n\n" + basePrompt
                    withContext(Dispatchers.Main) { setModelText(modelInfoText) }
                }
            } else if (searchOn && stageSnapshot <= 1 && SearchHelper.shouldSearch(basePrompt)) {
                withContext(Dispatchers.Main) { setModelText(getString(R.string.searching)) }
                val hits = SearchHelper.search(basePrompt)
                attachSources(assistantIndex, hits)
                val ctx = SearchHelper.formatContext(hits)
                if (ctx.isNotBlank()) prompt0 = ctx + basePrompt
                withContext(Dispatchers.Main) { setModelText(modelInfoText) }
            }

            // v4.2 意图路由：只有编程需求才注入代码 System Prompt。
            // 问候/闲聊切轻量提示词，模型自然回复，不再"你好吐代码"。
            // [v6.3] 聊天模式：恒按闲聊处理，不做代码意图识别——用户说"写一首诗"
            // 也不该被塞进 Kotlin 提示词与代码审查。
            val intent: IntentRouter.Intent
            if (debugTurn) {
                // [v12.27.0] 排错轮恒按代码意图走：报错日志里出现「你好」「怎么」也不能被
                // 路由成闲聊提示词，否则排错专家身份瞬间丢失。
                intent = IntentRouter.Intent.CODE
            } else if (vm.devMode.value == DevMode.CHAT) {
                intent = IntentRouter.Intent.CHAT
            } else {
                intent = IntentRouter.classify(basePrompt, lastIntent)
                lastIntent = intent
            }
            val wantedPrompt = when {
                // [v12.27.0] 排错轮：把 system prompt 换成「资深排错专家」（短提示词，
                // 切过去只需 1~2 秒）。native 历史会随前缀变化被清空，因此【背景代码】已经
                // 由 DebugPrompt.build 随用户消息带过去了；UI 侧历史一条不删。
                debugTurn -> com.minillama.DebugPrompt.systemFor(vm.devMode.value)
                vm.devMode.value == DevMode.CHAT -> systemPromptFor(vm.devMode.value, stepOn)
                intent == IntentRouter.Intent.GREETING -> IntentRouter.GREETING_PROMPT
                intent == IntentRouter.Intent.CODE     -> systemPromptFor(vm.devMode.value, stepOn)
                else -> IntentRouter.CHAT_PROMPT
            }
            // [v12.24] 单模型：聊天/编程共用同一个 Qwen，不再按意图热切换模型。
            // [v8.0 B2] !systemPromptApplied：加载阶段只记录待用 system prompt（未 decode），
            // 首次发送时必须真正注入一次（否则 native 里没有 system，模型行为失控）。
            // 这次 decode 与首个 user prompt 合并——加载阶段因此省掉 10~30 秒 prefill。
            // [v12.18.8] 预热进行中不重复注入：预热调用的正是同一个 sp，重复调用会
            // 在 native 队列里 MISS 再算一遍（双倍 prefill）。下方发送前会等预热完成。
            if ((wantedPrompt != activeSystemPrompt || !systemPromptApplied) &&
                !systemPromptPrewarming
            ) {
                Log.i(TAG, "意图路由：$intent → 注入 System Prompt（applied=$systemPromptApplied, native 前缀 MISS 重算 KV）")
                try {
                    systemPromptOpGen++   // [v12.18.8] 取消在途预热提交
                    engine.switchSystemPrompt(wantedPrompt)
                    activeSystemPrompt = wantedPrompt
                    systemPromptSet = true
                    systemPromptApplied = true
                } catch (e: Exception) {
                    Log.w(TAG, "切换意图提示词失败（沿用当前提示词）", e)
                }
            }

            // [v6.5] 按用户要求把代码意图的生成上限提到 2048：原来 1280 对完整 GameView
            // 偏紧。native 侧 effective_predict = min(n_predict, room) 会按剩余上下文钳制，
            // 上限给足不会越过 n_ctx；真正决定能不能写完的是 system 长度（本轮已瘦身）。
            val predictLength = when {
                // [v12.26.1] 闲聊允许输出完整代码块：上限从 640 提到 2048，否则一段 Kotlin/HTML
                // 改稿几十行就写不完；闲聊日常问答用不满，native 按剩余上下文钳制不吃额外开销。
                vm.devMode.value == DevMode.CHAT -> 2048
                // [v12.27.0] 排错轮要给整份文件 + 一句原因，2048 才够；打回重写被关掉（见 attemptLimit）
                debugTurn -> 2048
                intent == IntentRouter.Intent.GREETING || intent == IntentRouter.Intent.CHAT -> 384
                else -> 2048
            }
            var critique: String? = null
            // [v6.5] 断点续写：本稿被截断时，把已生成代码存下来，下一稿让模型紧接着写，
            // 绝不再原样重发 prompt（原样重发只会得到同样长度的半截代码）。
            var continuationBase: String? = null

            // [v6.8] 分步第 2 步要写 6 个方法，3 稿根本不够（常被语言隔离/敷衍闸/审查各吃掉一稿）。
            // 第 2 步给 5 稿，其余保持 3 稿。膨胀的稿数靠"截断续写不重复生成"消化，不会线性变慢。
            // [v12.27.0] 排错轮只生成一稿：审查/敷衍闸全部跳过（见下方 debugTurn 分支），
            // 重写只会把一处小修拖成三倍等待，还可能把正确的修正稿改坏。
            val attemptLimit = when {
                debugTurn -> 1
                stepOn && stageSnapshot == 2 -> 5
                else -> maxAttempts
            }
            while (attemptsUsed < attemptLimit) {
                attemptsUsed++
                // 逐稿升温：第 1 稿 0.6（稳定），第 2 稿 0.75，第 3 稿 0.95。
                // 低温一旦锁死在单 token 循环，必须换分布才能跳出来。
                val temp = when (attemptsUsed) {
                    1 -> 0.6f
                    2 -> 0.75f
                    else -> 0.95f
                }
                try {
                    engine.setGenerationTemp(temp)
                } catch (e: Exception) {
                    Log.w(TAG, "设置温度失败（忽略）", e)
                }
                // [v6.2] 重写轮先瘦身历史：原实现把 critique 直接追加进历史——
                // system few-shot + 前几步对话 + 历次旧稿/旧 critique 滚雪球
                //（实测第 2 步第 3 稿时历史已 ~3700 tokens），而 llama.cpp 会把
                // n_ctx 钳到模型训练值（MiniCPM5=4096），每稿只剩 ~360 tokens
                // 生成空间 → 完整 GameView 刚写一半就撞墙截断，3 稿全废。
                // [v6.3] 扩展到分步第 2/3 步的每一稿：三步模板每步都自带类型定义，
                // prompt 本身自包含，清历史安全；这样每稿生成空间都恢复到 ~2200 tokens。
                // 清历史后模型看不到原始需求，因此 critique 必须拼上 prompt0 做成自包含。
                // [v6.4] 清历史不再局限于分步：任何重写轮（critique != null）或上一稿
                // 已截断，都从干净上下文重开。非分步场景原先只把 critique 追加进历史，
                // system few-shot + 历次旧稿/旧 critique 滚雪球，每稿可用空间递减，
                // 3 稿全撞墙截断，用户永远拿不到完整代码。
                // [v6.8] 去掉 `stepOn && stageSnapshot >= 2` 这条强制清历史：
                // 第 2 步首稿现在需要从历史里看到第 1 步的真实骨架（startNextStep 也已
                // 把代码拼进 prompt），不再清。只有重写轮/截断续写才清，防止旧稿滚雪球。
                // [v12.15] 需求向导发起的首稿：forceCleanNext 强制重置上下文（第三模块 2），
                // 清空前一轮无用 KV，保证绝对干净；仅首稿生效，重写轮行为不变。
                val freshCtx = intent == IntentRouter.Intent.CODE &&
                    (forceCleanNext || critique != null || lastTruncated)
                if (forceCleanNext && attemptsUsed == 1) forceCleanNext = false
                val prompt = if (continuationBase != null) {
                    // [v6.5] 断点续写优先：清历史后，把「已生成代码尾部 + 接着写」自包含重建。
                    try {
                        systemPromptOpGen++   // [v12.18.8] 取消在途预热提交
                        engine.resetConversation(wantedPrompt)
                        activeSystemPrompt = wantedPrompt
                        systemPromptSet = true
                        systemPromptApplied = true   // [v8.0 B2] 已真正注入
                        Log.i(TAG, "第 ${stageSnapshot} 步/第 $attemptsUsed 稿：断点续写 base=${continuationBase.length} 字符")
                    } catch (e: Exception) {
                        Log.w(TAG, "续写前重置上下文失败（沿用现有历史）", e)
                    }
                    buildContinuationPrompt(continuationBase)
                } else if (freshCtx) {
                    try {
                        systemPromptOpGen++   // [v12.18.8] 取消在途预热提交
                        engine.resetConversation(wantedPrompt)
                        activeSystemPrompt = wantedPrompt
                        systemPromptSet = true
                        systemPromptApplied = true   // [v8.0 B2] 已真正注入
                        Log.i(TAG, "第 ${stageSnapshot} 步/第 $attemptsUsed 稿：已重置上下文，prompt 自包含")
                    } catch (e: Exception) {
                        Log.w(TAG, "重置上下文失败（沿用现有历史）", e)
                    }
                    if (critique != null) prompt0 + "\n\n" + critique else prompt0
                } else if (critique != null) {
                    // 非分步的重写轮：沿用历史，只发批评意见
                    critique
                } else prompt0
                val buf = StringBuilder()
                var attemptTokens = 0
                // [v6.6] 本稿是否被"整稿无代码块"看门狗提前掐断，用于如实标注截断原因
                var watchdogFired = false

                // v4.4 语言硬隔离：全流逐 token 扫描（不再只看前 24 字符——
                // 模型先写一句中文废话再吐 import pygame 的情况必须当场抓住）
                // [v12.27.0] 排错轮不扫：模型会引用报错日志原文（可能含 print(/<script> 等），
                // 被误判成"错误语言"就会把正确的修正稿整段清空，比不拦更糟。
                val guard = if (intent == IntentRouter.Intent.CODE && !debugTurn)
                    LanguageGuard.forMode(vm.devMode.value) else LanguageGuard.chatGuard()
                var langViolation: LanguageGuard.Violation? = null
                // [v15.0.24] 性能：guard/watchdog 原每 token 对整段 buf 做 strip()+正则+contains
                // （O(n²)，2048 token 越生成越卡）。改为每 4 token 做一次完整检查，中间 token
                // 复用上次判定：违规是子串匹配、只会累积不会消失，最多延迟 3 token 掐断，安全等价。
                var guardCheckable = ""
                var guardHit: LanguageGuard.Violation? = null
                var guardInsideThink = false
                var guardTick = 0

                // takeWhile 返回 false 会向上游取消 flow（拉模式），native 立即停发 token，
                // 状态自动回到 ModelReady——比抛异常干净，不污染引擎状态机。
                CrashReporter.crumb(this@MainActivity, "KT_SEND_PROMPT attempt=$attemptsUsed len=${prompt.length}")
                val sentAt = System.currentTimeMillis()
                // [v12.18.8] system prompt 后台预热进行中：等它完成再发。预热期间引擎
                // 状态是 ProcessingSystemPrompt，sendUserPrompt 会直接被拒（discarded）。
                // 等待时把提示给出来，避免看起来像卡死；超时后照常走下面的注入兜底。
                if (systemPromptPrewarming) {
                    val prewaitStart = System.currentTimeMillis()
                    withContext(Dispatchers.Main) {
                        vm.syncInputHint("上下文预热中…（首条消息排队等待）")
                    }
                    while (systemPromptPrewarming && System.currentTimeMillis() - prewaitStart < 120_000) {
                        kotlinx.coroutines.delay(400)
                    }
                    withContext(Dispatchers.Main) {
                        vm.syncInputHint(getString(R.string.hint_thinking))
                    }
                    CrashReporter.crumb(this@MainActivity, "KT_SEND_WAIT_PREWARM ms=${System.currentTimeMillis() - prewaitStart}")
                }
                val wrappedPrompt = prompt
                CrashReporter.crumb(this@MainActivity, "KT_FEWSHOT mode=${vm.devMode.value} inSystem=true len=${prompt.length}")
                // [v12.18.7] B：prefill 期间给明确反馈——首 token 前模型在把整段上下文算进
                // KV cache（纯 CPU 上可能数十秒），不提示会像"卡死"。token 数为粗估值
                // （中文≈1 token/字、英文≈1/4，取 1/2 折中），首 token 到达后即被速度文案覆盖。
                vm.syncLive(com.minillama.LiveInfo(
                    visible = true,
                    text = "正在处理上下文（约 ${prompt.length / 2} tokens），马上出第一个字…",
                    speed = 0f, progress = -1f, tokens = 0
                ))
                // [v5.9] sendUserPrompt 要求引擎状态必须是 ModelReady；换旧生成线时
                // old.cancel() 的收尾（native 锁释放 + 状态复位）是异步的，极端情况下
                // 新 prompt 进来时状态还没拨回来 → "User prompt discarded due to: ..."。
                // 稍等片刻重试一次即可自愈；仍失败则按原样抛给上层展示。
                val sendFlow = try {
                    engine.sendUserPrompt(wrappedPrompt, predictLength)
                } catch (e: IllegalStateException) {
                    if (e.message?.contains("discarded") != true) throw e
                    Log.w(TAG, "引擎尚未就绪（上一轮收尾中），400ms 后重试", e)
                    delay(400)
                    engine.sendUserPrompt(wrappedPrompt, predictLength)
                }
                sendFlow
                    .takeWhile { token ->
                        // [v15.0.24] 性能：守卫/watchdog 每 token 对整段 buf 做 strip()+正则+contains
                        // （O(n²)）。改为每 4 token 做一次完整扫描，中间 token 复用缓存结果。
                        // 违规模式是子串、只会累积不会消失，最多延迟 3 token 掐断，语义等价。
                        // [v12.11] 思考型模型适配：守卫与 watchdog 都只看剥离 <think> 后的正文，
                        // 思考里的代码特征/无围栏不再触发语言硬隔离或整稿掐断
                        if (guardTick % 4 == 0) {
                            val full = buf.toString()
                            guardCheckable = ThinkStripper.strip(full)
                            guardHit = guard.check(guardCheckable)
                            guardInsideThink = ThinkStripper.insideThink(full)
                        }
                        guardTick++
                        if (guardHit != null) { langViolation = guardHit; return@takeWhile false }
                        // [v6.0] 无围栏 watchdog：代码意图下已输出一大段还没有出现 ```，
                        // 基本可以断定整稿都是文字解释——提前取消本稿，省下剩余预算。
                        // [v6.6] 修致命误杀：v6.1 起用 CodeBlockParser.parse().isEmpty() 判定，
                        // 而 parse 只认「成对闭合」的围栏。模型只要先写 ```kotlin 再往下写，
                        // 在写完 120 token 时围栏必然还没闭合 → parse 为空 → 每稿都被掐在
                        // 第 120 个 token（真机 3 稿共 360 token、代码永远停在半截）。
                        // 判据改为「整稿连开围栏都没有」：围栏一旦打开就必须让它写完。
                        // [v7.0] 细粒度增量步骤本来就只输出一个方法（常无围栏），
                        // 不能用"200 token 还没围栏"判敷衍——放宽到 600 免受误杀。
                        // [v12.11] 思考段内（<think> 未闭合）跳过 watchdog：思考可能长达
                        // 数百 token，Nanbeige 实测在思考阶段就被掐断整稿。
                        val watchThreshold = when {
                            // [v12.27.0] 排错轮先写一句话原因再开围栏，200 token 可能刚好卡住，
                            // 放宽到 700（仍能拦住"整稿纯文字"的敷衍输出）
                            debugTurn -> 700
                            stepOn && isIncrementalStep(stageSnapshot) -> 600
                            else -> 200
                        }
                        if (intent == IntentRouter.Intent.CODE &&
                            attemptTokens >= watchThreshold &&
                            !guardCheckable.contains("```") &&
                            !guardInsideThink
                        ) {
                            watchdogFired = true
                            Log.i(TAG, "无代码块 watchdog：$attemptTokens tokens 仍没有开围栏，提前截断本稿")
                            return@takeWhile false
                        }
                        true
                    }
                    .collect { token ->
                    val now = System.currentTimeMillis()
                    if (firstTokenTime == 0L) {
                        firstTokenTime = now
                        // [v12.18.7] 首字耗时面包屑：SEND_PROMPT → 第一个 token 的间隔即
                        // prefill 耗时，量化"第一个字出得慢"到底慢在哪、优化是否生效
                        if (sentAt > 0) CrashReporter.crumb(
                            this@MainActivity, "KT_FIRST_TOKEN waitMs=${now - sentAt} attempt=$attemptsUsed"
                        )
                    }
                    lastTokenTime = now
                    // [v6.8] 只累加"真实在解码"的时间：间隔 > 500ms 说明切后台被冻结，跳过
                    if (prevTokenTime > 0L) {
                        val gap = now - prevTokenTime
                        if (gap <= 500L) activeElapsedMs += gap else everPaused = true
                    }
                    prevTokenTime = now
                    attemptTokens++
                    totalTokens++
                    // [v12.17.9] 生成途中每 64 token 记一次内存面包屑：进程若在生成中被系统杀，
                    // 死亡前的内存曲线（availMB 是否持续下探）是判断 LMK/OOM 的唯一线索
                    if (totalTokens % 64 == 0) {
                        CrashReporter.crumb(this@MainActivity, "KT_GEN_TICK tokens=$totalTokens attempt=$attemptsUsed")
                    }
                    buf.append(token)
                    // 速度按活跃推理时间算，排除后台冻结与稿间等待
                    val elapsed = activeElapsedMs.coerceAtLeast(1)
                    val speed = totalTokens * 1000f / elapsed
                    val text = buf.toString()
                    // [v10.0 核心] 流式节流：先改业务真源，再按 80ms 节流发布给 Compose。
                    // 旧实现每 token 都 notifyItemChanged → 全量重建气泡 → 闪烁；
                    // 新实现节流 + Compose key 稳定重组，代码框不再闪。
                    if (assistantIndex in messages.indices) {
                        messages[assistantIndex] = messages[assistantIndex].copy(
                            content = text,
                            status = "",   // 生成中不写气泡状态，避免跳动
                            draft = false  // [v12.29.0] 新一稿开始吐字即不再是草稿态
                        )
                        val liveText = if (attemptsUsed == 1)
                            getString(R.string.status_generating, attemptTokens, String.format(Locale.US, "%.1f", speed))
                        else
                            getString(R.string.status_rewriting, attemptsUsed, attemptTokens, String.format(Locale.US, "%.1f", speed))
                        // [v11.2] 代码正文 + 状态胶囊合并节流发布。
                        // 旧实现每 token 都 lifecycleScope.launch 切主线程更新 live，
                        // 3~4 token/s 时每秒多次协程调度；合并后一次 StateFlow 赋值搞定，无协程开销。
                        vm.updateStreamAndLive(
                            messages,
                            com.minillama.LiveInfo(
                                visible = true, text = liveText, speed = speed,
                                progress = -1f, tokens = attemptTokens
                            )
                        )
                    }
                }

                // 语言硬隔离触发：清 KV + 重新注入 system（回到 v4.6 稳定行为）
                val violation = langViolation
                if (violation != null) {
                    Log.w(TAG, "语言硬隔离触发：命中特征「${violation.found}」，清 KV 重写")
                    try {
                        systemPromptOpGen++   // [v12.18.8] 取消在途预热提交
                        engine.resetConversation(activeSystemPrompt ?: systemPromptFor(vm.devMode.value))
                        systemPromptApplied = true   // [v8.0 B2] 已真正注入
                    } catch (e: Exception) {
                        Log.w(TAG, "隔离后清 KV 失败", e)
                    }
                    if (attemptsUsed < attemptLimit) {
                        withContext(Dispatchers.Main) {
                            if (assistantIndex in messages.indices) {
                                messages[assistantIndex] = messages[assistantIndex].copy(
                                    content = if (intent == IntentRouter.Intent.CODE) {
                                        val target = when (vm.devMode.value) {
                                            DevMode.WEB -> "单文件 HTML"
                                            DevMode.KOTLIN -> "Kotlin"
                                            DevMode.CHAT -> "中文"
                                        }
                                        "检测到语言错误（命中：${violation.found}），已清空并重新生成，请用 $target 重写"
                                    } else
                                        "检测到语言错误（命中：${violation.found}），已清空并重新生成，请用中文自然回答",
                                    status = "",
                                    isError = true
                                )
                                publishUi()
                            }
                        }
                        critique = violation.correction
                        continue
                    } else {
                        finalText = "⚠️ 连续 $attemptLimit 稿输出错误语言（${violation.found}），已停止重试。\n修正指令：${violation.correction}"
                        finalIsError = true
                        passed = false
                        break
                    }
                }

                CrashReporter.crumb(this@MainActivity, "KT_GENERATION_DONE attempt=$attemptsUsed tokens=$attemptTokens")
                // v4.2 第 5 道拦截网：把模型抄进注释的 System Prompt 规则原话洗掉，
                // 清洗发生在审查之前，审查器看到的已是干净文本。
                // [v12.11] 思考型模型：审查/清洗链只看剥离 <think> 后的正文，
                // 思考推理文字不进审查器（否则被当"无代码块/废话"打回）。
                // 思考内容仍保留在 buf 里，气泡 UI 会折叠展示。
                val thinkStrippedBuf = ThinkStripper.strip(buf.toString())
                // v4.3 废话清洗：代码块外纯文本 >2 行自动折叠，只留代码区。
                // v4.9.9：先洗提示词泄露，再删幻觉 import（kotlin.data.reactive 之类
                // 不存在的包），最后折叠废话。清洗顺序：越"硬"的错误越早删。
                var text = ProseTrimmer.trim(
                    PromptLeakSanitizer.cleanHallucinatedImports(
                        PromptLeakSanitizer.clean(thinkStrippedBuf)
                    )
                )
                // [v6.5] 若本稿是断点续写，把片段拼回已生成代码，得到完整文件再审查
                if (continuationBase != null) {
                    text = mergeContinuation(continuationBase, text)
                    continuationBase = null
                }
                // [v6.9] 审查前机械规范化：奇数围栏但尾段代码花括号已配平时补上结尾 ```。
                // 截图 v6.8 的第 1 步骨架写完了、只差一个围栏，却被判"代码块未写完"三稿全废；
                // 这类纯格式残缺零语义风险，绝不该占用生成稿数。放在续写判定之前，
                // 让"补完围栏就完整"的稿子直接进入审查，不再触发断点续写。
                val (normalizedText, normalizeCount) = CodeReviewer.normalizeForReview(text)
                if (normalizeCount > 0) {
                    Log.i(TAG, "审查前规范化：修复 $normalizeCount 处（围栏补全/机械修正）")
                    text = normalizedText
                }
                // [v7.2] 方案1：删代码块内孤立字面量（裸 null/true/数字/裸字符串），
                // 这类幻觉 token 不是合法语句，绝不能进账本骨架。
                val junkCleaned = ProseTrimmer.dropJunkLines(text)
                if (junkCleaned != text) {
                    Log.i(TAG, "清洗：删掉代码块内孤立字面量垃圾行")
                    text = junkCleaned
                }
                // [v7.2] 方案2：骨架步（第1步）若多写了 init 块，机械剥离——
                // specInit 本就负责写 init（含 paint 初始化），剥掉不丢逻辑。
                if (stepOn && stageSnapshot == 1) {
                    val initStripped = ProseTrimmer.stripSkeletonInit(text)
                    if (initStripped != text) {
                        Log.i(TAG, "清洗：骨架步剥离多余的 init 块")
                        text = initStripped
                    }
                }
                // [v7.0] 细粒度分步：增量步骤只输出一个方法片段，必须从账本取骨架合成回
                // 完整 GameView.kt 再审——否则审查器看到"没有类声明"必然打回。
                // 骨架放在账本第 1 步。合成后重新规范化一次（补齐围栏）。
                // [v7.1] B：合成前留存本步原始输出——换类名/换父类/占位的证据会在
                // mergeIncrementalStep 并入骨架时被洗掉，跑偏硬闸必须审这份原始片段。
                // [v7.5] A1：非分步也跑跑偏硬闸——此时没有合成，完整输出本身就是 rawSnippet。
                val rawSnippetBeforeMerge = if (!stepOn) text
                                            else if (isIncrementalStep(stageSnapshot)) text else ""
                if (stepOn && isIncrementalStep(stageSnapshot)) {
                    // [v7.4] 骨架步号随档位变化（4 步档在第 2 步）；fullSkeleton() 对 4 步档
                    // 还会把第 1 步数据类前置拼进来，保证合成的完整文件含 Point 定义。
                    val frame = fullSkeleton()
                    if (frame.isNotBlank()) {
                        val merged = mergeIncrementalStep(frame, text)
                        if (merged.length > frame.length) {
                            Log.i(TAG, "细步合成：第 $stageSnapshot 步的方法已并入骨架（${frame.length}→${merged.length}）")
                            text = "```kotlin\n$merged\n```"
                        } else {
                            Log.w(TAG, "细步合成：第 $stageSnapshot 步未识别出方法片段，保留本稿原样")
                        }
                    }
                }
                // native 侧埋点：1=正常 EOG，2=达到预算，3=解码失败，0=未知。
                // 只有 1 才算模型自己写完了；其余一律按"截断"处理，绝不放行。
                val stopReason = try { engine.lastStopReason() } catch (e: Exception) { 0 }
                val truncated = stopReason != 1
                lastTruncated = truncated
                Log.i(TAG, "第 $attemptsUsed 稿结束：stopReason=$stopReason, chars=${text.length}")
                if (truncated) {
                    val why = when {
                        watchdogFired -> "整稿没有代码块（看门狗提前结束）"
                        stopReason == 2 -> "预算用尽"
                        stopReason == 3 -> "解码失败"
                        stopReason == 4 -> "退化复读（同一 token/字符死循环）"
                        else -> "未知"
                    }
                    Log.w(TAG, "检测到输出截断（stopReason=$stopReason/$why, temp=$temp），将打回重写")
                }
                // [v6.5] 断点续写：截断时绝不原样重发（否则只会得到同样长度的半截）。
                // 把已生成代码存为 continuationBase，下一稿 prompt 变成
                // 「你刚才写到了 X 这里断了，请紧接着这里继续往下写，直到把整个类写完」。
                // [v6.6] 看门狗掐断的稿子没有可用代码，不进入续写分支。
                // [v6.9] 结构已配平的代码不该续写：补个围栏就完整了，续写反而会
                // 让模型在类后面又追加一个 GameView / Activity，制造重复声明。
                val codeStructurallyDone = CodeReviewer.isCodeStructurallyComplete(text)
                if (!watchdogFired && truncated && !codeStructurallyDone &&
                    intent == IntentRouter.Intent.CODE && attemptsUsed < attemptLimit
                ) {
                    val partial = lastCodePayload(text)
                    if (partial != null && partial.length >= 80) {
                        continuationBase = partial
                        Log.i(TAG, "截断续写：累积 ${partial.length} 字符，下一稿从断点接着写")
                        withContext(Dispatchers.Main) {
                            if (assistantIndex in messages.indices) {
                                messages[assistantIndex] = messages[assistantIndex].copy(
                                    content = getString(R.string.status_continuing, partial.length),
                                    status = ""
                                )
                                publishUi()
                            }
                        }
                        critique = null
                        continue
                    }
                }
                // [v12.27.0] 排错轮：跳过敷衍闸与 CodeReviewer，清洗后直接定稿。
                // 理由：修正稿本身就是"一句话原因 + 整份文件"，过闸只会因为格式细节打回；
                // 用户拿到的是可读、可应用的代码，编译成败由端侧真编译兜底，比让小模型重写更可靠。
                if (debugTurn) {
                    finalText = text
                    passed = text.isNotBlank()
                    finalIsError = text.isBlank()
                    if (text.isBlank()) finalText = "排错没有产出内容，请把报错日志再贴一次（或点「🐞 排错」重新开一轮）"
                    // [v12.27.0] 新一轮修正稿就是最新代码：丢掉上一版「应用到原代码」的缓存，
                    // 否则连续排错时【背景代码】会一直取到上一轮修好的旧版。
                    appliedKotlin = null
                    appliedHtml = null
                    Log.i(TAG, "排错轮：跳过质量闸/审查，直接定稿（${text.length} 字符）")
                    break
                }
                if (intent != IntentRouter.Intent.CODE) {
                    // 问候/闲聊轮：没有代码可审查，清洗后直接定稿
                    // [v12.22.0] 思考型模型兜底：闲聊预算被 <think> 段整段占满
                    // 且未闭合时，strip 后正文为空 → 气泡无字（用户只见"已完成 640 tokens"）。
                    // 先自动续写一轮要正式回答；仍空则把思考摘要回显，保证永远出字。
                    if (text.isBlank()) {
                        val raw = buf.toString()
                        val think = ThinkStripper.thinkOf(raw)
                        if (think != null) {
                            // [v12.22.9] 思考型模型把整段预算用在思考上、正文为空。
                            // 续写一轮"只要最终答案"；续写仍为空时给一句友好提示即可，
                            // 绝不再把内部思考倾倒给用户（上一版那样做，用户看到一大段
                            // "思考过程/让我们分析"，这正是"思考太多"投诉的来源）。
                            Log.i(TAG, "闲聊轮思考占满预算（正文为空），续写正式回答")
                            try {
                                val contBuf = StringBuilder()
                                engine.sendUserPrompt(
                                    "请不要输出任何思考、分析或推理，只用一两句话直接给出最终答案。",
                                    predictLength
                                ).collect { contBuf.append(it) }
                                val contText = ThinkStripper.strip(contBuf.toString()).trim()
                                if (contText.isNotBlank()) {
                                    text = contText
                                    Log.i(TAG, "闲聊轮续写成功：${contText.length} 字符")
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "闲聊轮续写失败", e)
                            }
                            if (text.isBlank()) {
                                // 只给一句提示，不回显思考内容
                                text = "这个问题我需要更长时间思考，请再问一次或换个说法。"
                                Log.i(TAG, "闲聊轮续写仍为空，用简短提示代替思考倾倒")
                            }
                        }
                    }
                    finalText = text
                    passed = true
                    Log.i(TAG, "闲聊轮（$intent）：跳过代码审查，直接定稿")
                    break
                }

                // v4.4 敷衍生成硬闸：无代码块 / 代码行过少 / 残留 Python 特征 →
                // 该稿不予显示，直接带批评意见重写。
                // v5.7：分步第 1 步（数据类，行数天然少）行数闸放宽到 1，并带上步骤说明。
                // [v12.18.2·H3] stepHint 改用当前步的真实模板说明——旧版写死
                // "只输出 data class Point 与 enum class Direction，不写 GameView"，
                // 记事本/计算器等非贪吃蛇任务被打回时收到贪吃蛇指令，跨任务串台。
                val quality = if (stepOn && stageSnapshot == 1) {
                    CodeQualityGate.check(
                        text, intent, vm.devMode.value,
                        minLines = 1,
                        stepHint = stepTemplates[stageSnapshot - 1]
                    )
                } else {
                    CodeQualityGate.check(text, intent, vm.devMode.value)
                }
                if (!quality.ok) {
                    Log.w(TAG, "敷衍生成拦截：${quality.reason}")
                    if (attemptsUsed < attemptLimit) {
                        withContext(Dispatchers.Main) {
                            if (assistantIndex in messages.indices) {
                                messages[assistantIndex] = messages[assistantIndex].copy(
                                    content = "检测到敷衍生成，已拦截：${quality.reason}（正在重写…）",
                                    status = "", isError = true
                                )
                                publishUi()
                            }
                        }
                        critique = quality.critique
                        continue
                    } else {
                        finalText = "⚠️ 敷衍生成已拦截：${quality.reason}（连续 $attemptLimit 稿）"
                        finalIsError = true
                        passed = false
                        break
                    }
                }

                // v4.6：分步第 2/3 步的 Point 由第 1 步提供，不要求本稿重复定义。
                // v5.5：把本任务前面几步已通过的代码作为声明上下文传给审查器，
                // 否则第 3 步调用第 2 步的 GameView(this) 会被误判"调用未定义方法"打回。
                val priorCode = if (stepOn && stageSnapshot >= 2) {
                    // [v12.31.0] 只取本模式页已通过的步骤代码，别把 Web/闲聊页的东西当声明上下文
                    val pageMode = messages.getOrNull(assistantIndex)?.mode ?: vm.devMode.value
                    messages.subList(0, assistantIndex.coerceAtMost(messages.size))
                        .forMode(pageMode)
                        .filter { !it.isUser && !it.isError }
                        .takeLast(2)
                        .joinToString("\n") { it.content }
                } else ""
                // [v12.29.0] 每一稿的完整代码都缓存一份：审查打回后的重写期间，界面上可能
                // 只剩半截新稿（围栏未闭合，解析不出代码块），此时 🐞 排错必须拿"上一份
                // 完整文件"当【背景代码】，否则会把半截代码当上下文发出去。
                lastDraftCode = lastCodePayload(text) ?: lastDraftCode
                val rawReview = CodeReviewer.review(
                    text, vm.devMode.value, truncated,
                    assumePointDefined = stepOn && stageSnapshot >= 2,
                    priorCode = priorCode,
                    // [v6.8] 传入步号，让审查器检查"本步该写的方法写了没有"
                    stepStage = if (stepOn) stageSnapshot else 0,
                    // [v7.0] 本步必须符号（细粒度分步用）
                    // [v12.15.1] 去掉 stepCount != 3 限制：3 步档位非蛇任务已换通用管线，
                    // 符号必须照常传入，否则会落进审查器内置的贪吃蛇契约被硬打回
                    requiredSymbols = if (stepOn &&
                        stageSnapshot in 1..stepRequiredSymbols.size)
                        stepRequiredSymbols[stageSnapshot - 1] else emptySet(),
                    // [v7.1] B：跑偏硬闸审合成前的原始片段；期望类名按是否 Activity 步决定
                    // [v7.5] 非分步传空=全文件模式（跳过类名/父类检查，由 A2 结构硬闸把关）
                    // [v12.15.1] 非蛇任务中间步骤也传空：模型自定类名（TetrisView 等），不强扣 GameView
                    rawSnippet = rawSnippetBeforeMerge,
                    expectedClass = if (!stepOn) ""
                        else if (stageSnapshot == stepTemplates.size) "MainActivity"
                        else if (isSnakeTask()) "GameView" else "",
                    // [v12.3] 传入用户原始需求，避免「记事本/软件」被误判成游戏骨架不完整
                    userRequest = basePrompt
                )
                // [v7.1] D：污染度管理——增量步骤会把本稿写进账本骨架，结构性 warning
                // 若放过会污染后续所有步骤，故在增量步骤里把它们升级为 blocker 打回。
                val review = if (stepOn && isIncrementalStep(stageSnapshot))
                    rawReview.escalateStructural() else rawReview
                if (review.passedHard) {
                    reviewed = true
                    // v4.9.7：硬性 blocker 清零即通过。仅剩的 warning（空方法体/未定义方法等）
                    // 不再打回重写——1.5B 反复改只会越改越差。只在代码顶部温和提示自行核对。
                    val (fixed, n) = CodeReviewer.applyMechanicalFixes(text)
                    val soft = review.softIssues
                    finalText = if (soft.isEmpty()) fixed
                    else getString(R.string.review_soft_warning,
                        soft.joinToString("\n") { "· 【${it.rule}】${it.detail}" }) + "\n" + fixed
                    passed = true
                    if (n > 0) Log.i(TAG, "CodeReviewer: 机械修正 $n 处（invalidate→postInvalidate / 补全 stop()）")
                    // [v7.0] "写好一步保存一步"：通过的这一步写入账本。
                    // 增量步骤把合成后的完整文件覆盖到账本第 1 步（作为下一步的新骨架）；
                    // 非增量步骤按步号存档。这样随时可保存当前进度，且不滚雪球。
                    if (stepOn && stageSnapshot in 1..stepTemplates.size) {
                        if (isIncrementalStep(stageSnapshot) && stageSnapshot > 1) {
                            // [v7.4] 覆盖到骨架步（4 步档=2，其余=1），fullSkeleton 会自动
                            // 把第 1 步数据类前置，故这里存的是含全部方法的完整骨架。
                            recordStepCode(skeletonStage, fixed)
                        } else {
                            recordStepCode(stageSnapshot, fixed)
                        }
                    }
                    Log.i(TAG, "审查通过（含 ${soft.size} 条警告）：第 $attemptsUsed 稿，账本步数=${stepCodeLedger.size}")
                    break
                }

                // 打回展示只列致命 blocker，不把 warning 念给用户当"重写理由"
                val issueList = review.hardIssues.joinToString("\n") { "· 【${it.rule}】${it.detail}" }
                val (fixedDraft, _) = CodeReviewer.applyMechanicalFixes(text)
                Log.w(TAG, "第 $attemptsUsed 稿未通过审查：${review.issues.joinToString { it.rule }}")

                if (attemptsUsed < attemptLimit) {
                    // [v12.29.0] 打回时不再把代码从屏幕上抹掉：问题清单 + 完整草稿一起留在气泡里。
                    // 被拦下的稿恰好是用户最想拿去排错的那一份——吞掉它，用户只能干等重写，
                    // 也就出现了「有错误就被拦截、根本没法排错」。
                    lastDraftCode = lastCodePayload(fixedDraft)
                    val draftView = getString(R.string.review_rejected, attemptsUsed, issueList) +
                        "\n\n" + draftBlock(fixedDraft)
                    lastRejectedView = draftView
                    withContext(Dispatchers.Main) {
                        if (assistantIndex in messages.indices) {
                            messages[assistantIndex] = messages[assistantIndex].copy(
                                content = draftView,
                                status = getString(R.string.status_reviewing, attemptsUsed),
                                draft = true
                            )
                            publishUi()
                        }
                    }
                    // [v7.1] E：跑偏类违规把骨架逐字贴回给模型，强制其沿用、只写一个方法。
                    // [v7.4] 任务3：重写锚点——上一步已通过的代码。优先取账本里上一稿，
                    // 取不到用 fullSkeleton()（4 步档含数据类）。让模型"只修错、其余不动"。
                    val anchorCode = if (stepOn) {
                        stepCodeLedger[stageSnapshot - 1]
                            ?.joinToString("\n") { it.code }?.trim().orEmpty()
                            .ifBlank { fullSkeleton() }
                    } else ""
                    // [v11.3] 去重瘦身：freshCtx 轮外层会拼 prompt0（含 basePrompt），
                    // 故 task 传空串避免原始需求出现两遍；非 freshCtx 轮没有 prompt0，需带 basePrompt。
                    critique = CodeReviewer.buildCritique(
                        review.issues, if (freshCtx) "" else basePrompt, vm.devMode.value,
                        skeleton = if (stepOn && isIncrementalStep(stageSnapshot)) fullSkeleton() else "",
                        stepInstruction = if (stepOn && stageSnapshot in 1..stepTemplates.size)
                            stepTemplates[stageSnapshot - 1] else "",
                        // [v11.3] 代码锚点截断到 3000 字符：整份长代码贴回是 prompt 膨胀主因，
                        // 模型只需看报错附近结构，过长反而稀释问题清单、拖慢 prefill。
                        priorFullCode = if (anchorCode.length > 3000)
                            anchorCode.take(1500) + "\n// …（中间省略）…\n" + anchorCode.takeLast(1500)
                        else anchorCode
                    )
                    // [v11.3] 超长 prompt 熔断：若下一稿拼出的 prompt 过长，长 prefill 会瞬间
                    // 申请大块 KV、可能触发系统回收（日志里 5134 字稿生成中途进程被杀）。
                    // 此时停止继续重写，用当前稿照实兜底，而不是拿一个注定被杀的超长 prompt 去赌。
                    // [v12.18.7] 黄金模板已并入 System Prompt（native 前缀常驻 KV，不在本次
                    // 发送的 prompt 里），熔断估算不再计入模板长度。
                    val nextPromptLen = if (freshCtx) prompt0.length + critique.length + 8
                                        else critique.length
                    if (nextPromptLen > 4800) {
                        Log.w(TAG, "重写 prompt 达 $nextPromptLen 字符，触发熔断，停止继续重写")
                        val truncatedNote = if (lastTruncated)
                            "\n（本稿生成中途被截断，下面是未写完的残稿，仅供参考）" else ""
                        finalText = getString(R.string.review_failed_banner, attemptsUsed, issueList) +
                            truncatedNote + "\n\n" + draftBlock(fixedDraft) +
                            "\n\n" + getString(R.string.review_draft_hint)
                        finalIsDraft = true
                        lastDraftCode = lastCodePayload(fixedDraft)
                        break
                    }
                } else {
                    // 稿数用尽仍不合格：照实展示，但必须在顶部明确标注「未通过」。
                    // [v6.4] 截断稿额外点名「下面只是残稿」，别让用户把半截代码当成品抄走。
                    // [v12.29.0] 同样保留可排错的完整代码块，并提示可以直接交给 🐞 排错。
                    val truncatedNote = if (lastTruncated)
                        "\n（本稿生成中途被截断，下面是未写完的残稿，仅供参考）" else ""
                    finalText = getString(R.string.review_failed_banner, attemptsUsed, issueList) +
                        truncatedNote + "\n\n" + draftBlock(fixedDraft) +
                        "\n\n" + getString(R.string.review_draft_hint)
                    finalIsDraft = true
                    lastDraftCode = lastCodePayload(fixedDraft)
                }
            }

            withContext(Dispatchers.Main) {
                if (assistantIndex in messages.indices) {
                    messages[assistantIndex] = messages[assistantIndex].copy(
                        content = finalText, isError = finalIsError, draft = finalIsDraft
                    )
                    publishUi()
                }
            }
            // [v15.0] 自愈闭环：本轮若是「编译报错自动排错」，把修好的代码自动应用到编辑器
            if (autoApplyDebugResult) applyAutoDebugResultIfNeeded(finalText)
            lastAssistantMsg.clear()
            lastAssistantMsg.append(finalText)
            finishedNormally = true
        } catch (e: CancellationException) {
            // [v12.29.0] 重写途中用户点「停止」：把上一份被拦下的完整草稿还回气泡，
            // 而不是留一截刚吐到一半的新稿。用户按下停止，多半就是「别改了，给我代码我自己修」。
            val fallback = lastRejectedView
            if (fallback != null) {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                    if (assistantIndex in messages.indices) {
                        messages[assistantIndex] = messages[assistantIndex].copy(
                            content = fallback, status = getString(R.string.status_cancelled), draft = true
                        )
                        publishUi()
                    }
                }
            }
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "生成出错", e)
            withContext(Dispatchers.Main) {
                if (assistantIndex in messages.indices) {
                    messages[assistantIndex] = messages[assistantIndex].copy(content = "生成出错：${e.message}")
                    publishUi()
                }
            }
        } finally {
            // [v6.8] 用活跃推理时间算平均速度；曾切后台暂停时在状态行注明，避免 0.2 token/s 误导
            val genElapsed = activeElapsedMs
            val avgSpeed = if (genElapsed > 0) totalTokens * 1000f / genElapsed else 0f
            val avg = String.format(Locale.US, "%.1f", avgSpeed)
            val pauseNote = if (everPaused) getString(R.string.status_paused_note) else ""
            val status = when {
                !finishedNormally || totalTokens == 0 -> getString(R.string.status_cancelled)
                // [v6.4] 闲聊/聊天轮压根没跑代码审查，不能显示「审查通过」
                passed && !reviewed -> getString(R.string.status_done_chat, totalTokens, avg, attemptsUsed)
                passed -> getString(R.string.status_done_reviewed, totalTokens, avg, attemptsUsed)
                else -> getString(R.string.status_done_unverified, totalTokens, avg, attemptsUsed)
            } + pauseNote
            // 用独立作用域，避免取消时 withContext 抛 CancellationException
            lifecycleScope.launch(Dispatchers.Main) {
                if (assistantIndex in messages.indices) {
                    messages[assistantIndex] = messages[assistantIndex].copy(status = status)
                    publishUi()
                }
                setGeneratingUi(false)
                releaseWakeLock()
                // [v13.0] 本轮结束：保存对话快照到资料库
                persistCurrentThread()
                // 截断重试用尽仍未通过：显式提示，避免用户误以为拿到了完整代码
                if (finishedNormally && !passed && lastTruncated) {
                    Toast.makeText(this@MainActivity, R.string.output_truncated_retry, Toast.LENGTH_LONG).show()
                }
                // 分步模式：通过审查才允许点下一步。
                // [v6.4] 只按「开关 + Android 模式」判断，不再让残留的 autoDecompose
                // 在分步关闭时把隐藏的步骤条文案又改回去。
                if (vm.stepOn.value && vm.devMode.value == DevMode.KOTLIN) {
                    when {
                        finishedNormally && passed && stageSnapshot < stepTemplates.size -> {
                            setStepText(getString(R.string.step_done_next, stageSnapshot, stepTemplates.size), nextEnabled = true)
                            // v4.6 自动拆解：上一问审查通过 → 自动发起下一问
                            if (autoDecompose) {
                                setStepText(vm.stepInfo.value.text, nextEnabled = false)
                                startNextStep()
                            }
                        }
                        finishedNormally && passed && stageSnapshot >= stepTemplates.size -> {
                            setStepText(getString(R.string.step_all_done, stepTemplates.size), nextEnabled = false)
                            autoDecompose = false
                            Toast.makeText(
                                this@MainActivity,
                                getString(R.string.step_all_done, stepTemplates.size),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        else -> {
                            setStepText(getString(R.string.step_blocked, stageSnapshot, stepTemplates.size), nextEnabled = false)
                            // 审查失败：自动拆解中止，不让错误层层叠加
                            if (autoDecompose) {
                                autoDecompose = false
                                // [v12.18.1] 只有"真的生成完整稿但审查打回"才算审查失败。
                                // 手动停止/进程被杀（!finishedNormally，含 OOM SIGKILL 后的恢复）
                                // 不该报"本步未通过审查"误导排障——截图 v12.18.0 里生成被杀、
                                // 状态"已取消"，toast 却说审查未通过。
                                if (finishedNormally) {
                                    Toast.makeText(this@MainActivity, "自动拆解已中止：本步未通过审查", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * [v6.5] 取文本里"最后一段代码"（含未闭合的尾段），作为断点续写的上下文。
     * 优先用 CodeBlockParser 解析出的最后一个完整块；没有完整块就取最后一个
     * 未闭合围栏之后的内容（截断稿最常见的情形）。
     */
    private fun lastCodePayload(text: String): String? {
        val blocks = CodeBlockParser.parse(text)
        if (blocks.isNotEmpty()) return blocks.last().code.trim().takeIf { it.isNotBlank() }
        val idx = text.lastIndexOf("```")
        if (idx >= 0) {
            val nl = text.indexOf('\n', idx)
            if (nl >= 0) return text.substring(nl + 1).trim().takeIf { it.isNotBlank() }
        }
        return null
    }

    /**
     * [v12.29.0] 把「审查未通过稿」整理成屏幕上可渲染的草稿：问题清单 + 一个完整代码块。
     *
     * 模型偶尔整稿不带围栏（watchdog 掐断时尤其常见），这时直接拼上去只有纯文本、
     * 代码块按钮也不会出现；此处统一补一层围栏，保证「代码永远看得见、复制得走、打得动包」。
     */
    private fun draftBlock(text: String): String {
        val body = text.trim()
        if (body.isBlank()) return text
        if (CodeBlockParser.parse(body).isNotEmpty()) return body
        val fence = if (vm.devMode.value == DevMode.WEB) "html" else "kotlin"
        // 已经有开头围栏只是没闭合：不再套第二层，交给分段器按"未闭合代码"处理
        if (body.contains("```")) return body
        return "```$fence\n$body\n```"
    }

    /**
     * [v6.5] 构造断点续写 prompt。
     * 核心诉求（用户原话）：绝不能原样重发，要告诉模型「你刚才写到了 X 这里断了，
     * 请紧接着这里继续往下写，直到把整个类写完」。
     */
    private fun buildContinuationPrompt(base: String): String {
        // [v15.0.30] Web 模式的续写走 HTML 专用 prompt（补事件绑定/结束标签）；
        // Kotlin 沿用原来的尾部锚点续写。此前本地 Web 截断也套 Kotlin prompt，越修越错。
        if (vm.devMode.value == DevMode.WEB) {
            return com.minillama.HtmlContinuation.buildContinuationPrompt(base)
        }
        // 只取尾部 1000 字符做锚点：2048 上下文的小模型放不下整段历史，
        // 续写只需「最后几行 + 明确的接着写指令」，尾部太长反而把生成空间挤没。
        val tail = if (base.length > 1000) base.takeLast(1000) else base
        val lastLine = base.trimEnd().lines().lastOrNull()?.trim().orEmpty()
        return "你正在写一个 Kotlin 文件，刚才写到下面这里被截断了：\n\n" +
            "```kotlin\n" + tail + "\n```\n\n" +
            "请紧接着最后一行「$lastLine」继续往下写，直到把整个类写完。\n" +
            "只输出断点之后的剩余代码：不要重复已经写过的 import、类声明和字段，" +
            "不要重新输出整个类，也不要再写 ``` 围栏，直接输出剩余的方法或语句即可。"
    }

    /**
     * [v6.5] 把续写片段拼回已生成代码，并重新包成完整代码块。
     * 模型常会自作主张带 ```kotlin 围栏、或直接从头重写整个文件，这里分别处理。
     */
    private fun mergeContinuation(base: String, cont: String): String {
        // [v15.0.30] Web 续写片段按 HTML 规则拼回（不强制包 ```kotlin 围栏）
        if (vm.devMode.value == DevMode.WEB) {
            return com.minillama.HtmlContinuation.merge(base, cont)
        }
        val cleaned = CodeBlockParser.parse(cont).firstOrNull()?.code?.trim()
            ?: cont.replace(Regex("^\\s*```[\\w+#.-]*\\s*"), "")
                .replace(Regex("```\\s*$"), "").trim()
        val restarted = Regex("^\\s*(//.*\\n\\s*)*import\\s").containsMatchIn(cleaned) ||
            Regex("^\\s*(//.*\\n\\s*)*package\\s").containsMatchIn(cleaned) ||
            Regex("^\\s*(//.*\\n\\s*)*class\\s+\\w+").containsMatchIn(cleaned)
        val merged = when {
            cleaned.isBlank() -> base.trimEnd()
            // 模型无视「不要重新输出整个类」而重写了完整文件：直接用新的（通常更完整）
            restarted -> cleaned
            else -> base.trimEnd() + "\n" + cleaned
        }
        return "```kotlin\n" + merged + "\n```"
    }

    /** 生成期间持有部分唤醒锁，锁屏后继续推理；30 分钟超时兜底防止泄漏。 */
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AiChat:generation").apply {
            setReferenceCounted(false)
            // [v15.0.24] [清单28] 超时 10→30 分钟，避免长文本生成中途失锁；释放逻辑不变
            acquire(30 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun setGeneratingUi(generating: Boolean) {
        isGenerating = generating
        lifecycleScope.launch(Dispatchers.Main) {
            // [v10.0] 生成态同步到 Compose：悬浮状态胶囊 + 输入框 + 按钮形态
            vm.syncGenerating(generating)
            if (generating) {
                vm.syncLive(com.minillama.LiveInfo(
                    visible = true, text = getString(R.string.status_generating, 0, "0.0"),
                    speed = 0f, progress = -1f, tokens = 0
                ))
            } else {
                vm.syncLive(com.minillama.LiveInfo(visible = false))
            }
            vm.syncInputEnabled(!generating)
            vm.syncInputHint(getString(
                when {
                    generating && vm.devMode.value == DevMode.CHAT -> R.string.hint_thinking_chat
                    generating -> R.string.hint_thinking
                    vm.devMode.value == DevMode.CHAT -> R.string.hint_ready_chat
                    else -> R.string.hint_ready
                }
            ))
        }
    }

    /** 中断当前生成：保留已输出的半截内容，状态标为「已取消」 */
    private fun cancelGeneration() {
        if (!isGenerating) return
        Log.i(TAG, "用户点击停止，取消生成")
        // [v4.9.5] 关键：先通知 native 层停止标志，让 generateNextToken 循环尽早退出。
        // 只 cancel Kotlin 协程的话，native 的同步 decode 循环仍在跑，紧接着的
        // 新 sendUserPrompt 会与它并发踩踏 KV → SIGSEGV（本次崩溃的直接原因）。
        if (cloudTurn) {
            // [v12.35.0] 云端链路：断开在途 HTTP 连接（native 停止标志对它无意义）
            CloudApiClient.cancel()
        } else {
            try { engine.requestCancel() } catch (e: Exception) { Log.w(TAG, "requestCancel failed", e) }
        }
        generationJob?.cancel()
        setGeneratingUi(false)
        releaseWakeLock()
        Toast.makeText(this, R.string.generation_cancelled, Toast.LENGTH_SHORT).show()
    }

    /** [v10.0] 保存/导出：把代码块列表灌入 Compose 弹窗 */
    private fun showSaveCodeDialog() {
        // 收集所有助手消息的代码块（不再只看最后一条）
        val allBlocks = messages.forMode(vm.devMode.value).filter { !it.isUser && !it.isError }
            .flatMap { CodeBlockParser.parse(it.content) }
        if (allBlocks.isEmpty()) {
            Toast.makeText(this, R.string.no_code, Toast.LENGTH_SHORT).show()
            return
        }
        pendingSaveBlocks = allBlocks
        val items = allBlocks.mapIndexed { i, b ->
            "${i + 1}. ${b.language}  (${b.code.lines().size} 行)"
        }
        vm.setSaveItems(items)
        // [v11.0] Android 导出可编译项目；Web 导出 html2apk 套壳项目，两者都能被手机 IDE 编译成 APK
        vm.setSaveHasExport(vm.devMode.value == DevMode.KOTLIN || vm.devMode.value == DevMode.WEB)
        vm.setSaveDialogOpen(true)
    }

    /** [v9.0] 生成项目 ZIP 并触发保存；[v11.0] Web 模式走 html2apk 套壳项目 */
    private fun exportProjectZip() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val isWeb = vm.devMode.value == DevMode.WEB
                // [v12.31.0] 导出只装当前模式页的代码，别把别的页生成的东西一起塞进项目
                val scoped = messages.forMode(vm.devMode.value)
                val (bytes, fileName) = if (isWeb) {
                    val r = Html2ApkExporter.export(scoped)
                    r.bytes to r.fileName
                } else {
                    val r = ProjectExporter.export(scoped, vm.devMode.value == DevMode.KOTLIN)
                    r.bytes to r.fileName
                }
                pendingZipBytes = bytes
                pendingZipIsHtml = isWeb
                withContext(Dispatchers.Main) {
                    createZipDocument.launch(fileName)
                }
            } catch (e: Exception) {
                Log.w(TAG, "导出项目 ZIP 失败", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, "导出失败：${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private var pendingZipIsHtml = false

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("code", text))
        Toast.makeText(this, R.string.copied_toast, Toast.LENGTH_SHORT).show()
    }

    // ============ [v14.8] 闲聊左下角「对话工具」：复制 / 导出 TXT / 分享 ============

    /** 统一构建闲聊记录文本；无内容时给出提示并返回 null */
    private fun currentChatTranscript(): String? {
        if (!ChatTranscript.hasContent(messages)) {
            Toast.makeText(this, "当前还没有闲聊记录", Toast.LENGTH_SHORT).show()
            return null
        }
        val ts = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(java.util.Date())
        return ChatTranscript.build(
            messages = messages,
            appName = currentAppName,
            timestamp = ts
        )
    }

    /** 复制对话：整段闲聊原样进剪贴板 */
    private fun copyChatTranscript() {
        val text = currentChatTranscript() ?: return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("闲聊记录", text))
        Toast.makeText(this, "已复制全部对话到剪贴板", Toast.LENGTH_SHORT).show()
    }

    /** 导出为 TXT：SAF 选位置写入 UTF-8 文本 */
    private fun exportChatTranscript() {
        val text = currentChatTranscript() ?: return
        pendingChatTxt = text
        val ts = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(java.util.Date())
        createChatTxtDocument.launch("闲聊记录_$ts.txt")
    }

    private var pendingChatTxt: String? = null
    private val createChatTxtDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        uri?.let { target ->
            pendingChatTxt?.let { text ->
                lifecycleScope.launch(Dispatchers.IO) {
                    contentResolver.openOutputStream(target)?.use { out ->
                        out.write(text.toByteArray(Charsets.UTF_8))
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@MainActivity, "对话已导出为 TXT", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            pendingChatTxt = null
        }
    }

    /** 分享对话：系统分享面板，文字走 ACTION_SEND */
    private fun shareChatTranscript() {
        val text = currentChatTranscript() ?: return
        // [v15.0.24] [清单27] Binder 单事务上限约 1MB，长对话全量 putExtra 会抛
        // TransactionTooLargeException；分享前截断到 10 万字符并标注已截断。
        val shareText = if (text.length > 100_000) text.take(100_000) + "\n\n（对话过长，已截断）" else text
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "闲聊记录")
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
            startActivity(Intent.createChooser(intent, "分享对话"))
        } catch (e: Exception) {
            Toast.makeText(this, "分享失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun ensureModelsDirectory() =
        File(filesDir, "models").also {
            if (it.exists() && !it.isDirectory) it.delete()
            if (!it.exists()) it.mkdir()
        }

    /**
     * [v13.4] 恢复跟随系统深浅色：按系统 uiMode 实时检测。
     * 深色 → #121212 暗黑 Teal 调色板；浅色 → 浅色调色板。
     * 深浅色切换由 onConfigurationChanged 显式推送（Activity 不重建、模型不重载）。
     * 窗口/状态栏背景在 themes.xml 用 DayNight + values/-night 资源跟随系统。
     */
    private fun isSystemDark(): Boolean =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    /**
     * [v12.17] 深浅色/旋转等配置变化时由系统回调。
     * Manifest 已声明 configChanges，Activity 不再重建 → 模型保持加载、对话不清空。
     * 这里只把新的 uiMode 主题推给 Compose，触发调色板重组即可。
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // [v13.4] 跟随系统深浅色：把新的 uiMode 推给 Compose 调色板 + 同步状态栏图标颜色
        val dark = isSystemDark()
        vm.syncThemeDark(dark)
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            .isAppearanceLightStatusBars = !dark
    }

    // 刻意不重写 onStop：息屏/切后台会触发 onStop，之前在这里 cancel 生成导致
    // 一锁屏就中断。现在生成绑定 lifecycleScope（仅在 onDestroy 结束），
    // 配合 WakeLock 让锁屏后继续跑完。用户主动停止仍走「清空对话」按钮。
    override fun onDestroy() {
        releaseWakeLock()
        generationJob?.cancel()
        if (::engine.isInitialized) engine.destroy()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AIProgrammer"
        private const val KEY_DEV_MODE = "dev_mode"
        // 记住上次用的模型，App 重开时自动装载，不必每次手动选文件
        private const val KEY_MODEL_URI  = "model_uri"
        private const val KEY_MODEL_NAME = "model_name"
        // [v12.17] 授权的父文件夹树 URI（SAF，持久化读权限）+ 一次性模型索引 JSON。
        // 目的：授权一次文件夹后，App 记住里面所有 .gguf 的位置，之后对话/切换模型
        // 直接从索引按文件名找到 documentUri 原地加载，不必每次手动选文件。
        private const val KEY_MODEL_TREE_URI = "model_tree_uri"
        private const val KEY_MODEL_INDEX_JSON = "model_index_json"
        // [v15.0] 编译前挂起模型后，编译结束是否自动重载（默认关：重载慢，且用户多半去装 APK 了）
        private const val KEY_RELOAD_AFTER_COMPILE = "reload_after_compile"
    }

    /** [v12.17] 建库索引中的一条记录：文件名 → 可持久读取的 documentUri + 字节大小 */
    private data class ModelIndexEntry(val name: String, val uri: String, val size: Long)
}

fun GgufMetadata.filename() = when {
    basic.name != null -> basic.name?.let { name ->
        basic.sizeLabel?.let { size -> "$name-$size" } ?: name
    } ?: "model"
    architecture?.architecture != null -> architecture?.architecture?.let { arch ->
        basic.uuid?.let { uuid -> "$arch-$uuid" } ?: "$arch-${System.currentTimeMillis()}"
    } ?: "model"
    else -> "model-${System.currentTimeMillis().toHexString()}"
}

/** 把 GGUF general.file_type 数值翻译成中文量化名（对照 llama.h 的 llama_ftype 枚举）。 */
fun quantName(fileType: Int?): String {
    if (fileType == null) return "未知"
    val label = when (fileType) {
        0 -> "F32"
        1 -> "F16"
        2 -> "Q4_0"
        3 -> "Q4_1"
        7 -> "Q8_0"
        8 -> "Q5_0"
        9 -> "Q5_1"
        10 -> "Q2_K"
        11 -> "Q3_K_S"
        12 -> "Q3_K_M"
        13 -> "Q3_K_L"
        14 -> "Q4_K_S"
        15 -> "Q4_K_M（推荐）"
        16 -> "Q5_K_S"
        17 -> "Q5_K_M"
        18 -> "Q6_K"
        19 -> "IQ2_XXS"
        20 -> "IQ2_XS"
        30 -> "IQ4_XS"
        32 -> "BF16"
        else -> "其他($fileType)"
    }
    return label
}

/**
 * [v11.7] 结构化模型显示名：前缀-参数 量化（如 Qwen3-4B Q4_K_M）。
 *
 * 老的 pillLabel 直接展示 `basic.name`（形如 qwen3-1796113934494.gguf）+ sizeLabel，
 * 一长串时间戳把模型名挤得看不清。这里按三段重组：
 *  - 前缀：从模型名/文件名提取模型族，丢弃纯数字时间戳段、量化代号、参数段；
 *  - 参数：优先 general.size_label（如 4B），不合规时回退文件名里的 4B/2.6B 段；
 *  - 量化：quantName 的结果，去掉「（推荐）」这类中文括号后缀。
 */
/**
 * [v12.17.1] 模型显示名的唯一来源。
 *
 * 统一规则（顶部胶囊 / 底栏 chip / 下拉清单全部走这里，杜绝"同一个模型三个名字"）：
 *  - 只以【文件名】为准，忽略 GGUF 元数据里固化的 nameLabel（实测 "Merged" 与文件名对不上）；
 *  - 去 .gguf 后缀、去 URI 参数；去纯数字时间戳段（如 qwen3-1796257261182 → qwen3）；
 *  - 去量化代号；规范化模型族大小写（qwen3→Qwen3）；保留参数段（3B/4B/2.6B）。
 */
// [v12.22.9] displayNameForModel 在模型切换后的 UI 刷新里被主线程高频调用。
// 原实现每次调用都 new 3 个 Regex + 2 个集合，Regex 构造会触发 native 分配，
// 在内存紧张（大模型 + GPU + swap）时 registerNativeAllocation 阻塞主线程 → ANR。
// 全部提为文件级单例，构造一次复用，消除主线程反复的 native 分配。
private val RE_GGUF_SUFFIX = Regex("\\.gguf$", RegexOption.IGNORE_CASE)
private val RE_MODEL_SIZE = Regex("^\\d+(\\.\\d+)?[bBmM]$")
private val RE_MODEL_SPLIT = Regex("[-\\s]+")
private val KNOWN_QUANTS = setOf(
    "f32", "f16", "q4_0", "q4_1", "q8_0", "q5_0", "q5_1",
    "q2_k", "q3_k_s", "q3_k_m", "q3_k_l", "q4_k_s", "q4_k_m",
    "q5_k_s", "q5_k_m", "q6_k", "iq2_xxs", "iq2_xs", "iq4_xs", "bf16"
)

// [v15.0.24] [清单15/16/21/22] 高频调用的正则、关键词、日期格式器统一提为文件级单例，
// 避免每次调用都 new 对象触发 native 分配；匹配行为与原先逐字一致。
private val RE_SNAKE_TASK = Regex("贪吃蛇|蛇|snake", RegexOption.IGNORE_CASE)
private val RE_GAME_VIEW_CLASS = Regex("""class\s+GameView[^\{]*\{""")
private val RE_FIELD_DECL = Regex("""^\s*(?:private\s+)?(?:var|val)\s+\w+\s*:[^\n=]+""", RegexOption.MULTILINE)
private val RE_DONE_FUN = Regex("""(?:override\s+)?fun\s+\w+\s*\([^)]*\)""")
private val RE_POINT_CLASS = Regex("""data\s+class\s+Point\b""")
private val RE_FENCE_HEAD = Regex("^```[a-zA-Z]*\\s*\\n?")
private val RE_FENCE_TAIL = Regex("\\n?```\\s*$")
private val MACRO_KEYWORDS = listOf(
    "贪吃蛇", "俄罗斯方块", "游戏", "赛车", "打砖块", "小游戏", "整个",
    "完整的应用", "完整应用", "完整的app", "完整app",
    "做一个", "开发个", "开发一个", "全套", "从零", "app", "应用"
)
// [v15.0.24] DateTimeFormatter 线程安全，可在主线程/IO 线程间复用；minSdk 33 原生支持 java.time。
private val FMT_PROMPT_DATE = java.time.format.DateTimeFormatter.ofPattern("yyyy年M月d日", Locale.CHINA)
private val FMT_PROMPT_TIME = java.time.format.DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)
private val FMT_PROMPT_WEEK = java.time.format.DateTimeFormatter.ofPattern("EEEE", Locale.CHINA)

fun formatModelLabel(familyRaw: String?, sizeLabel: String?, quantRaw: String?, fileFallback: String): String =
    displayNameForModel(fileFallback)

/** [v12.17.1] 从文件名生成统一、干净的显示名（全 App 唯一入口） */
fun displayNameForModel(name: String): String {
    val src = name.substringBefore("?")
        .substringAfterLast('/')
        .replace(RE_GGUF_SUFFIX, "")
    val sizePattern = RE_MODEL_SIZE
    val knownQuants = KNOWN_QUANTS
    // 只按 - 和空白切分，保留 _ 让 Q4_K_M 这类量化代号成为一个整体 token
    val tokens = src.split(RE_MODEL_SPLIT).filter { it.isNotBlank() }
    val size = tokens.firstOrNull { sizePattern.matches(it) } ?: ""
    val familyTokens = tokens.filter { p ->
        !p.all { it.isDigit() } &&                     // 纯数字时间戳/ID（如 1796257261182）
        !knownQuants.contains(p.lowercase()) &&        // 量化代号
        !sizePattern.matches(p)                        // 参数段
    }
    val family = normalizeModelFamily(familyTokens.joinToString("-"))
    return buildString {
        append(family)
        if (size.isNotBlank()) append("-").append(size)
    }
}

// [v12.22.9] 模型族映射表提为单例，避免主线程每次调用新建 list
private val KNOWN_MODEL_FAMILIES = listOf(
    "llama3" to "Llama3", "llama2" to "Llama2", "llama" to "Llama",
    "qwen3" to "Qwen3", "qwen2" to "Qwen2", "qwen" to "Qwen",
    "minicpm5" to "MiniCPM5", "minicpm" to "MiniCPM",
    "deepseek-r1" to "DeepSeek-R1", "deepseek" to "DeepSeek",
    "gemma3" to "Gemma3", "gemma2" to "Gemma2", "gemma" to "Gemma",
    "qwq" to "QwQ", "glm" to "GLM", "mistral" to "Mistral",
    "phi3" to "Phi3", "phi" to "Phi", "yi" to "Yi"
)

/** 规范化模型族名大小写：qwen3→Qwen3、minicpm5→MiniCPM5、deepseek-r1→DeepSeek-R1 */
private fun normalizeModelFamily(raw: String): String {
    if (raw.isBlank()) return "模型"
    val lower = raw.lowercase()
    val known = KNOWN_MODEL_FAMILIES
    // 先按完整名匹配，再按开头已知前缀替换
    known.firstOrNull { it.first == lower }?.let { return it.second }
    for ((prefix, display) in known) {
        if (lower.startsWith(prefix)) return display + raw.substring(prefix.length)
    }
    return raw.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
}

/**
 * [v12.34.0] 模型 chip 短名：只保留「模型族 + 核心参数规模」，例如：
 *   qwen2.5-coder-1.5b-instruct-q4_k_m.gguf → Qwen2.5 1.5B
 *   Qwen3-4B-Q4_K_M.gguf                    → Qwen3 4B
 *   qwen2.5-coder-3b-instruct-q4_k_m.gguf   → Qwen2.5 3B
 *   qwen2.5-coder-0.5b-instruct-q4_k_m.gguf → Qwen2.5 0.5B
 * 去掉 coder/instruct/量化代号/时间戳等冗长段，让用户在底栏一眼判断速度与上下文限制。
 * 纯字符串处理、不触发 native 分配，可在主线程安全高频调用。
 */
// [v12.34.1] 已知模型族前缀（长优先）。v12.34.0 这里曾用 23 条预编译 Regex 做匹配，
// 每次 containsMatchIn/find 都会 new 一个 ICU Matcher → registerNativeAllocation，
// 在底栏高频重组 + 低内存时与后台 prefill 争抢 native 分配通知，实测卡死主线程 4.7s 触发 ANR。
// 现全部改为纯字符串扫描（indexOf + 边界判断），主线程零 native 分配。
private val COMPACT_FAMILY_PREFIXES = listOf(
    "qwen2.5", "qwen3", "qwen2", "qwen",
    "llama3", "llama2", "llama",
    "deepseek-r1", "deepseek",
    "minicpm5", "minicpm",
    "gemma3", "gemma2", "gemma",
    "qwq", "glm", "mistral", "phi3", "yi", "nanbeige", "baichuan", "chatglm"
)

/** 族名/规模的分隔符：对应原正则的 [-_.\s] */
private fun isCompactDelimiter(c: Char): Boolean =
    c == '-' || c == '_' || c == '.' || c.isWhitespace()

/**
 * 判断 prefix 是否作为独立 token 出现在 lower 中：
 * 左边界 = 串首或 [-_.\s]；右边界 = 串尾或 [-_.\s\d]。
 * 等价于原正则 (^|[-_.\s])prefix($|[-_.\s\d]) 的语义，但零 native 分配。
 */
private fun hasFamilyToken(lower: String, prefix: String): Boolean {
    var from = 0
    while (true) {
        val idx = lower.indexOf(prefix, from)
        if (idx < 0) return false
        val leftOk = idx == 0 || isCompactDelimiter(lower[idx - 1])
        val end = idx + prefix.length
        val rightOk = end == lower.length || isCompactDelimiter(lower[end]) || lower[end].isDigit()
        if (leftOk && rightOk) return true
        from = idx + 1
    }
}

/**
 * 从文件名里提取参数规模（0.5B / 1.5B / 3B / 4B / 8B），纯逐字符扫描。
 * 等价于原正则 (?i)(\d+(?:\.\d+)?)\s*([bBmM])(?=\b|[-_\s]|$)：
 * 数字(+可选小数) + 可选空白 + b/m + 边界（串尾或非字母数字）。
 * 时间戳（1796…）、量化代号（Q4_K_M）因后面不跟 b/m 自然不匹配。
 */
private fun extractCompactSize(src: String): String {
    val n = src.length
    var i = 0
    while (i < n) {
        if (!src[i].isDigit()) { i++; continue }
        val start = i
        while (i < n && src[i].isDigit()) i++
        if (i < n && src[i] == '.' && i + 1 < n && src[i + 1].isDigit()) {
            i++
            while (i < n && src[i].isDigit()) i++
        }
        var j = i
        while (j < n && src[j].isWhitespace()) j++
        if (j < n) {
            val u = src[j]
            if (u == 'b' || u == 'B' || u == 'm' || u == 'M') {
                val after = j + 1
                if (after >= n || !src[after].isLetterOrDigit()) {
                    return src.substring(start, i) + u.uppercaseChar()
                }
            }
        }
        i = start + 1
    }
    return ""
}

fun compactModelLabel(name: String): String {
    val withoutQuery = name.substringBefore("?")
    val pathTail = withoutQuery.substringAfterLast('/')
    val src = if (pathTail.endsWith(".gguf", ignoreCase = true))
        pathTail.dropLast(5) else pathTail
    if (src.isBlank()) return "模型"
    val lower = src.lowercase()
    val sizeRaw = extractCompactSize(src)
    val family = COMPACT_FAMILY_PREFIXES.firstOrNull { hasFamilyToken(lower, it) }
        ?.let { prefix -> if (prefix == "qwen2.5") "Qwen2.5" else normalizeModelFamily(prefix) }
        ?: src.substringBefore('-').substringBefore(' ')
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    return if (sizeRaw.isNotBlank()) "$family $sizeRaw" else family
}
