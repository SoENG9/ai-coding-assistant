package com.minillama.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.SaveAs
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.minillama.ChatViewModel
import com.minillama.ChatThread
import com.minillama.CloudConfig
import com.minillama.CloudProviders
import com.minillama.CUSTOM_PROVIDER_ID
import com.minillama.ProviderGroup
import com.minillama.DevMode
import com.minillama.Message
import com.minillama.ModelStatus
import com.minillama.TermuxStage
import com.minillama.forMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Activity 传给 Compose 的 actions —— 业务逻辑仍在 Activity，这里只做转发 */
data class ChatActions(
    val onSend: (String) -> Unit,
    val onStop: () -> Unit,
    val onPickModel: () -> Unit,
    val onToggleModel: () -> Unit,
    /** [v14.0] 真正的退出模型：云端→关闭云端开关；本地→卸载 .gguf（不再误打开文件选择器） */
    val onExitModel: () -> Unit = {},
    val onClear: () -> Unit,
    val onNextStep: () -> Unit,
    val onSelectMode: (DevMode) -> Unit,
    val onToggleSearch: (Boolean) -> Unit,
    val onCycleGpu: () -> Unit,
    /** [v13.3] 设置页 Slider 设定 GPU 层数（0-99），onValueChangeFinished 防抖后调用 */
    val onSetGpu: (Int) -> Unit = {},
    val onSave: () -> Unit,
    val onSaveExport: () -> Unit,
    val onSaveItem: (Int) -> Unit,
    val onCopyAll: () -> Unit,
    val onPreviewHtml: () -> Unit = {},
    val onBuildApk: () -> Unit = {},
    val onBuildKotlinApk: () -> Unit = {},
    /** [v14.8] 闲聊模式左下角「对话工具」菜单：复制 / 导出 TXT / 分享（新建对话复用 onNewThread） */
    val onCopyChat: () -> Unit = {},
    val onExportChatTxt: () -> Unit = {},
    val onShareChat: () -> Unit = {},
    val onQueryModelCacheMb: () -> Long = { 0L },
    val onCleanModelCache: () -> Unit = {},
    // ============ [v14.5.0] Termux 联动编译 ============
    /** 打开 Termux 编译面板（设置抽屉入口） */
    val onOpenTermuxBuild: () -> Unit = {},
    /** [v15.0] 首次向导：一键复制配置命令 / 检测环境 */
    val onTermuxWizardCopy: () -> Unit = {},
    val onTermuxWizardCheck: () -> Unit = {},
    /** [v15.0.1] 暴力跳过检测：用户确认已手动配好，直接解锁编译 */
    val onTermuxSkipCheck: () -> Unit = {},
    /** [v15.0.33] 重新配置：清掉持久化的首次确认标志，重新弹向导 */
    val onTermuxResetWizard: () -> Unit = {},
    /** [v15.0.3] 一键自动配置：让 Termux 自动执行 allow-external-apps 配置，免手敲 */
    val onTermuxAutoConfig: () -> Unit = {},
    /** [v15.0.4] 一键跳转「显示在其他应用上层」授权页（Android 10+ Termux 后台启动必需） */
    val onTermuxGrantOverlay: () -> Unit = {},
    /** [v15.0.6] 一键让 Termux 前台弹出存储授权框（公共目录编译通道前置） */
    val onTermuxSetupStorage: () -> Unit = {},
    /** [v15.0] 纯刷新环境就绪标志（面板打开时周期调用，不弹提示） */
    val onTermuxRefreshEnv: () -> Unit = {},
    /** [v15.0] 编译后是否自动重载本地模型（MemoryGuard 预设） */
    val onToggleReloadAfterCompile: (Boolean) -> Unit = {},
    /** 生成 setup_termux.sh 并交给 Termux 执行 */
    val onTermuxInitEnv: () -> Unit = {},
    /** 生成 Gradle 工程 + build_apk.sh，后台编译并轮询 */
    val onTermuxBuild: () -> Unit = {},
    /** 安装 Termux 编译出的 app-debug.apk */
    val onTermuxInstall: () -> Unit = {},
    /** 打开 Termux 主界面（配置 allow-external-apps） */
    val onOpenTermuxApp: () -> Unit = {},
    /** [v14.6] 把当前完整现代工程导出为 ZIP（AIDE / 电脑编译） */
    val onTermuxExportZip: () -> Unit = {},
    /** [v14.7] 分享编译出的 APK */
    val onTermuxShareApk: () -> Unit = {},
    /** [v15.0.29] 回传失败保底：打开 APK 所在的公共文件夹 */
    val onTermuxOpenApkFolder: () -> Unit = {},
    /** [v12.25.0] 命名框「确定并生成」：软件名 + 约束勾选交给 Activity 拼接 prompt 并发送 */
    val onNameConfirm: (appName: String, tags: Set<String>) -> Unit = { _, _ -> },
    /** [v12.26.0] 贴码直接打包：底栏「贴码」按钮呼出对话框 */
    val onOpenPasteBuild: () -> Unit = {},
    /** [v13.1] 提交粘贴的代码打包：代码 + 平台(kotlin/java/html) + 软件名 */
    val onPasteBuild: (code: String, kind: String, appName: String) -> Unit = { _, _, _ -> },
    /** [v13.7] 源码 ZIP 上传打包：从 ZIP 中提取主源码文件并走既有编译链 */
    val onBuildFromZip: (uri: android.net.Uri, appName: String) -> Unit = { _, _ -> },
    /** [v12.27.0] 切换排错子模式（仅 Kotlin/Web；闲聊模式入口隐藏） */
    val onToggleDebug: () -> Unit = {},
    /** [v12.27.0] 代码块「应用到原代码」：语言标签 + 代码正文 */
    val onApplyCode: (code: String, language: String) -> Unit = { _, _ -> },
    /** [v12.27.0] 代码块「编译/套壳打包 APK」：语言标签 + 代码正文 */
    val onBuildCode: (code: String, language: String) -> Unit = { _, _ -> },
    /** [v12.29.0] 审查未通过草稿的「带着问题排错」：草稿全文 + 代码 + 语言 */
    val onDebugDraft: (draftText: String, code: String, language: String) -> Unit = { _, _, _ -> },
    val onSelectModel: (String) -> Unit = {},
    val onQueryModels: () -> List<String> = { emptyList() },
    // [v12.17] 授权模型文件夹 / 一次性建库（避免每次对话手动加载模型）
    val onAuthorizeFolder: () -> Unit = {},
    val onQueryIndexedCount: () -> Int = { 0 },
    /** [v14.0] 已接入（已填 Key）的云端服务商数量 */
    val onQueryConnectedCount: () -> Int = { 0 },
    // [v12.35.0] 云端大模型：保存配置 + 测试连接（返回给用户看的结果文案）
    val onSaveCloudConfig: (CloudConfig) -> Unit = {},
    val onTestCloudConfig: suspend (CloudConfig) -> String = { "未实现" },
    // ============ [v13.5.0] Token 管家：多平台 Key 本机管理 + 余额查询 ============
    /** 读取某服务商已存 Key（切换服务商时预填输入框） */
    val onQuerySavedKey: (providerId: String) -> String = { "" },
    /** 批量查询已填 Key 服务商的余额（内部已切 IO 线程） */
    val onQueryBalances: suspend () -> List<com.minillama.BalanceRow> = { emptyList() },
    // ============ [v13.0] Perplexity 形态 ============
    /** 从快捷卡/发现页填入提问文本并跳到搜索 tab */
    val onAskQuestion: (text: String) -> Unit = {},
    /** 新建对话（清空当前页 + 生成新线程 id） */
    val onNewThread: () -> Unit = {},
    /** 打开某条历史线程（恢复消息到当前页） */
    val onOpenThread: (id: String) -> Unit = {},
    /** 删除历史线程 */
    val onDeleteThread: (id: String) -> Unit = {},
    /** 收藏/取消收藏线程 */
    val onToggleStar: (id: String) -> Unit = {},
    /** [v13.2] 输入框 + 菜单：上传图片（当前模型不支持视觉输入时给出明确提示） */
    val onAttachImage: () -> Unit = {},
    /** [v13.2] 输入框 + 菜单：选择历史代码（跳到资料库 tab） */
    val onOpenLibrary: () -> Unit = {}
)

private val MIN_TOUCH = 48.dp // HCI: 点击热区 > 44dp

@Composable
fun ChatScreen(vm: ChatViewModel, actions: ChatActions) {
    val messages by vm.messages.collectAsState()
    val isGenerating by vm.isGenerating.collectAsState()
    val live by vm.live.collectAsState()
    val modelInfo by vm.modelInfo.collectAsState()
    val step by vm.stepInfo.collectAsState()
    val inputHint by vm.inputHint.collectAsState()
    val inputEnabled by vm.inputEnabled.collectAsState()
    // [v15.0.24] 云端配置 / 已加载模型在顶层只 collect 一次，供底栏与模型弹窗共用，避免重复订阅同一 Flow
    val cloudConfig by vm.cloudConfig.collectAsState()
    val loadedModelFile by vm.loadedModelFile.collectAsState()
    // [v15.0.30] 后台编译常驻提示：编译面板关掉后，主界面仍要能看到「后台正在编译」
    val termuxState by vm.termuxState.collectAsState()
    val termuxOpen by vm.termuxOpen.collectAsState()
    // [v12.17.2] 开发模式从设置页移到顶部栏：顶部显示当前模式 chip，点击弹模式选择
    val devMode by vm.devMode.collectAsState()
    // [v12.31.0] 三个模式页共用一份底层列表，这里按消息「发送时的模式」分屏展示。
    // 闲聊页照样渲染代码块（复制按钮一直在），但不挂应用/打包/排错按钮。
    // [v12.32.0] ANR 修复：messages 每次流式快照都是新 List，旧 remember(messages) 会
    // 每次 token 全表 filter + 重建。改成 derivedStateOf：只有真正读取的状态变化才重算。
    val visibleMessages by remember { derivedStateOf { messages.forMode(devMode) } }
    // [v12.24.1] 是否有可保存的代码块：底栏「保存/导出」按钮据此置灰，空会话不再点出「没有代码块」提示
    // [v12.32.0] ANR 修复：旧实现对每条消息跑正则 parse（含大段代码），每次重组都做，
    // 是 SemanticsSortKt → ArrayList.addAll 拖垮主线程的燃料。改成轻量 contains 预筛，
    // 放进 derivedStateOf 只在内容变化时执行。
    val hasCode by remember { derivedStateOf {
        visibleMessages.any { !it.isUser && !it.isError && it.content.contains("```") }
    } }
    // [v12.27.0] 排错子模式：驱动输入框提示词与「🐞 排错」按钮的选中态
    val debugOn by vm.debugOn.collectAsState()
    // [v12.34.0] 状态提示与输入框彻底分离：Placeholder 恒为「输入编程需求…」，
    // 预热/加载/生成等临时状态只在输入框「上方」的悬浮状态条里显示，绝不占用输入区。
    // 就绪文案（hint_ready / hint_ready_chat）不算状态，空串时不渲染状态条。
    val statusText by remember {
        derivedStateOf {
            when {
                debugOn -> "排错模式：粘贴报错日志或描述现象"
                inputHint.isBlank() -> ""
                inputHint == "输入编程需求…" || inputHint == "输入消息…" -> ""
                else -> inputHint.substringBefore("（").substringBefore("(").trim()
            }
        }
    }
    // [v12.19.0] 底栏模型 chip 呼出的模型列表 BottomSheet
    // [v13.3] 模型弹窗状态提升到 VM：「我的」页主卡片也能唤出
    val modelSheetOpen by vm.modelSheetOpen.collectAsState()
    // [v12.34.0] 空状态快捷指令点击后聚焦输入框
    val inputFocusRequester = remember { FocusRequester() }
    // [v13.3] 发现页/快捷卡填充后自动聚焦（跨页信号：focusTick 变化即请求焦点）
    val focusTick by vm.focusTick.collectAsState()
    LaunchedEffect(focusTick) {
        if (focusTick > 0) { delay(150); inputFocusRequester.requestFocus() }
    }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // [v15.0.23] 历史对话抽屉：左上按钮打开，从左侧滑入占屏 2/3
    var historyOpen by remember { mutableStateOf(false) }
    val threads by vm.threads.collectAsState()
    val currentThreadId by vm.currentThreadId.collectAsState()

    // HCI 滚动逻辑：生成时自动追随到「列表绝对底部」；用户上滑则暂停，显示「回到底部」
    // [v12.1] atBottom 改为检测「最后一个可见 item 的底边是否真正贴近视口底部」。
    //   旧判断只看 last.visible.index：超长代码块作为单个 item，无论滚到它的开头还是末尾，
    //   它都是「最后一个可见 item」，导致恒为 true——用户上滑查看代码会被立刻拉回底部。
    val atBottom by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            // 宽松判断：最后可见项是锚点（=messages.size）或最后一条消息（=size-1）都算在底部。
            // 流式生成时代码块变高会把锚点暂时挤出视口，若用「锚点必须可见」会在增长瞬间
            // 误判为用户上滑而停止追随；留 2 项容差可避免这种抖动。
            last >= layout.totalItemsCount - 2
        }
    }
    var userScrolledUp by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        snapshotFlow { atBottom }.collectLatest { userScrolledUp = !it }
    }
    // [v12.31.0] 切模式页后重置滚动：别把上一页的滚动位置带到新页（尤其长代码块）
    LaunchedEffect(devMode) {
        userScrolledUp = false
        listState.scrollToItem(messages.forMode(devMode).size)
    }
    /**
     * [v12.1] 修复「代码不追随」的核心：滚到列表绝对底部。
     * 旧代码 animateScrollToItem(lastIndex) 默认把最后一项的「顶部」对齐视口顶部；
     * 而流式生成的代码是同一个超长 item 内不断往下增长，屏幕永远停在代码开头。
     * 现在滚到末尾的 1dp 锚点（index = messages.size），它会被 clamp 到列表最大滚动位置
     * （=绝对底部），于是最新生成的行始终可见。
     * 防抖：延迟 60ms 合并连续快照，避免流式文字不断变高触发多次测算。
     */
    val scrollToBottom: suspend () -> Unit = {
        listState.animateScrollToItem(visibleMessages.size)
    }
    LaunchedEffect(visibleMessages.lastOrNull()?.content, isGenerating) {
        if (!userScrolledUp) {
            delay(60)
            scrollToBottom()
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(AppColors.Bg)) {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
            TopBar(
                stepText = if (isGenerating) step.text else "",
                // [v15.0.23] 左上历史入口（新建对话已合并到历史抽屉内，移除顶栏重复入口）
                onOpenHistory = { historyOpen = true },
                onClear = actions.onClear,
                // [v13.6] 顶栏「源码打包 APK」快捷入口（贴代码弹窗），位于清空之后、设置之前
                onBuildApk = actions.onOpenPasteBuild,
                onSettings = { vm.setSettingsOpen(true) },
                // [v15.0.26] 右上角恢复「＋ 新建对话」：全 App 唯一新建入口
                onNewChat = actions.onNewThread
            )
            // [v11.6] 彻底移除顶部蓝色进度条，仅保留一条细分隔线；生成进度由标题右侧分步文字与底部胶囊呈现
            Spacer(Modifier.height(2.dp))

            // 消息列表
            Box(modifier = Modifier.weight(1f)) {
                if (visibleMessages.isEmpty()) {
                    EmptyHint()
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        items(items = visibleMessages, key = { it.id }) { msg ->
                            // [v12.27.0] 代码块底部提供「应用到原代码 / 直接打包」：
                            // 只在流式输出的最后一条上隐藏，避免用户在代码没写完时误点。
                            MessageBubble(
                                msg = msg,
                                isGenerating = isGenerating,
                                devMode = devMode,
                                // [v12.29.0] 草稿态（审查未通过）不是"正在吐字"：它停在那里等重写，
                                // 必须挂出「应用/打包/带着问题排错」，否则用户想接手时按钮全灰。
                                streaming = isGenerating && !msg.draft &&
                                    msg.id == visibleMessages.lastOrNull()?.id,
                                onApplyCode = actions.onApplyCode,
                                onBuildCode = actions.onBuildCode,
                                onDebugDraft = actions.onDebugDraft
                            )
                        }
                        // [v12.1] 底部锚点：1dp 不可见项。滚到它 = 列表绝对底部，
                        // 从而让超长代码块的最新生成行始终可见（滚到消息 index 只会显示其顶部）。
                        item(key = "bottom_anchor") { Spacer(Modifier.height(1.dp)) }
                    }
                }
                // 回到底部悬浮箭头
                if (userScrolledUp && visibleMessages.isNotEmpty()) {
                    BackToBottomFab(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 16.dp, bottom = 12.dp),
                        onClick = {
                            scope.launch { scrollToBottom() }
                            userScrolledUp = false
                        }
                    )
                }
                // [v15.0.30] 后台编译常驻提示条：编译面板被关掉、但后台仍在编译时，
                // 主界面顶部保留一条可点击的提示，点一下回到编译面板看进度/报错。
                if (!termuxOpen && (termuxState.stage == TermuxStage.BUILDING || termuxState.stage == TermuxStage.ENV_RUNNING)) {
                    BuildInProgressBanner(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(start = 16.dp, end = 16.dp, top = 8.dp),
                        elapsedSec = termuxState.elapsedSec,
                        isEnv = termuxState.stage == TermuxStage.ENV_RUNNING,
                        onClick = { vm.setTermuxOpen(true) }
                    )
                }
            }

            // 悬浮状态胶囊（呼吸灯 + token 速度）——在输入框上方，脱离输入区
            if (isGenerating && live.visible) {
                StatusPill(live = live)
            }

            BottomBar(
                // [v12.34.0] 状态提示只走悬浮状态条；输入框 Placeholder 恒为「输入编程需求…」
                statusText = statusText,
                inputFocusRequester = inputFocusRequester,
                enabled = inputEnabled,
                isGenerating = isGenerating,
                modelReady = modelInfo.ready,
                canSaveCode = hasCode,
                modelStatus = modelInfo.status,
                modelLabel = modelInfo.label,
                // [v15.0.24] 复用顶层 collect 的结果，不再重复订阅
                currentModelFile = loadedModelFile,
                onSend = actions.onSend,
                onStop = actions.onStop,
                onPickModel = actions.onPickModel,
                onNextStep = actions.onNextStep,
                stepNextEnabled = step.nextEnabled,
                stepVisible = step.visible,
                onSave = actions.onSave,
                onClear = actions.onClear,
                onSelectModel = actions.onSelectModel,
                onQueryModels = actions.onQueryModels,
                // [v12.19.0] 模型 BottomSheet 右下角「管理模型」→ 打开设置抽屉
                onOpenModelSheet = { vm.setModelSheetOpen(true) },
                // [v15.0.24] 复用顶层 collect 的结果，不再重复订阅
                cloudEnabled = cloudConfig.enabled,
                // [v13.3] 算力标签：云端就绪显示模型名（☁️），否则本地（📱）
                // [v15.0.21] 源头用 compactModelLabel 缩短：原始模型名（如 openai/qwen-plus-xxxx）
                // 过长会撑爆算力胶囊、把右侧 🐞 排错按钮挤变形。短名只保留「模型族 + 参数」。
                cloudLabel = cloudConfig.let {
                    if (it.enabled && it.provider != null)
                        com.minillama.compactModelLabel(it.model) else null
                },
                // [v12.27.0] 排错子模式（仅 Kotlin/Web 可见）
                debugAvailable = devMode != DevMode.CHAT,
                debugOn = debugOn,
                onToggleDebug = actions.onToggleDebug,
                inputText = vm.inputText.collectAsState().value,
                onInputChanged = { vm.setInputText(it) },
                // [v13.2] 胶囊行：模式切换 / + 菜单
                devMode = devMode,
                onSelectMode = actions.onSelectMode,
                onAttachImage = actions.onAttachImage,
                onOpenLibrary = actions.onOpenLibrary,
                onSaveExport = actions.onSaveExport,
                onOpenPasteBuild = actions.onOpenPasteBuild,
                onBuildApkCode = actions.onBuildApk,
                onBuildKotlinCode = actions.onBuildKotlinApk,
                // [v15.0.32] Web 预览网页入口移到左下角菜单首位
                onPreviewHtml = actions.onPreviewHtml,
                // [v14.8] 闲聊模式对话工具菜单
                onCopyChat = actions.onCopyChat,
                onExportChatTxt = actions.onExportChatTxt,
                onShareChat = actions.onShareChat,
                onNewChat = actions.onNewThread
            )
        }

        // 设置抽屉
        if (vm.settingsOpen.collectAsState().value) {
            SettingsDrawer(vm = vm, actions = actions)
        }
        // [v12.35.0] 云端大模型独立配置页（设置抽屉点入，覆盖全屏）
        if (vm.cloudConfigOpen.collectAsState().value) {
            CloudConfigScreen(vm = vm, actions = actions)
        }
        // [v15.0] Termux 首次配置向导（环境未就绪先弹这个）
        if (vm.termuxWizardOpen.collectAsState().value) {
            TermuxSetupWizardDialog(vm = vm, actions = actions)
        }
        // [v14.5.0] Termux 编译面板
        if (vm.termuxOpen.collectAsState().value) {
            TermuxBuildDialog(vm = vm, actions = actions)
        }
        // [v12.18.7] 模式选择弹窗已移除：顶栏恢复为 Kotlin/Web/闲聊 chips 点击直切，
        // ModeDialog 与 modeDialogOpen 全链无入口，删除死代码。
        // 保存/导出弹窗
        if (vm.saveDialogOpen.collectAsState().value) {
            SaveDialog(vm = vm, actions = actions)
        }
        // [v12.25.0] 轻量命名框（新建软件需求发送后自动弹出）
        if (vm.nameDialogOpen.collectAsState().value) {
            NameDialog(vm = vm, actions = actions)
        }
        // [v12.26.0] 贴码直接打包框（底栏「贴码」按钮呼出）
        if (vm.pasteBuildOpen.collectAsState().value) {
            PasteBuildDialog(vm = vm, actions = actions)
        }
        // [v12.19.0] 模型列表 BottomSheet（底栏模型 chip 呼出）
        if (modelSheetOpen) {
            ModelSheet(
                models = actions.onQueryModels(),
                // [v15.0.24] 复用顶层 collect 的结果，不再重复订阅
                currentModelFile = loadedModelFile,
                isSwitching = modelInfo.status == ModelStatus.LOADING,
                onSwitch = { name ->
                    vm.setModelSheetOpen(false)
                    actions.onSelectModel(name)
                },
                onManageModels = {
                    vm.setModelSheetOpen(false)
                    vm.setSettingsOpen(true)
                },
                onDismiss = { vm.setModelSheetOpen(false) },
                // [v15.0.24] 模型弹窗三处复用顶层 collect 的同一份结果
                cloudConfig = cloudConfig,
                onOpenCloudConfig = { vm.setCloudConfigOpen(true) },
                // [v13.7] 非云端态从右下「本地模型」胶囊呼出 → 只显示本地模型
                localOnly = !cloudConfig.enabled
            )
        }
        // [v15.0.23] 历史对话抽屉：左上按钮触发，从左侧滑入占屏 2/3
        if (historyOpen) {
            HistoryDrawer(
                threads = threads,
                currentThreadId = currentThreadId,
                onDismiss = { historyOpen = false },
                onOpenThread = { id -> historyOpen = false; actions.onOpenThread(id) },
                onDeleteThread = { id -> actions.onDeleteThread(id) },
                onToggleStar = { id -> actions.onToggleStar(id) }
            )
        }
    }
}

@Composable
private fun TopBar(
    stepText: String,
    onOpenHistory: () -> Unit,      // [v15.0.23] 左上：历史对话抽屉
    onClear: () -> Unit,
    onBuildApk: () -> Unit,
    onSettings: () -> Unit,
    onNewChat: () -> Unit           // [v15.0.26] 右上：唯一新建对话入口
) {
    // [v15.0.23] 单行顶栏：历史 + 标题 + 清空 + 源码打包 APK + 设置。
    // 新建对话入口已合并进历史抽屉，顶栏不再重复放「＋」。
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(AppColors.Bg)
            .padding(horizontal = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(52.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // [v15.0.22] 左上：历史对话入口（从右侧滑出占屏 2/3 的列表）
            IconButton(onClick = onOpenHistory, modifier = Modifier.size(MIN_TOUCH)) {
                Icon(Icons.Filled.History, contentDescription = "历史对话", tint = AppColors.Text)
            }
            Text(
                text = "AI 编程助手",
                color = AppColors.Text,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.2.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 2.dp)
            )
            if (stepText.isNotBlank()) {
                Text(
                    stepText, color = AppColors.TextDim, fontSize = 10.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 6.dp).widthIn(max = 100.dp)
                )
            }
            // [v15.0.27] 右上角＋新建对话：置于右上角最前面（清空之前），全 App 唯一新建入口
            IconButton(onClick = onNewChat, modifier = Modifier.size(MIN_TOUCH)) {
                Icon(
                    Icons.Filled.Add,
                    contentDescription = "新建对话",
                    tint = AppColors.Primary,
                    modifier = Modifier.size(22.dp)
                )
            }
            IconButton(onClick = onClear, modifier = Modifier.size(MIN_TOUCH)) {
                Icon(Icons.Filled.DeleteOutline, contentDescription = "清空对话", tint = AppColors.TextDim)
            }
            // [v13.6] 源码打包 APK：与清空/设置同款线性图标、同尺寸、同灰度
            IconButton(onClick = onBuildApk, modifier = Modifier.size(MIN_TOUCH)) {
                Icon(Icons.Filled.Android, contentDescription = "源码打包 APK", tint = AppColors.TextDim)
            }
            IconButton(onClick = onSettings, modifier = Modifier.size(MIN_TOUCH)) {
                Icon(Icons.Filled.Settings, contentDescription = "设置", tint = AppColors.TextDim)
            }
        }
    }
}

/**
 * [v15.0.23] 历史对话抽屉：贴左、从左侧滑入，宽度占屏幕 2/3；顶部避开状态栏/摄像头挖孔。
 * - 每条显示「关键词标题（首句截取）+ 更新时间 + 模式」，点按恢复该对话；
 * - 当前线程高亮，支持收藏（★）与删除；
 * - 顶部有「新建对话」快捷入口（唯一新建入口）；点击遮罩或关闭按钮收起。
 * 内核复用 ThreadStore / ChatViewModel.threads，业务逻辑全在 Activity（actions）。
 */
@Composable
private fun HistoryDrawer(
    threads: List<ChatThread>,
    currentThreadId: String,
    onDismiss: () -> Unit,
    onOpenThread: (String) -> Unit,
    onDeleteThread: (String) -> Unit,
    onToggleStar: (String) -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val drawerWidth = maxWidth * 2f / 3f
        val density = androidx.compose.ui.platform.LocalDensity.current
        val drawerWidthPx = with(density) { drawerWidth.toPx() }
        // [v15.0.23] 抽屉贴左：首次组合 offsetX = -整宽（左侧屏幕外），随 entered=true 从左滑入到 0
        var entered by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { entered = true }
        val offsetPx by animateFloatAsState(
            targetValue = if (entered) 0f else -drawerWidthPx,
            animationSpec = tween(240, easing = LinearEasing),
            label = "historyDrawerOffset"
        )

        // 半透明遮罩：点按收起
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDismiss() }
        )

        // [v15.0.23] 抽屉主体：贴左 2/3 宽；statusBarsPadding 让内容避开状态栏/摄像头挖孔
        // [v15.0.25] 右侧圆角 + 投影，让抽屉像一张浮起的卡片，而不是和背景糊在一起
        val drawerShape = RoundedCornerShape(topEnd = 22.dp, bottomEnd = 22.dp)
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .width(drawerWidth)
                .align(Alignment.CenterStart)
                .graphicsLayer { translationX = offsetPx }
                .shadow(18.dp, drawerShape, clip = false, ambientColor = Color.Black, spotColor = Color.Black)
                .clip(drawerShape)
                .background(AppColors.Surface)
                // [v15.0.25] 拦截抽屉内的点击：旧版点列表空白会穿透到遮罩，把抽屉误关掉
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            // [v15.0.26] 抽屉里不再有「新建对话」按钮：改成不可点击的「历史对话」标题条，
            // 新建只保留在右上角＋这一个入口，避免多处重复；关闭按钮合并进同一行。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(AppColors.SurfaceHigh)
                    .border(1.dp, AppColors.Divider, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.History, contentDescription = null,
                    tint = AppColors.Primary, modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "历史对话", color = AppColors.Text, fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f)
                )
                Text("共 ${threads.size} 段", color = AppColors.TextDim, fontSize = 11.sp)
                Spacer(Modifier.width(4.dp))
                IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Filled.Close, contentDescription = "关闭",
                        tint = AppColors.TextDim, modifier = Modifier.size(18.dp)
                    )
                }
            }
            Spacer(Modifier.height(12.dp))

            if (threads.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("还没有历史对话\n发送第一条消息后会自动保存", color = AppColors.TextDim,
                        fontSize = 13.sp, textAlign = TextAlign.Center)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(items = threads, key = { it.id }) { thread ->
                        HistoryThreadRow(
                            thread = thread,
                            isCurrent = thread.id == currentThreadId,
                            onOpen = { onOpenThread(thread.id) },
                            onToggleStar = { onToggleStar(thread.id) },
                            onDelete = { onDeleteThread(thread.id) }
                        )
                    }
                }
            }
        }
    }
}

/** 历史抽屉中的单条会话：标题（关键词）+ 时间 + 模式 + 收藏 / 删除 */
@Composable
private fun HistoryThreadRow(
    thread: ChatThread,
    isCurrent: Boolean,
    onOpen: () -> Unit,
    onToggleStar: () -> Unit,
    onDelete: () -> Unit
) {
    val timeText = remember(thread.updatedAt) {
        try {
            val sdf = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
            sdf.format(java.util.Date(thread.updatedAt))
        } catch (_: Exception) { "" }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (isCurrent) AppColors.Primary.copy(alpha = 0.10f) else Color.Transparent)
            .clickable { onOpen() }
            .padding(end = 8.dp, top = 9.dp, bottom = 9.dp, start = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 当前会话：左侧竖条 + 淡青底，比只换标题颜色更容易扫到
        Box(
            Modifier
                .width(3.dp)
                .height(26.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (isCurrent) AppColors.Primary else Color.Transparent)
        )
        Spacer(Modifier.width(9.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = thread.title.ifBlank { "新对话" },
                color = if (isCurrent) AppColors.Primary else AppColors.Text,
                fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = "${thread.mode.shortName} · $timeText" + if (isCurrent) " · 当前" else "",
                color = AppColors.TextDim, fontSize = 10.sp, maxLines = 1
            )
        }
        IconButton(onClick = onToggleStar, modifier = Modifier.size(32.dp)) {
            Icon(
                if (thread.starred) Icons.Filled.Star else Icons.Filled.StarBorder,
                contentDescription = "收藏", tint = if (thread.starred) AppColors.Orange else AppColors.TextDim,
                modifier = Modifier.size(16.dp)
            )
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Filled.DeleteOutline, contentDescription = "删除", tint = AppColors.TextDim,
                modifier = Modifier.size(16.dp))
        }
    }
}

/**
 * [v12.27.0] 代码块操作按钮的显示判定：只在「当前模式的产物语言」上给
 * 「应用到原代码 / 直接打包」，避免 Kotlin 模式给 HTML 块挂上编译按钮。
 */
private fun isKotlinSeg(language: String, code: String): Boolean {
    val lang = language.lowercase()
    if (lang in setOf("kotlin", "kt")) return true
    if (lang.isNotBlank() && lang !in setOf("code", "txt", "text")) return false
    return code.contains("fun ") && (code.contains("class ") || code.contains("import android"))
}

private fun isHtmlSeg(language: String, code: String): Boolean {
    if (language.lowercase() == "html") return true
    val head = code.take(400)
    return head.contains("<!DOCTYPE", ignoreCase = true) || head.contains("<html", ignoreCase = true)
}

@Composable
private fun MessageBubble(
    msg: Message,
    isGenerating: Boolean,
    // [v12.27.0] 代码块操作：只有与当前模式语言匹配的块才挂按钮
    devMode: DevMode = DevMode.KOTLIN,
    streaming: Boolean = false,
    onApplyCode: (String, String) -> Unit = { _, _ -> },
    onBuildCode: (String, String) -> Unit = { _, _ -> },
    onDebugDraft: (String, String, String) -> Unit = { _, _, _ -> }
) {
    val isUser = msg.isUser
    // [v12.32.0] ANR 修复：旧实现每次重组对每个气泡都跑一遍分段解析（含全文 lines()），
    // 流式期间每秒十几次 × N 条消息。按 content 缓存，只有真在增长的那条消息才重算。
    val segs = remember(msg.content) { parseMessageSegments(msg.content) }
    // [v11.1] 纯文本用户短消息：气泡宽度随内容收缩（不撑满），文字右对齐
    val isShortUserText = isUser && segs.size == 1 && !segs[0].isCode && segs[0].text.length <= 30
    // [v12.30.0] ANR 修复：长报错日志/长问题清单默认只排 24 行。
    // Compose 的 Text 会把整段交给 StaticLayout 做 LineBreaker，几千字一次布局
    // 就能占主线程 5 秒（日志栈 StaticLayoutFactory → TextLayout → AndroidParagraph）。
    var textFoldExpanded by remember(msg.id) { mutableStateOf(false) }
    val plainLineCount = segs.filter { !it.isCode && !it.isThink }
        .sumOf { it.text.count { c -> c == '\n' } + if (it.text.isNotBlank()) 1 else 0 }
    val foldText = !textFoldExpanded && plainLineCount > 24
    val textMaxLines = if (foldText) 24 else Int.MAX_VALUE

    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if (isUser) {
            // 用户消息：保留气泡，短文本收缩宽度并右对齐
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = AppColors.UserBubble),
                modifier = if (isShortUserText) {
                    Modifier.widthIn(max = 360.dp)  // 短消息气泡随内容收缩，上限 360dp
                } else {
                    Modifier.fillMaxWidth(0.94f)
                }
            ) {
                Column(
                    Modifier.padding(12.dp),
                    horizontalAlignment = if (isShortUserText) Alignment.End else Alignment.Start
                ) {
                    segs.forEach { seg ->
                        if (seg.text.isNotBlank()) {
                            Text(
                                text = seg.text,
                                color = AppColors.UserText,
                                fontSize = 14.sp,
                                lineHeight = 21.sp,
                                maxLines = textMaxLines,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = if (isShortUserText) TextAlign.End else TextAlign.Start
                            )
                        }
                    }
                    if (foldText) {
                        Text(
                            text = "展开全部 ${plainLineCount} 行（长日志折叠显示，不影响发送内容）",
                            color = AppColors.Primary,
                            fontSize = 11.sp,
                            modifier = Modifier.clickable { textFoldExpanded = true }
                        )
                    }
                }
            }
        } else {
            // [v11.1] AI 消息：去掉最外层卡片框，内容直接铺在背景上（代码块自身保留内框）
            Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                if (segs.isEmpty()) {
                    // 生成中的空占位：显示三点呼吸
                    if (isGenerating) TypingDots()
                }
                segs.forEach { seg ->
                    if (seg.isThink) {
                        ThinkSection(seg.text)
                    } else if (seg.isCode) {
                        val matchMode = when (devMode) {
                            DevMode.KOTLIN -> isKotlinSeg(seg.lang, seg.text)
                            DevMode.WEB -> isHtmlSeg(seg.lang, seg.text)
                            // 闲聊模式保持绝对独立：不给代码块挂任何生成/打包入口
                            DevMode.CHAT -> false
                        }
                        val actionable = matchMode && !streaming && !msg.isError
                        CodeBlock(
                            code = seg.text,
                            language = seg.lang,
                            modifier = Modifier.padding(vertical = 4.dp),
                            onApply = if (actionable) ({ onApplyCode(seg.text, seg.lang) }) else null,
                            onBuild = if (actionable) ({ onBuildCode(seg.text, seg.lang) }) else null,
                            // [v12.29.0] 审查未通过的草稿：代码块底部多一条「带着问题排错」，
                            // 点一下就把审查意见当报错日志带进排错模式，代码本身留在原地可打包。
                            onDebug = if (actionable && msg.draft)
                                ({ onDebugDraft(msg.content, seg.text, seg.lang) }) else null,
                            buildLabel = if (devMode == DevMode.WEB) "套壳打包 APK" else "编译打包 APK"
                        )
                    } else if (seg.text.isNotBlank()) {
                        Text(
                            text = seg.text,
                            color = if (msg.isError) AppColors.Red else AppColors.Text,
                            fontSize = 14.sp,
                            lineHeight = 21.sp,
                            maxLines = textMaxLines,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (foldText) {
                    Text(
                        text = "展开全部 ${plainLineCount} 行（长问题清单折叠显示）",
                        color = AppColors.Primary,
                        fontSize = 11.sp,
                        modifier = Modifier.clickable { textFoldExpanded = true }
                    )
                }
                if (msg.status.isNotBlank()) {
                    Text(
                        text = msg.status,
                        color = AppColors.Green,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                // [v13.0] Perplexity 答案引用来源
                if (msg.sources.isNotEmpty()) {
                    SourcesSection(msg.sources)
                }
            }
        }
    }
}

/**
 * [v13.0] Perplexity 答案引用区：一行「来源 N」标题 + 编号来源胶囊，点击展开列表。
 * 刻意限制条数（≤4）与摘要行数，避免增加文本 span / 布局压力（沿用 ANR 防护策略）。
 */
@Composable
private fun SourcesSection(sources: List<com.minillama.SourceRef>) {
    var expanded by remember { mutableStateOf(false) }
    val shown = sources.take(4)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.Surface)
            .clickable { expanded = !expanded }
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "🔗 来源 ${sources.size}",
                color = AppColors.AccentBlue,
                fontSize = 12.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Text(text = if (expanded) "收起" else "展开", color = AppColors.TextDim, fontSize = 11.sp)
        }
        if (!expanded) {
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                shown.forEach { s ->
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(AppColors.SurfaceHigh)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text("${s.ordinal} ${s.source}", color = AppColors.TextDim, fontSize = 10.sp, maxLines = 1)
                    }
                }
            }
        } else {
            Spacer(Modifier.height(6.dp))
            shown.forEach { s ->
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text(
                        "${s.ordinal}. ${s.title}",
                        color = AppColors.Text, fontSize = 12.sp, maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (s.snippet.isNotBlank()) {
                        Text(
                            s.snippet.take(100), color = AppColors.TextDim, fontSize = 11.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TypingDots() {
    val transition = rememberInfiniteTransition(label = "typing")
    val alpha by transition.animateFloat(
        initialValue = 0.3f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "dot"
    )
    Text("● ● ●", color = AppColors.Primary.copy(alpha = alpha), fontSize = 14.sp)
}

/**
 * [v12.11] 思考型模型的 <think> 内容：默认折叠成一行"思考过程"，
 * 点击展开（灰色小字），不再淹没代码正文。
 */
@Composable
private fun ThinkSection(text: String) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(AppColors.UserBubble.copy(alpha = 0.5f))
            .clickable { expanded = !expanded }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = if (expanded) "▾ 思考过程" else "▸ 思考过程（点击展开）",
            color = AppColors.Text.copy(alpha = 0.55f),
            fontSize = 12.sp
        )
        if (expanded) {
            Text(
                text = text,
                color = AppColors.Text.copy(alpha = 0.45f),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun StatusPill(live: com.minillama.LiveInfo) {
    val transition = rememberInfiniteTransition(label = "breath")
    val glow by transition.animateFloat(
        initialValue = 0.45f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "glow"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .background(AppColors.SurfaceHigh.copy(alpha = glow), RoundedCornerShape(50))
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(7.dp).background(AppColors.Green, CircleShape))
        Spacer(Modifier.width(8.dp))
        val label = live.text.ifBlank {
            "生成中… ${live.tokens} tokens · ${String.format("%.1f", live.speed)} token/s"
        }
        // [v11.6] 保留完整名称 token/s（不精简）；强制单行靠 maxLines 限制，不再缩短文案
        Text(
            label, color = AppColors.Text, fontSize = 11.5.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

/**
 * [v15.0.30] 后台编译常驻提示条。
 * 编译面板被关掉但后台仍在编译时，在消息列表顶部悬浮显示；点击回到面板。
 * 用一个轻微呼吸的圆点表示「任务在跑」，避免用户以为卡死或重复点编译。
 */
@Composable
private fun BuildInProgressBanner(
    modifier: Modifier = Modifier,
    elapsedSec: Int,
    isEnv: Boolean,
    onClick: () -> Unit
) {
    val transition = rememberInfiniteTransition(label = "build_bg")
    val glow by transition.animateFloat(
        initialValue = 0.5f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "build_glow"
    )
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            // [v15.0.31] 旧版半透明青底压在代码上字根本看不清；改纯白不透明底 + 深色字，
            // 呼吸动效移到小圆点上，既能看清文字又保留「任务在跑」的感知。
            .background(Color.White)
            .border(1.dp, AppColors.Primary.copy(alpha = 0.6f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(7.dp).background(AppColors.Primary.copy(alpha = glow), CircleShape))
        Spacer(Modifier.width(8.dp))
        Text(
            text = if (isEnv) "环境初始化中 · 保持 Termux 前台" else "后台编译中 ${elapsedSec}s · 点此查看",
            color = AppColors.Text, fontSize = 11.5.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        Spacer(Modifier.width(4.dp))
        Text("›", color = AppColors.TextDim, fontSize = 15.sp)
    }
}

@Composable
private fun BottomBar(
    statusText: String,
    inputFocusRequester: FocusRequester,
    enabled: Boolean,
    isGenerating: Boolean,
    modelReady: Boolean,
    canSaveCode: Boolean = false,
    modelStatus: ModelStatus = ModelStatus.IDLE,
    modelLabel: String,
    currentModelFile: String?,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onPickModel: () -> Unit,
    onNextStep: () -> Unit,
    stepNextEnabled: Boolean,
    stepVisible: Boolean,
    onSave: () -> Unit,
    onClear: () -> Unit = {},
    onSaveExport: () -> Unit = {},
    /** [v13.8] 另存为菜单：打包「对话中生成的代码」为源码 / APK（非贴码弹窗） */
    onBuildApkCode: () -> Unit = {},
    onBuildKotlinCode: () -> Unit = {},
    /** [v15.0.32] Web 模式左下角菜单首位：预览网页效果 */
    onPreviewHtml: () -> Unit = {},
    /** [v14.8] 闲聊模式左下角「对话工具」菜单 */
    onCopyChat: () -> Unit = {},
    onExportChatTxt: () -> Unit = {},
    onShareChat: () -> Unit = {},
    onNewChat: () -> Unit = {},
    onSelectModel: (String) -> Unit = {},
    onQueryModels: () -> List<String> = { emptyList() },
    onOpenModelSheet: () -> Unit = {},
    cloudEnabled: Boolean = false,
    debugAvailable: Boolean = false,
    debugOn: Boolean = false,
    onToggleDebug: () -> Unit = {},
    inputText: String = "",
    onInputChanged: (String) -> Unit = {},
    // [v13.2] 极简重构新增：模式胶囊 / + 菜单
    devMode: DevMode = DevMode.KOTLIN,
    onSelectMode: (DevMode) -> Unit = {},
    onOpenPasteBuild: () -> Unit = {},
    // [v13.3] 云端就绪时的模型名；null = 本地算力（胶囊图标 ☁️/📱 区分）
    cloudLabel: String? = null,
    onAttachImage: () -> Unit = {},
    onOpenLibrary: () -> Unit = {}
) {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    // [v13.9] 打开模型弹窗前收起键盘用：current 必须在 Composable 上下文取
    val focusManager = LocalFocusManager.current
    // [v15.0.31] 点发送后立刻收起软键盘：否则键盘常驻挡住消息区，用户得手动按返回键
    fun submitInput() {
        focusManager.clearFocus()
        if (inputText.isNotBlank()) onSend(inputText.trim())
    }
    var plusMenuOpen by remember { mutableStateOf(false) }
    // [v13.3] 排错/生成期间锁定模式切换：Segment 置灰，选择仍由 Activity toast 拒绝
    val modeLocked = DevMode.modeSwitchLocked(debugOn, isGenerating)

    // [v13.2] Teal → 蓝渐变：发送按钮 / 呼吸进度条 / 激活态胶囊共用一条品牌渐变
    val brandGradient = remember(AppColors.GradientStart, AppColors.GradientEnd) {
        Brush.horizontalGradient(listOf(AppColors.GradientStart, AppColors.GradientEnd))
    }
    // 排错提示是常驻说明，不该闪呼吸灯；其余状态（预热/加载/切换）才闪。
    val showBreathing = statusText.isNotBlank() && !statusText.startsWith("排错模式")
    // [v13.2] 呼吸灯：0.35 → 1 alpha，900ms 反向循环。仅预热/加载时显示，不占输入区文字。
    // [v15.0.24] 原实现无条件创建无限动画，空闲期仍在后台循环触发重组；改为仅在需要显示时创建，结束态即停止
    val breathe: Float = if (showBreathing) {
        rememberInfiniteTransition(label = "prewarm").animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "breathe"
        ).value
    } else 1f
    val canExport = !modelReady || canSaveCode

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(AppColors.Bg)
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)
            .navigationBarsPadding()
            .imePadding()
    ) {
        // ① 模式 Segment Control（左）+ 算力标签 / 排错胶囊（右）：唯一模式入口，不再重复
        // [v13.4] 三个控件统一规格：高 32dp / 圆角 16dp / SurfaceHigh 底 / 12sp 字，无描边
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // [v13.3] Segment Control：Kotlin / Web / 闲聊 单选，锁定态整组置灰
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(AppColors.SurfaceHigh)
                    .alpha(if (modeLocked) 0.4f else 1f)
                    .padding(2.dp)
            ) {
                listOf(DevMode.KOTLIN, DevMode.WEB, DevMode.CHAT).forEach { mode ->
                    val selected = mode == devMode
                    Box(
                        modifier = Modifier
                            .height(28.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (selected) AppColors.Primary else Color.Transparent)
                            .clickable(enabled = !modeLocked && !selected) { onSelectMode(mode) }
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = mode.shortName,
                            color = if (selected) AppColors.OnPrimary else AppColors.TextDim,
                            fontSize = 12.sp, maxLines = 1
                        )
                    }
                }
            }
            Spacer(Modifier.weight(1f))

            // [v13.3] 算力状态胶囊：常驻标明当前算力（☁️ 云端 X / 📱 本地 X），点开模型弹窗
            // [v15.0.21] widthIn 硬上限：即使模型名异常长也把胶囊宽度锁死，
            // 绝不让右侧 🐞 排错胶囊被挤出 Row 而变形。
            // [v15.0.35] 本地态改为显示具体模型简称（如 Qwen2.5 1.5B），上限放宽到 152dp 容纳模型名
            Row(
                modifier = Modifier
                    .height(32.dp)
                    .widthIn(max = 152.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(AppColors.SurfaceHigh)
                    .clickable(enabled = modelStatus != ModelStatus.LOADING) {
                        // [v13.9] 打开模型弹窗前收起软键盘：键盘弹出时弹窗被顶起，底部本地模型列表不可见
                        focusManager.clearFocus(force = true)
                        (context as? android.app.Activity)?.window?.decorView?.let { v ->
                            val imm = context.getSystemService(
                                android.content.Context.INPUT_METHOD_SERVICE
                            ) as? android.view.inputmethod.InputMethodManager
                            imm?.hideSoftInputFromWindow(v.windowToken, 0)
                        }
                        if (onQueryModels().isEmpty() && !cloudEnabled) {
                            Toast.makeText(context, "请先在设置中授权文件夹并扫描模型", Toast.LENGTH_SHORT).show()
                        } else {
                            onOpenModelSheet()
                        }
                    }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = if (cloudLabel.isNullOrEmpty()) "📱" else "☁️", fontSize = 12.sp)
                Spacer(Modifier.width(4.dp))
                Text(
                    text = when {
                        modelStatus == ModelStatus.LOADING -> "加载中…"
                        !cloudLabel.isNullOrEmpty() -> cloudLabel
                        // [v15.0.35] 本地态显示当前模型简称（如 Qwen2.5 1.5B），不再笼统显示「本地模型」
                        else -> currentModelFile?.let { shortModelLabel(it) } ?: "本地模型"
                    },
                    color = if (modelStatus == ModelStatus.LOADING) AppColors.Orange else AppColors.Text,
                    fontSize = 12.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Icon(
                    Icons.Filled.ExpandMore, contentDescription = "切换模型",
                    tint = AppColors.TextDim, modifier = Modifier.size(13.dp)
                )
            }

            // 排错胶囊（仅 Kotlin/Web；开启 = Teal 实心）
            if (debugAvailable) {
                Spacer(Modifier.width(6.dp))
                // [v15.0.21] minWidth 保护：模型名再长也不压缩本胶囊，避免 🐞 按钮被挤成圆形
                Row(
                    modifier = Modifier
                        .height(32.dp)
                        .widthIn(min = 62.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (debugOn) AppColors.GradientStart else AppColors.SurfaceHigh)
                        .clickable { onToggleDebug() }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("🐞", fontSize = 12.sp)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (debugOn) "排错中" else "排错",
                        color = if (debugOn) AppColors.OnPrimary else AppColors.TextDim,
                        fontSize = 12.sp, maxLines = 1
                    )
                }
            }
        }

        // ② 青蓝渐变呼吸进度条：预热/加载时在输入框正上方，无文字、不挤压输入区
        if (showBreathing) {
            Spacer(Modifier.height(5.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .padding(horizontal = 2.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .alpha(breathe)
                    .background(brandGradient)
            )
        }
        Spacer(Modifier.height(8.dp))

        // ③ 悬浮输入框：巨大圆角矩形 + 柔和阴影，像浮在深黑底上
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(
                    elevation = 16.dp,
                    shape = RoundedCornerShape(28.dp),
                    ambientColor = Color.Black,
                    spotColor = Color.Black
                )
                .clip(RoundedCornerShape(28.dp))
                .background(AppColors.Surface)
                .border(1.dp, AppColors.Divider, RoundedCornerShape(28.dp))
                .padding(start = 8.dp, end = 8.dp, top = 7.dp, bottom = 8.dp),
            // [v13.4] 图标上下居中：+ / 发送按钮不再贴底，与单行文字同一水平线
            verticalAlignment = Alignment.CenterVertically
    ) {
            // [v14.8] 左下角按模式分流：
            //   · 闲聊模式 → 对话气泡图标 +「对话工具」菜单（复制/导出TXT/分享/新建对话）
            //   · 代码模式 → 另存为图标 +「打包源码/APK」菜单（保持 v13.8 行为不变）
            val isChat = devMode == DevMode.CHAT
            Box {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(AppColors.SurfaceHigh)
                        .clickable { plusMenuOpen = true },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (isChat) Icons.Filled.Chat else Icons.Filled.SaveAs,
                        contentDescription = if (isChat) "对话工具" else "另存为",
                        tint = AppColors.Text, modifier = Modifier.size(22.dp)
                    )
                }
                DropdownMenu(
                    expanded = plusMenuOpen,
                    onDismissRequest = { plusMenuOpen = false },
                    offset = androidx.compose.ui.unit.DpOffset(0.dp, (-6).dp),
                    shape = RoundedCornerShape(16.dp),
                    containerColor = AppColors.SurfaceHigh,
                    tonalElevation = 0.dp,
                    shadowElevation = 14.dp,
                    border = androidx.compose.foundation.BorderStroke(1.dp, AppColors.Divider),
                    modifier = Modifier.widthIn(min = 190.dp)
                ) {
                    if (isChat) {
                        // [v14.8] 闲聊：这四个动作都是对「对话文本」的操作，与代码打包彻底解耦
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null, tint = AppColors.TextDim, modifier = Modifier.size(18.dp)) },
                            text = { Text("复制对话", color = AppColors.Text, fontSize = 13.sp) },
                            onClick = { plusMenuOpen = false; onCopyChat() }
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Filled.Description, contentDescription = null, tint = AppColors.TextDim, modifier = Modifier.size(18.dp)) },
                            text = { Text("导出为 TXT", color = AppColors.Text, fontSize = 13.sp) },
                            onClick = { plusMenuOpen = false; onExportChatTxt() }
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Filled.Share, contentDescription = null, tint = AppColors.TextDim, modifier = Modifier.size(18.dp)) },
                            text = { Text("分享对话", color = AppColors.Text, fontSize = 13.sp) },
                            onClick = { plusMenuOpen = false; onShareChat() }
                        )
                        // [v15.0.26] 闲聊菜单不再放「新建对话」：右上角＋是唯一新建入口
                    } else {
                        // [v15.0.32] Web 模式：预览网页效果移到左下角菜单首位（设置里已移除）
                        if (devMode == DevMode.WEB) {
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Filled.Visibility, contentDescription = null, tint = AppColors.TextDim, modifier = Modifier.size(18.dp)) },
                                text = { Text("预览网页效果", color = AppColors.Text, fontSize = 13.sp) },
                                onClick = { plusMenuOpen = false; onPreviewHtml() }
                            )
                        }
                        // [v13.8] 两项均针对「编程生成的代码」，不打开贴码弹窗
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Filled.Description, contentDescription = null, tint = AppColors.TextDim, modifier = Modifier.size(18.dp)) },
                            text = { Text("打包为源码", color = AppColors.Text, fontSize = 13.sp) },
                            enabled = canExport,
                            onClick = {
                                plusMenuOpen = false
                                if (modelReady) onSaveExport() else onPickModel()
                            }
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Filled.Android, contentDescription = null, tint = AppColors.TextDim, modifier = Modifier.size(18.dp)) },
                            text = { Text("打包为 APK", color = AppColors.Text, fontSize = 13.sp) },
                            enabled = true,
                            onClick = {
                                plusMenuOpen = false
                                if (devMode == DevMode.WEB) onBuildApkCode() else onBuildKotlinCode()
                            }
                        )
                    }
                }
            }

            // 中间文字输入区：无边框，Placeholder 恒定，任何状态可打字
            OutlinedTextField(
                value = inputText,
                onValueChange = { onInputChanged(it) },
                enabled = true,
                placeholder = {
                    Text("输入编程需求…", color = AppColors.TextDim, fontSize = 14.sp, maxLines = 1)
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 46.dp, max = 132.dp)
                    .focusRequester(inputFocusRequester)
                    .padding(horizontal = 4.dp),
                shape = RoundedCornerShape(20.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    disabledBorderColor = Color.Transparent,
                    cursorColor = AppColors.Primary,
                    focusedTextColor = AppColors.Text,
                    unfocusedTextColor = AppColors.Text
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                keyboardActions = KeyboardActions(),
                maxLines = 5
            )
            Spacer(Modifier.width(4.dp))

            // [v13.6] 生成中停止按钮：红色 → Teal 品牌色；外圈渐变弧线持续旋转表示生成中，内部方块用于停止
            when {
                isGenerating -> {
                val stopSpin by rememberInfiniteTransition(label = "stopRing").animateFloat(
                    initialValue = 0f, targetValue = 360f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(1100, easing = LinearEasing),
                        repeatMode = RepeatMode.Restart
                    ),
                    label = "stopSpin"
                )
                Box(
                    modifier = Modifier
                        .size(50.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onStop()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    // 外圈：Teal→蓝渐变圆弧，随生成进度持续旋转
                    Canvas(modifier = Modifier.matchParentSize().graphicsLayer { rotationZ = stopSpin }) {
                        drawArc(
                            brush = Brush.sweepGradient(
                                listOf(AppColors.GradientStart, AppColors.GradientEnd, AppColors.GradientStart)
                            ),
                            startAngle = 0f, sweepAngle = 285f, useCenter = false,
                            topLeft = Offset(2.dp.toPx(), 2.dp.toPx()),
                            size = Size(size.width - 4.dp.toPx(), size.height - 4.dp.toPx()),
                            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                    // 内部停止方块：品牌 Teal（不再红色）
                    Box(
                        Modifier
                            .size(15.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(AppColors.GradientStart)
                    )
                }
            }

                // [v13.3] 分步模式：发送按钮临时变「下一步」（原胶囊行移除，收进按钮位）
                stepVisible && stepNextEnabled -> Box(
                    modifier = Modifier
                        .size(50.dp)
                        .clip(CircleShape)
                        .background(brandGradient)
                        .clickable { onNextStep() },
                    contentAlignment = Alignment.Center
                ) {
                    Text("▶", color = AppColors.OnPrimary, fontSize = 16.sp)
                }

                debugOn -> Box(
                    modifier = Modifier
                        .size(50.dp)
                        .clip(CircleShape)
                        .background(brandGradient)
                        .clickable(enabled = enabled) { submitInput() },
                    contentAlignment = Alignment.Center
                ) {
                    Text("🐞", fontSize = 20.sp)
                }

                else -> Box(
                    modifier = Modifier
                        .size(50.dp)
                        .clip(CircleShape)
                        .background(if (enabled) brandGradient else Brush.horizontalGradient(listOf(AppColors.Divider, AppColors.Divider)))
                        .clickable(enabled = enabled) {
                            if (inputText.isNotBlank()) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                submitInput()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send, contentDescription = "发送",
                        tint = AppColors.OnPrimary, modifier = Modifier.size(19.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(5.dp))
        Text(
            "AI 生成，仅供参考。",
            color = AppColors.TextDim.copy(alpha = 0.55f),
            fontSize = 10.sp,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )
    }
}

/**
 * [v12.34.0] 模型 chip 短名：短名称 + 核心参数（如 Qwen2.5 1.5B / Qwen3 4B），
 * 一眼判断速度与上下文限制。去掉 -coder / -instruct 等冗长后缀与量化代号，
 * 只保留「模型族 + 参数规模」。列表下拉也复用，保持全 App 一致。
 */
private fun shortModelLabel(name: String): String =
    com.minillama.compactModelLabel(name)

@Composable
private fun BackToBottomFab(modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .size(44.dp)
            .background(AppColors.Primary, CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Filled.ArrowDownward, contentDescription = "回到底部", tint = AppColors.OnPrimary)
    }
}

/**
 * [v13.4] 空状态极简化：移除中间的快捷卡 Carousel（图标 + 文字），只保留居中标题与副标题。
 */
@Composable
private fun EmptyHint() {
    // [v15.0.26] 按用户要求去掉中间那三张示例指令卡，回到最简空状态：
    // 只留 Logo + 一句话，不堆砌引导内容。
    val logoBrush = remember(AppColors.GradientStart, AppColors.GradientEnd) {
        Brush.horizontalGradient(listOf(AppColors.GradientStart, AppColors.GradientEnd))
    }
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier.size(54.dp).clip(CircleShape).background(logoBrush),
            contentAlignment = Alignment.Center
        ) {
            Text("</>", color = AppColors.OnPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "有什么可以帮你？",
            color = AppColors.Text,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "AI 编程助手 · 写代码 · 排错 · 问答",
            color = AppColors.TextDim,
            fontSize = 12.sp,
            textAlign = TextAlign.Center
        )
    }
}

/**
 * [v12.35.0] 云端大模型独立配置页：从设置抽屉点入，占满全屏（状态栏下）。
 * 预设服务商单选 → 填 API Key（含申请链接提示）→ 选/填模型 → 启用开关 → 保存。
 * 所有编辑都是本地草稿 state，点「保存并启用」才交给 Activity 落盘并生效。
 */
@Composable
private fun CloudConfigScreen(vm: ChatViewModel, actions: ChatActions) {
    val saved by vm.cloudConfig.collectAsState()
    var cfg by remember(saved) { mutableStateOf(saved) }
    val ctx = LocalContext.current
    val provider = CloudProviders.byId(cfg.providerId)
    var keyVisible by remember { mutableStateOf(false) }
    var modelMenuOpen by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AppColors.Bg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(Modifier.fillMaxSize()) {
            // 顶栏：返回 + 标题
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { vm.setCloudConfigOpen(false) }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = AppColors.Text)
                }
                Spacer(Modifier.width(4.dp))
                Column(Modifier.weight(1f)) {
                    Text("☁️ 云端大模型", color = AppColors.Text, fontSize = 18.sp)
                    Text(
                        "预设服务商 · OpenAI 兼容协议 · 密钥仅存本机",
                        color = AppColors.TextDim, fontSize = 11.sp
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Divider()

            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp)
            ) {
                // ===== [v13.5.0] Token 管家：余额总览 + 轮换开关 =====
                Text("🔐 额度管家", color = AppColors.Primary, fontSize = 13.sp)
                Text(
                    "API Key 仅混淆保存在本机，绝不上传任何第三方服务器",
                    color = AppColors.TextDim, fontSize = 10.sp,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Spacer(Modifier.height(6.dp))
                var balances by remember { mutableStateOf<List<com.minillama.BalanceRow>?>(null) }
                var queryingBalances by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = {
                            queryingBalances = true
                            scope.launch {
                                balances = actions.onQueryBalances()
                                queryingBalances = false
                            }
                        },
                        enabled = !queryingBalances,
                        colors = ButtonDefaults.buttonColors(containerColor = AppColors.SurfaceHigh),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            if (queryingBalances) "查询中…" else "查询已填 Key 余额",
                            color = AppColors.Primary, fontSize = 12.sp
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "额度耗尽自动轮换的前提：至少两家已填 Key",
                        color = AppColors.TextDim, fontSize = 10.sp
                    )
                }
                balances?.let { rows ->
                    Spacer(Modifier.height(6.dp))
                    if (rows.isEmpty()) {
                        Text("还没有已填 Key 的服务商", color = AppColors.TextDim, fontSize = 11.sp)
                    } else {
                        rows.forEach { r ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(r.providerName, color = AppColors.Text, fontSize = 12.sp, modifier = Modifier.weight(1f))
                                Text(
                                    r.balanceText,
                                    color = if (r.ok) AppColors.Green else AppColors.TextDim, fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))

                Text("① 选择服务商", color = AppColors.Primary, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                // [v12.36.0] 按国内 / 国外 / 自定义三段展示，国外标注需外网
                ProviderGroup.values().forEach { group ->
                    val list = CloudProviders.byGroup(group)
                    if (list.isEmpty()) return@forEach
                    Text(
                        group.label,
                        color = if (group == ProviderGroup.CUSTOM) AppColors.Primary else AppColors.TextDim,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                    )
                    list.forEach { p ->
                        val selected = p.id == cfg.providerId
                        val epPreview = if (p.id == CUSTOM_PROVIDER_ID) {
                            if (cfg.customEndpoint.isNotBlank()) cfg.customEndpoint
                            else "填写任意 OpenAI 兼容接口地址"
                        } else p.endpoint.substringBefore("/chat/").removePrefix("https://")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) AppColors.PrimaryDim else AppColors.SurfaceHigh)
                                .border(
                                    1.dp,
                                    if (selected) AppColors.Primary else AppColors.Divider,
                                    RoundedCornerShape(12.dp)
                                )
                                .clickable {
                                    if (!selected) {
                                        cfg = cfg.copy(
                                            providerId = p.id,
                                            model = p.defaultModels.firstOrNull().orEmpty(),
                                            // [v13.5.0] 从 Token 管家预填该平台已存 Key（本机多平台库）
                                            apiKey = actions.onQuerySavedKey(p.id)
                                        )
                                        testResult = null
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(selectedColor = AppColors.Primary)
                            )
                            Spacer(Modifier.width(6.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.name, color = AppColors.Text, fontSize = 14.sp)
                                Text(epPreview,
                                    color = AppColors.TextDim, fontSize = 10.sp, maxLines = 1)
                            }
                        }
                    }
                }

                // [v12.36.0] 自定义服务商：单独填接口地址（支持只填 base URL，自动补全）
                if (provider?.id == CUSTOM_PROVIDER_ID) {
                    Spacer(Modifier.height(18.dp))
                    Text("② 接口地址", color = AppColors.Primary, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = cfg.customEndpoint,
                        onValueChange = { cfg = cfg.copy(customEndpoint = it); testResult = null },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("如 https://api.example.com/v1", fontSize = 12.sp) },
                        colors = wizardFieldColors()
                    )
                    val preview = CloudProviders.parseEndpoint(cfg.customEndpoint)
                    if (preview.isNotBlank()) {
                        Text("实际请求：$preview", color = AppColors.TextDim, fontSize = 10.sp,
                            modifier = Modifier.padding(top = 4.dp))
                    }
                }

                Spacer(Modifier.height(18.dp))
                val keyLabel = if (provider?.keyOptional == true) "③ API Key（选填）" else "② API Key"
                Text(keyLabel, color = AppColors.Primary, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = cfg.apiKey,
                    onValueChange = { cfg = cfg.copy(apiKey = it); testResult = null },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = {
                        Text(if (provider?.keyOptional == true) "自建服务可留空；有鉴权则填 Key"
                             else "粘贴服务商控制台申请的 API Key", fontSize = 12.sp)
                    },
                    visualTransformation = if (keyVisible)
                        androidx.compose.ui.text.input.VisualTransformation.None
                    else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(onClick = { keyVisible = !keyVisible }) {
                            Text(if (keyVisible) "隐藏" else "显示", fontSize = 12.sp)
                        }
                    },
                    colors = wizardFieldColors()
                )
                provider?.let { p ->
                    if (p.keyUrl.isNotBlank()) {
                        TextButton(onClick = {
                            try {
                                ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse(p.keyUrl)))
                            } catch (_: Exception) {
                                Toast.makeText(ctx, "无法打开浏览器，请手动访问：${p.keyUrl}", Toast.LENGTH_LONG).show()
                            }
                        }) {
                            Text("去 ${p.name.substringBefore("（")} 控制台申请 Key ↗", fontSize = 12.sp)
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                val modelLabel = if (provider?.keyOptional == true) "④ 模型名" else "③ 模型名"
                Text(modelLabel, color = AppColors.Primary, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                if (provider?.id == CUSTOM_PROVIDER_ID) {
                    // 自定义服务商：无预设候选，直接填模型名
                    OutlinedTextField(
                        value = cfg.model,
                        onValueChange = { cfg = cfg.copy(model = it); testResult = null },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("输入服务端支持的模型名，如 qwen2.5-coder:7b", fontSize = 12.sp) },
                        colors = wizardFieldColors()
                    )
                } else if (provider != null) {
                    provider.defaultModels.forEach { m ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 40.dp)
                                .clickable { cfg = cfg.copy(model = m); testResult = null },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = cfg.model == m,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(selectedColor = AppColors.Primary)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(m, color = if (cfg.model == m) AppColors.Primary else AppColors.Text, fontSize = 13.sp)
                        }
                    }
                    TextButton(onClick = { modelMenuOpen = !modelMenuOpen }) {
                        Text(if (modelMenuOpen) "收起自定义" else "＋ 自定义模型名", fontSize = 12.sp)
                    }
                    if (modelMenuOpen) {
                        OutlinedTextField(
                            value = cfg.model,
                            onValueChange = { cfg = cfg.copy(model = it); testResult = null },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            placeholder = { Text("输入服务商支持的模型名", fontSize = 12.sp) },
                            colors = wizardFieldColors()
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                // [v14.0] 「启用云端」开关已移到设置抽屉（联网增强下方），此处不再重复
                // [v13.5.0] Token 轮换开关：额度耗尽自动切换到其它已填 Key 的云端模型
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("额度耗尽自动切换（Token 轮换）",
                        color = AppColors.Text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Switch(
                        checked = cfg.rotationEnabled,
                        onCheckedChange = { cfg = cfg.copy(rotationEnabled = it) },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = AppColors.OnPrimary,
                            checkedTrackColor = AppColors.Primary,
                            uncheckedThumbColor = AppColors.TextDim,
                            uncheckedTrackColor = AppColors.Divider
                        )
                    )
                }
                Text(
                    "当前模型返回 402/429/欠费时，自动按已填 Key 的服务商顺序切换并重发同一请求（24h 内不回切已耗尽模型）。",
                    color = AppColors.TextDim, fontSize = 11.sp,
                    modifier = Modifier.padding(top = 2.dp)
                )

                testResult?.let { r ->
                    Spacer(Modifier.height(10.dp))
                    Text(r, color = if (r.startsWith("✓")) AppColors.Green else AppColors.Orange, fontSize = 12.sp)
                }

                Spacer(Modifier.height(20.dp))
            }

            // 底部操作条：测试连接 + 保存
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(AppColors.SurfaceHigh)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        if (!cfg.isReady) {
                            testResult = if (cfg.keyOptional) "✗ 请填写接口地址并选择模型"
                                         else "✗ 请先填 API Key 并选择模型"
                        } else {
                            testing = true; testResult = "正在连接…"
                            scope.launch {
                                val msg = actions.onTestCloudConfig(cfg)
                                testResult = msg; testing = false
                            }
                        }
                    },
                    enabled = !testing,
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.SurfaceHigh),
                    modifier = Modifier.weight(1f)
                ) { Text("测试连接", color = AppColors.Primary, fontSize = 13.sp) }
                Button(
                    onClick = {
                        actions.onSaveCloudConfig(cfg)
                        vm.setCloudConfigOpen(false)
                        Toast.makeText(ctx, if (cfg.enabled) "云端模型已启用" else "已保存（未启用）", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.Primary),
                    modifier = Modifier.weight(1f)
                ) { Text("保存", color = AppColors.OnPrimary, fontSize = 13.sp) }
            }
        }
    }
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Divider))
}

@Composable
private fun SettingsDrawer(vm: ChatViewModel, actions: ChatActions) {
    val searchOn by vm.searchOn.collectAsState()
    val gpu by vm.gpuLayers.collectAsState()
    val modelInfo by vm.modelInfo.collectAsState()
    // [v14.0] 本地模型库副行显示当前简洁模型名
    val localModelFile by vm.loadedModelFile.collectAsState()
    // [v12.18.5] 设置页底部版本号：直接读已安装 APK 的 versionName/versionCode，
    // 反馈问题时一眼确认装的是哪一版（不依赖 BuildConfig，避免多开一个生成类）。
    val appCtx = LocalContext.current
    val versionText = remember(appCtx) {
        try {
            val pi = appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
            "版本 ${pi.versionName ?: "—"} (${pi.longVersionCode})"
        } catch (_: Throwable) {
            "版本 —"
        }
    }
    // [v11.2] 本地模型副本占用（进入设置时算一次）
    var cacheMb by remember { mutableStateOf(-1L) }
    LaunchedEffect(Unit) { cacheMb = actions.onQueryModelCacheMb() }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                vm.setSettingsOpen(false)
            },
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .heightIn(max = maxHeight - 40.dp)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = AppColors.Surface)
        ) {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 18.dp)
            ) {
                // 标题行
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("设置", color = AppColors.Text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f))
                    IconButton(onClick = { vm.setSettingsOpen(false) }, modifier = Modifier.size(MIN_TOUCH)) {
                        Icon(Icons.Filled.Close, contentDescription = "关闭设置", tint = AppColors.TextDim)
                    }
                }

                // ===== 组 1：推理性能 =====
                // [v15.0.32] 分组重构：GPU 档位 + 可折叠说明，长说明默认收起，不再一屏堆满小字。
                SettingsSection("推理性能", Icons.Filled.Memory) {
                    val gpuValues = remember { listOf(0, 8, 12, 16, 20) }
                    var pendingGpuIdx by remember(gpu) {
                        mutableStateOf(gpuValues.indexOf(gpu).let { if (it < 0) 0 else it })
                    }
                    val pendingGpu = gpuValues[pendingGpuIdx]
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("GPU 加速层数", color = AppColors.Text, fontSize = 14.sp)
                            // [v15.0.35] 注明作用范围：仅本地模型生效，避免用户误以为对云端也加速
                            Text(
                                "仅本地模型生效 · 云端走服务器不受影响",
                                color = AppColors.TextDim, fontSize = 10.sp
                            )
                        }
                        Text(
                            if (pendingGpu == 0) "0 层 · 纯 CPU" else "$pendingGpu 层",
                            color = AppColors.Primary, fontSize = 12.sp
                        )
                    }
                    Slider(
                        value = pendingGpuIdx.toFloat(),
                        onValueChange = { pendingGpuIdx = it.roundToInt().coerceIn(0, gpuValues.lastIndex) },
                        onValueChangeFinished = {
                            if (pendingGpu != gpu) actions.onSetGpu(pendingGpu)
                        },
                        valueRange = 0f..gpuValues.lastIndex.toFloat(),
                        steps = gpuValues.size - 2,
                        colors = SliderDefaults.colors(
                            thumbColor = AppColors.Primary,
                            activeTrackColor = AppColors.Primary,
                            inactiveTrackColor = AppColors.Divider
                        )
                    )
                    // [v15.0.33] 去掉刻度数字行：顶部已实时显示当前层数，刻度属冗余视觉噪音
                }

                // ===== 组 2：模型与云端 =====
                // [v15.0.32] 「启用云端」开关与「云端大模型」配置归到同一组，相近原则。
                SettingsSection("模型与云端", Icons.Filled.CloudQueue) {
                    val indexedCount = actions.onQueryIndexedCount()
                    DrawerRow(
                        "本地模型库${if (indexedCount > 0) "（已扫描 $indexedCount 个）" else ""}",
                        sub = localModelFile?.let { shortModelLabel(it) },
                        icon = Icons.Filled.PhoneAndroid
                    ) {
                        vm.setSettingsOpen(false); actions.onAuthorizeFolder()
                    }
                    val cloudCfg by vm.cloudConfig.collectAsState()
                    DrawerSwitchRow(
                        "启用云端（发送将走网络）", cloudCfg.enabled,
                        { actions.onSaveCloudConfig(cloudCfg.copy(enabled = it)) },
                        icon = Icons.Filled.Language
                    )
                    val connectedCount = actions.onQueryConnectedCount()
                    DrawerRow(
                        if (cloudCfg.enabled && cloudCfg.provider != null)
                            "云端大模型（已接入 $connectedCount 个）"
                        else "云端大模型（未启用 · 已接入 $connectedCount 个）",
                        sub = if (cloudCfg.enabled && cloudCfg.provider != null)
                            "${cloudCfg.provider!!.name} · ${cloudCfg.model}" else null,
                        icon = Icons.Filled.CloudQueue
                    ) {
                        vm.setSettingsOpen(false)
                        vm.setCloudConfigOpen(true)
                    }
                }

                // ===== 组 3：工具与扩展 =====
                // [v15.0.32] 「预览网页效果」已移到 Web 模式左下角菜单首位，设置里不再重复。
                SettingsSection("工具与扩展", Icons.Filled.Build) {
                    DrawerSwitchRow("联网增强 (RAG)", searchOn, { actions.onToggleSearch(it) },
                        icon = Icons.Filled.Language)
                    val reloadAfterCompile by vm.reloadAfterCompile.collectAsState()
                    DrawerSwitchRow("编译后自动重载模型", reloadAfterCompile,
                        { actions.onToggleReloadAfterCompile(it) },
                        icon = Icons.Filled.Refresh)
                    val termuxState by vm.termuxState.collectAsState()
                    val termuxReady by vm.termuxEnvReady.collectAsState()
                    DrawerRow(
                        "Termux 编译（完整 Android 工程）",
                        sub = when (termuxState.stage) {
                            TermuxStage.IDLE -> if (termuxReady) "已就绪 · 可直接编译" else "首次使用需配置"
                            TermuxStage.ENV_RUNNING -> "环境初始化中 · 请保持 Termux 前台"
                            TermuxStage.BUILDING -> "编译中… ${termuxState.elapsedSec}s"
                            TermuxStage.SUCCESS -> "编译成功 · 可安装"
                            TermuxStage.FAILED -> "上次失败 · 查看日志"
                        },
                        icon = Icons.Filled.Build
                    ) {
                        vm.setSettingsOpen(false)
                        actions.onOpenTermuxBuild()
                    }
                }

                // ===== 组 4：维护 =====
                // [v15.0.32] 退出模型 / 清理缓存两个高代价操作隔离到独立分组。
                SettingsSection("维护", Icons.Filled.CleaningServices) {
                    if (modelInfo.ready) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.dp, AppColors.Red.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                .clickable { vm.setSettingsOpen(false); actions.onExitModel() },
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Logout, contentDescription = null, tint = AppColors.Red,
                                    modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("退出模型", color = AppColors.Red, fontSize = 14.sp)
                            }
                        }
                    } else {
                        DrawerRow("加载 / 切换模型", icon = Icons.Filled.PhoneAndroid) {
                            vm.setSettingsOpen(false); actions.onToggleModel()
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    var confirmClean by remember { mutableStateOf(false) }
                    Row(
                        modifier = Modifier.fillMaxWidth().height(MIN_TOUCH),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.CleaningServices, contentDescription = null, tint = AppColors.TextDim,
                            modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(
                            if (cacheMb >= 0) "清理模型缓存（占用 $cacheMb MB）" else "清理模型缓存",
                            color = AppColors.Text, fontSize = 14.sp, modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { confirmClean = true }) {
                            Text("清理", color = AppColors.Primary, fontSize = 13.sp)
                        }
                    }
                    if (confirmClean) {
                        AlertDialog(
                            onDismissRequest = { confirmClean = false },
                            title = { Text("确认清理？", color = AppColors.Text, fontSize = 16.sp) },
                            text = {
                                Text(
                                    "将删除本地模型副本${if (cacheMb >= 0) "（$cacheMb MB）" else ""}，之后可在设置中重新扫描加载。",
                                    color = AppColors.TextDim, fontSize = 13.sp, lineHeight = 19.sp
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    confirmClean = false
                                    vm.setSettingsOpen(false)
                                    actions.onCleanModelCache()
                                    cacheMb = actions.onQueryModelCacheMb()
                                }) { Text("确认清理", color = AppColors.Red) }
                            },
                            dismissButton = {
                                TextButton(onClick = { confirmClean = false }) { Text("取消", color = AppColors.TextDim) }
                            },
                            containerColor = AppColors.Surface
                        )
                    }
                }

                // [v15.0.33] 三段长说明统一收进底部一个折叠区，主列表不再被小字打断
                Spacer(Modifier.height(10.dp))
                ExpandableNote(
                    "· GPU 加速层数：仅对本地模型生效，云端模型在服务器推理、不受此值影响。0 = 纯 CPU 最稳；层数越大越快，部分 Adreno 机型 ≥16 层可能复读乱码，可拖回 0 层。\n" +
                        "· 云端：关闭后自动切回本地模型；配置与 API Key 会保留，随时可重新打开。\n" +
                        "· 编译后自动重载模型：端侧编译需 1~2GB 内存，编译前临时释放本地模型；开启后编译完自动重载（较慢），关闭则提示手动点模型标签重载。",
                    label = "使用说明"
                )

                // [v12.18.5] 底部版本号
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Divider))
                Spacer(Modifier.height(10.dp))
                Text(
                    versionText,
                    color = AppColors.TextDim,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

/**
 * [v15.0.32] 设置分组标题：小图标 + 主色小标题，替代旧版每条画线的平铺结构。
 */
@Composable
private fun SettingsSection(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = AppColors.Primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(title, color = AppColors.Primary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(2.dp))
        Column(content = content)
    }
}

/**
 * [v15.0.32] 可折叠说明：默认只显示一行「ⓘ 说明」，点开才展开长文。
 * 人机交互上的渐进披露——把大段解释从主视线移走，需要时再看。
 */
@Composable
private fun ExpandableNote(text: String, label: String = "说明") {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    expanded = !expanded
                }
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.Info, contentDescription = null, tint = AppColors.TextDim,
                modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                if (expanded) "收起$label" else label,
                color = AppColors.TextDim, fontSize = 11.sp
            )
            Icon(
                if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null, tint = AppColors.TextDim, modifier = Modifier.size(14.dp)
            )
        }
        if (expanded) {
            Text(
                text, color = AppColors.TextDim, fontSize = 11.sp, lineHeight = 16.sp,
                modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 6.dp)
            )
        }
    }
}

@Composable
private fun DrawerRow(
    label: String,
    sub: String? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit
) {
    // [v13.9] sub 非空时两行展示：主标题 + 副标题（副标题单行省略），高度放开为最小值
    // [v15.0.32] icon 非空时在左侧显示统一线性图标，替代旧版混用的 emoji
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MIN_TOUCH)
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = AppColors.TextDim, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
        }
        if (sub == null) {
            Text(label, color = AppColors.Text, fontSize = 14.sp)
        } else {
            Column(Modifier.weight(1f)) {
                Text(label, color = AppColors.Text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(
                    sub, color = AppColors.TextDim, fontSize = 11.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun DrawerSwitchRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(MIN_TOUCH),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = AppColors.TextDim, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
        }
        Text(label, color = AppColors.Text, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = AppColors.OnPrimary,
                checkedTrackColor = AppColors.Primary,
                uncheckedThumbColor = AppColors.TextDim,
                uncheckedTrackColor = AppColors.Divider
            )
        )
    }
}

@Composable
private fun SaveDialog(vm: ChatViewModel, actions: ChatActions) {
    val items by vm.saveItems.collectAsState()
    val hasExport by vm.saveHasExport.collectAsState()
    val devMode by vm.devMode.collectAsState()
    val isGenerating by vm.isGenerating.collectAsState()
    // [v12.24.3] 三项产出从轻到重：①导出源码文件 ②导出项目源码 ZIP ③一键打包 APK。
    // 闲聊模式不产出代码，三项均隐藏。
    val fileLabel = when (devMode) {
        DevMode.WEB -> "★ 导出为 HTML 文件"
        DevMode.KOTLIN -> "★ 导出为 Kotlin 文件"
        DevMode.CHAT -> null
    }
    val buildLabel = if (devMode != DevMode.CHAT) "★ 一键打包 APK" else null
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                vm.setSaveDialogOpen(false)
            },
        contentAlignment = Alignment.Center
    ) {
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
        ) {
            Column(Modifier.padding(20.dp)) {
                Text("保存 / 导出代码", color = AppColors.Text, fontSize = 16.sp)
                Spacer(Modifier.height(12.dp))
                // ① 第一项：导出为源码文件（Web=.html / Kotlin=.kt）
                // [v12.24.5] 三项背景框统一为实心主色，且与下方说明文字拉开间距，避免两个框粘连。
                if (fileLabel != null && items.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(MIN_TOUCH)
                            .background(AppColors.Primary, RoundedCornerShape(8.dp))
                            .clickable { vm.setSaveDialogOpen(false); actions.onSaveItem(0) }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) { Text(fileLabel, color = AppColors.OnPrimary, fontSize = 13.sp) }
                    Spacer(Modifier.height(8.dp))
                }
                // ② 第二项：导出项目源码 ZIP（含完整工程，交给手机 IDE / 电脑继续开发）
                if (hasExport) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(MIN_TOUCH)
                            .background(AppColors.Primary, RoundedCornerShape(8.dp))
                            .clickable { vm.setSaveDialogOpen(false); actions.onSaveExport() }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) { Text("★ 导出项目源码 ZIP", color = AppColors.OnPrimary, fontSize = 13.sp) }
                    Spacer(Modifier.height(6.dp))
                    Text("含完整工程，可用 CodeAssist / AIDE 继续编译", color = AppColors.TextDim, fontSize = 11.sp)
                }
                // ③ 第三项：一键打包 APK（实心高亮主推；生成中禁用，避免拿到半成品代码）
                if (buildLabel != null) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(MIN_TOUCH)
                            .alpha(if (isGenerating) 0.4f else 1f)
                            .background(AppColors.Primary, RoundedCornerShape(8.dp))
                            .clickable(enabled = !isGenerating) {
                                vm.setSaveDialogOpen(false)
                                if (devMode == DevMode.WEB) actions.onBuildApk() else actions.onBuildKotlinApk()
                            }
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (isGenerating) "生成中… 完成后才能打包" else buildLabel,
                            color = AppColors.OnPrimary, fontSize = 13.sp
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("手机内直接生成可安装的 APK，无需电脑", color = AppColors.TextDim, fontSize = 11.sp)
                }
                // 若还存在其它代码块（分步生成的 Kotlin 常有多段），逐项列出供单独保存
                if (items.size > 1) {
                    Spacer(Modifier.height(10.dp))
                    items.drop(1).forEachIndexed { i, label ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(MIN_TOUCH)
                                .clickable { vm.setSaveDialogOpen(false); actions.onSaveItem(i + 1) }
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) { Text(label, color = AppColors.TextDim, fontSize = 13.sp) }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().height(MIN_TOUCH).clickable { actions.onCopyAll() },
                    verticalAlignment = Alignment.CenterVertically
                ) { Text("复制全部代码", color = AppColors.TextDim, fontSize = 13.sp) }
            }
        }
    }
}

/**
 * [v12.19.0] 模型列表 BottomSheet：底栏模型 chip 呼出。
 * - 列出已扫描的全部 .gguf（models 本地副本 ∪ 授权文件夹建库索引），当前模型高亮；
 * - 点击列表项直接触发底层切换：switchToModelFile 先 engine.cleanUp() 卸载旧模型，
 *   native 侧 load_model 亦会在装载前 release_runtime_models()（等价 llama_free），
 *   双保险确保绝不在旧模型未释放时装载新模型（否则内存瞬间翻倍爆掉）；
 * - 切换中列表禁点，右下角「管理模型」跳设置页。
 */
@Composable
private fun ModelSheet(
    models: List<String>,
    currentModelFile: String?,
    isSwitching: Boolean,
    onSwitch: (String) -> Unit,
    onManageModels: () -> Unit,
    onDismiss: () -> Unit,
    // [v12.35.0] 云端分区：显示当前云端模型，点击跳独立配置页
    cloudConfig: CloudConfig = CloudConfig(),
    onOpenCloudConfig: () -> Unit = {},
    /** [v13.7] 仅显示本地模型（从右下「本地模型」胶囊呼出时隐藏云端分区） */
    localOnly: Boolean = false
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                onDismiss()
            },
        contentAlignment = Alignment.BottomCenter
    ) {
        BoxWithConstraints {
            val maxSheetHeight = min(520.dp, maxHeight - 16.dp)
            Card(
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxSheetHeight)
                        .padding(top = 8.dp)
                        .navigationBarsPadding()
                ) {
                    // [v15.0.25] 顶部拖拽把手：给底部弹窗一个「可下拉」的视觉锚点
                    Box(
                        Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            Modifier
                                .size(width = 36.dp, height = 4.dp)
                                .clip(CircleShape)
                                .background(AppColors.TextDim.copy(alpha = 0.35f))
                        )
                    }
                    // 标题行
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    ) {
                        Text(if (localOnly) "本地模型" else "选择模型",
                            color = AppColors.Text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f))
                        Text(
                            "${models.size} 个 .gguf",
                            color = AppColors.TextDim,
                            fontSize = 12.sp
                        )
                    }
                    if (isSwitching) {
                        Text(
                            "加载中...（切换期间列表暂不可点）",
                            color = AppColors.Orange,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                        )
                    }
                    Spacer(Modifier.height(6.dp))

                    // [v13.7] localOnly=true 时隐藏云端分区，只留本地模型列表
                    if (!localOnly) {
                    // [v13.3] 区块一：☁️ 云端模型
                    Text(
                        "☁️ 云端模型",
                        color = AppColors.TextDim, fontSize = 11.sp,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)
                    )

                    // 云端卡片：启用时高亮显示当前云端模型，点击进配置页
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (cloudConfig.enabled) AppColors.Primary.copy(alpha = 0.14f)
                                else AppColors.SurfaceHigh
                            )
                            .border(
                                1.dp,
                                if (cloudConfig.enabled) AppColors.Primary.copy(alpha = 0.5f) else AppColors.Divider,
                                RoundedCornerShape(12.dp)
                            )
                            .clickable { onDismiss(); onOpenCloudConfig() }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier.size(8.dp).background(
                                if (cloudConfig.enabled) AppColors.Primary else AppColors.TextDim,
                                CircleShape
                            )
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (cloudConfig.enabled && cloudConfig.provider != null)
                                    "☁️ ${cloudConfig.model} · ${cloudConfig.provider!!.name.substringBefore("（")}"
                                else "☁️ 云端大模型（未启用）",
                                color = if (cloudConfig.enabled) AppColors.Primary else AppColors.Text,
                                fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (cloudConfig.enabled) "点击管理 / 切换云端模型" else "点击配置预设服务商",
                                color = AppColors.TextDim, fontSize = 11.sp
                            )
                        }
                        if (cloudConfig.enabled) {
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(AppColors.Primary.copy(alpha = 0.18f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text("使用中", color = AppColors.Primary, fontSize = 10.sp)
                            }
                        }
                    }
                    }
                    // [v13.3] 视觉分割线 + 区块二标题：📱 本地模型
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.weight(1f).height(1.dp).background(AppColors.Divider))
                        Text(
                            "📱 本地模型 (.gguf)",
                            color = AppColors.TextDim, fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                        Box(Modifier.weight(1f).height(1.dp).background(AppColors.Divider))
                    }
                    Spacer(Modifier.height(2.dp))

                    // 模型列表（可滚动）
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                    ) {
                        if (models.isEmpty()) {
                            Text(
                                "暂无模型，请到设置中授权文件夹并扫描",
                                color = AppColors.TextDim,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
                            )
                        } else {
                            // [v15.0.25] 本地模型卡片化：选中项高亮 + 勾选标记；同短名的不同量化
                            // 文件用原始文件名做副标题区分（旧版两个「Qwen2.5 1.5B」完全看不出差别）
                            models.forEach { name ->
                                val isCurrent = name == currentModelFile
                                val label = shortModelLabel(name)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 52.dp)
                                        .padding(horizontal = 16.dp, vertical = 3.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(
                                            if (isCurrent) AppColors.Primary.copy(alpha = 0.12f)
                                            else AppColors.SurfaceHigh
                                        )
                                        .border(
                                            1.dp,
                                            if (isCurrent) AppColors.Primary.copy(alpha = 0.45f)
                                            else Color.Transparent,
                                            RoundedCornerShape(12.dp)
                                        )
                                        .clickable(enabled = !isSwitching && !isCurrent) { onSwitch(name) }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Filled.Android,
                                        contentDescription = null,
                                        tint = if (isCurrent) AppColors.Primary else AppColors.TextDim,
                                        modifier = Modifier.size(17.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            label,
                                            color = if (isCurrent) AppColors.Primary else AppColors.Text,
                                            fontSize = 14.sp,
                                            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis
                                        )
                                        if (name != label) {
                                            Text(
                                                name,
                                                color = AppColors.TextDim, fontSize = 10.sp,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    if (isCurrent) {
                                        Box(
                                            Modifier.size(20.dp).clip(CircleShape).background(AppColors.Primary),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("✓", color = AppColors.OnPrimary, fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 右下角：管理模型 → 设置页
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(AppColors.Primary.copy(alpha = 0.10f))
                                .border(1.dp, AppColors.Primary.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                .clickable { onManageModels() }
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Filled.FolderOpen,
                                contentDescription = null,
                                tint = AppColors.Primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("管理模型", color = AppColors.Primary, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}

/**
 * [v12.25.0] 轻量命名框：新建软件需求发送后自动弹出。
 * 只填「软件名称」（预填从需求推断的名字）+ 勾选少量约束，点「确定并生成」交给 Activity
 * 拼接 prompt 并发送；软件名同时决定导出 APK 的应用名与包名，替代旧的多字段向导表单。
 */
@Composable
private fun NameDialog(vm: ChatViewModel, actions: ChatActions) {
    val feature by vm.nameDialogFeature.collectAsState()
    val suggested by vm.nameDialogSuggested.collectAsState()
    var appName by remember(suggested) { mutableStateOf(suggested) }
    val mode = vm.devMode.collectAsState().value
    // 默认勾选的约束：按当前模式给一组常用底线，用户可改
    val allTags = if (mode == DevMode.WEB)
        com.minillama.PromptBuilder.WEB_TAGS else com.minillama.PromptBuilder.KOTLIN_TAGS
    val defaultTags = if (mode == DevMode.WEB)
        com.minillama.PromptBuilder.WEB_DEFAULT else com.minillama.PromptBuilder.KOTLIN_DEFAULT
    var tags by remember(defaultTags) { mutableStateOf(defaultTags.toSet()) }

    // [v12.25.0] 取消/关闭时把需求原文还原到输入框，避免用户文字丢失
    fun dismiss() { vm.setInputText(feature); vm.closeNameDialog() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .imePadding()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { dismiss() },
        contentAlignment = Alignment.Center
    ) {
        Card(
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("给软件起个名字", color = AppColors.Text, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    IconButton(onClick = { dismiss() }, modifier = Modifier.size(MIN_TOUCH)) {
                        Icon(Icons.Filled.Close, contentDescription = "关闭", tint = AppColors.TextDim)
                    }
                }
                Text("已根据需求预填，可直接改。名称会用作软件标题与导出 APK 的名称。",
                    color = AppColors.TextDim, fontSize = 11.sp)
                if (feature.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "需求：${if (feature.length > 60) feature.take(60) + "…" else feature}",
                        color = AppColors.Primary, fontSize = 11.sp, maxLines = 2
                    )
                }
                Spacer(Modifier.height(12.dp))

                OutlinedTextField(
                    value = appName,
                    onValueChange = { if (it.length <= 20) appName = it },
                    label = { Text("软件名称（留空用默认名）", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = AppColors.Text)
                )
                Spacer(Modifier.height(14.dp))

                Text("约束（可勾选）", color = AppColors.TextDim, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                allTags.forEach { tag ->
                    val checked = tag in tags
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(MIN_TOUCH)
                            .clickable { tags = if (checked) tags - tag else tags + tag },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        androidx.compose.material3.Checkbox(
                            checked = checked,
                            onCheckedChange = { c -> tags = if (c) tags + tag else tags - tag },
                            colors = androidx.compose.material3.CheckboxDefaults.colors(
                                checkedColor = AppColors.Primary,
                                uncheckedColor = AppColors.TextDim
                            )
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(tag, color = AppColors.Text, fontSize = 12.sp)
                    }
                }
                Spacer(Modifier.height(14.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { dismiss() }) { Text("取消", color = AppColors.TextDim) }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            vm.closeNameDialog()
                            // 空名 → Activity 侧用默认名 Generated App，不强制拦截
                            actions.onNameConfirm(appName.trim(), tags)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AppColors.Primary)
                    ) { Text("确定并生成", color = AppColors.OnPrimary, fontSize = 13.sp) }
                }
            }
        }
    }
}

/**
 * [v12.26.0] 贴码直接打包：底栏「贴码」呼出。
 * 用户粘贴外部 Kotlin / HTML 源码 → 选平台 → 填软件名 → 直接复用端侧编译链路打包 APK，
 * 全程不经 AI 生成、不依赖对话内容或模型是否就绪。
 */
@Composable
private fun PasteBuildDialog(vm: ChatViewModel, actions: ChatActions) {
    // [v13.1] 三选平台：kotlin / java / html（K2 编译器原生混合编译 .java+.kt，零新增依赖）
    var kind by remember { mutableStateOf(
        if (vm.devMode.value == DevMode.WEB) "html" else "kotlin"
    ) }
    var appName by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val ctx = LocalContext.current   // [v13.3] 剪贴板读取 + toast
    // [v13.7] 源码 ZIP 上传打包：选定 zip Uri 后交给 Activity 解包并调用既有编译链
    var zipUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var zipName by remember { mutableStateOf("") }
    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            zipUri = uri
            zipName = uri.toString().substringAfterLast('/')
            Toast.makeText(ctx, "已选择 ZIP，点「打包 APK」开始", Toast.LENGTH_SHORT).show()
        }
    }
    fun dismiss() { if (!busy) vm.setPasteBuildOpen(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .imePadding()
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { dismiss() },
        contentAlignment = Alignment.Center
    ) {
        Card(
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 620.dp)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(30.dp).clip(RoundedCornerShape(9.dp))
                            .background(AppColors.Primary.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Filled.Android, contentDescription = null, tint = AppColors.Primary,
                            modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Text("贴代码打包 APK", color = AppColors.Text, fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    IconButton(onClick = { dismiss() }, modifier = Modifier.size(MIN_TOUCH)) {
                        Icon(Icons.Filled.Close, contentDescription = "关闭", tint = AppColors.TextDim)
                    }
                }
                Text("直接粘贴现成代码打包成可安装 APK，无需 AI 生成、无需加载模型。",
                    color = AppColors.TextDim, fontSize = 11.sp)
                Spacer(Modifier.height(14.dp))

                // [v13.3] 平台选择：现代 Segment（整条容器 + 内嵌选中段），与首页模式切换同一设计语言
                Text("代码类型", color = AppColors.TextDim, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(AppColors.SurfaceHigh)
                        .padding(3.dp)
                ) {
                    // [v13.7] 新增第四项「源码 ZIP」：上传 zip 自动提取主源码打包
                    listOf("kotlin" to "Kotlin", "java" to "Java", "html" to "Web HTML", "zip" to "源码 ZIP")
                        .forEach { (k, label) ->
                            val selected = kind == k
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) AppColors.Primary else Color.Transparent)
                                    .clickable(enabled = !busy) { kind = k },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    label,
                                    color = if (selected) AppColors.OnPrimary else AppColors.TextDim,
                                    fontSize = if (k == "zip") 11.sp else 12.sp,
                                    fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.SemiBold
                                        else androidx.compose.ui.text.font.FontWeight.Normal
                                )
                            }
                        }
                }
                Spacer(Modifier.height(12.dp))

                OutlinedTextField(
                    value = appName,
                    onValueChange = { if (it.length <= 20) appName = it },
                    label = { Text("软件名称（留空用默认名）", fontSize = 12.sp) },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 14.sp, color = AppColors.Text)
                )
                Spacer(Modifier.height(10.dp))

                // [v13.7] 源码 ZIP 分支：选择 zip 文件（兼容 application/octet-stream）
                if (kind == "zip") {
                    Text("源码 ZIP", color = AppColors.TextDim, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AppColors.SurfaceHigh)
                            .clickable(enabled = !busy) { zipPicker.launch("*/*") }
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (zipUri == null) "📂  点击选择源码 ZIP" else "📦  ${zipName}",
                                color = if (zipUri == null) AppColors.Text else AppColors.Primary,
                                fontSize = 13.sp)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                if (zipUri == null) "支持 .zip：自动提取 MainActivity.kt / .java / index.html 主源码打包"
                                else "已选中，点下方「打包 APK」开始",
                                color = AppColors.TextDim, fontSize = 10.sp
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                } else {
                // [v13.3] 源码行：右上角「从剪贴板粘贴」刚需按钮
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("源码", color = AppColors.TextDim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    if (code.isNotEmpty()) {
                        Text(
                            "${code.length} 字",
                            color = AppColors.TextDim.copy(alpha = 0.7f), fontSize = 10.sp,
                            modifier = Modifier.padding(end = 10.dp)
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(AppColors.Primary.copy(alpha = 0.12f))
                            .clickable(enabled = !busy) {
                                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                val clip = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                                if (clip.isNotBlank()) {
                                    code = clip
                                    Toast.makeText(ctx, "已粘贴 ${clip.length} 个字符", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(ctx, "剪贴板是空的", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) { Text("📋 从剪贴板粘贴", color = AppColors.Primary, fontSize = 12.sp) }
                }
                Spacer(Modifier.height(6.dp))
                // [v13.3] 行号列 + 代码输入（同字号行高天然对齐）；占位符调暗
                val lineCount = remember(code) { if (code.isEmpty()) 1 else code.count { it == '\n' } + 1 }
                val shownLines = if (lineCount < 500) lineCount else 500
                // [v15.0.24] 行号列合并为单个 Text（buildString 拼多行），最多 500 行不再生成数百个独立节点；
                // 宽度/字号/行高/右对齐与原来一致，超 500 行仍以「…」收尾
                val lineNumbers = remember(lineCount) {
                    buildString {
                        for (i in 1..shownLines) {
                            if (i > 1) append('\n')
                            append(i)
                        }
                        if (lineCount > 500) append("\n…")
                    }
                }
                // [v15.0.25] 行号槽：42dp 独立底色 + 右侧 1dp 分隔线，与代码正文拉开距离
                // （旧版行号与占位文字挤在一起，看着像"1 粘贴"连成一句）
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 200.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(AppColors.SurfaceHigh)
                        .drawBehind {
                            val gutterW = 42.dp.toPx()
                            drawRect(AppColors.CodeGutter, size = Size(gutterW, size.height))
                            drawLine(
                                color = AppColors.Divider,
                                start = Offset(gutterW, 0f),
                                end = Offset(gutterW, size.height),
                                strokeWidth = 1.dp.toPx()
                            )
                        }
                ) {
                    Row(Modifier.fillMaxWidth()) {
                        Text(
                            lineNumbers,
                            color = AppColors.TextDim.copy(alpha = 0.55f),
                            fontSize = 11.sp, lineHeight = 16.sp,
                            textAlign = TextAlign.End,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            modifier = Modifier
                                .width(42.dp)
                                .padding(top = 12.dp, bottom = 12.dp, start = 6.dp, end = 8.dp)
                        )
                        BasicTextField(
                            value = code,
                            onValueChange = { code = it },
                            enabled = !busy,
                            textStyle = androidx.compose.ui.text.TextStyle(
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = AppColors.Text,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                            ),
                            cursorBrush = SolidColor(AppColors.Primary),
                            decorationBox = { inner ->
                                Box(
                                    Modifier.padding(start = 10.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)
                                        .heightIn(min = 176.dp)
                                ) {
                                    if (code.isEmpty()) {
                                        Text(
                                            if (kind == "kotlin" || kind == "java")
                                                "粘贴 ${kind.replaceFirstChar { it.uppercase() }} 源码（含 class MainActivity）"
                                            else "粘贴 HTML 源码",
                                            color = AppColors.TextDim.copy(alpha = 0.5f),
                                            fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    inner()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Text(
                    "共 $lineCount 行",
                    color = AppColors.TextDim.copy(alpha = 0.7f), fontSize = 10.sp,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                )
                } // [v13.7] end of 非 ZIP 源码输入分支
                Spacer(Modifier.height(12.dp))

                if (busy) {
                    Text("正在打包… 首次编译约需 1~2 分钟，请勿退出", color = AppColors.Orange, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                }
                // [v15.0.25] 底部操作区与内容分隔，主按钮加大圆角，视觉上收口
                Box(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 12.dp).height(1.dp).background(AppColors.Divider))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { dismiss() }, enabled = !busy) { Text("取消", color = AppColors.TextDim) }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (kind == "zip") {
                                val uri = zipUri ?: return@Button
                                busy = true
                                vm.setPasteBuildOpen(false)
                                actions.onBuildFromZip(uri, appName.trim())
                                return@Button
                            }
                            val trimmed = code.trim()
                            if (trimmed.isBlank()) return@Button
                            busy = true
                            vm.setPasteBuildOpen(false)
                            actions.onPasteBuild(trimmed, kind, appName.trim())
                        },
                        enabled = !busy && if (kind == "zip") zipUri != null else code.isNotBlank(),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AppColors.Primary)
                    ) { Text("打包 APK", color = AppColors.OnPrimary, fontSize = 13.sp) }
                }
            }
        }
    }
}

/** [v12.17.2] 预览 Prompt 对话框：完整纯文本 + 复制 + 关闭 */
@Composable
private fun PromptPreviewDialog(text: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Card(
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = AppColors.Surface),
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 560.dp)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
        ) {
            Column(Modifier.padding(20.dp)) {
                Text("预览 Prompt（${text.length} 字）", color = AppColors.Text, fontSize = 16.sp)
                Spacer(Modifier.height(10.dp))
                Text(
                    "以下是表单拼接后发送给模型的完整文本：",
                    color = AppColors.TextDim, fontSize = 12.sp
                )
                Spacer(Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(AppColors.SurfaceHigh, RoundedCornerShape(10.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp)
                ) {
                    Text(text, color = AppColors.Text, fontSize = 12.sp)
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .background(AppColors.PrimaryDim, RoundedCornerShape(10.dp))
                            .clickable {
                                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("Prompt", text))
                                android.widget.Toast.makeText(ctx, "已复制 Prompt", android.widget.Toast.LENGTH_SHORT).show()
                            },
                        contentAlignment = Alignment.Center
                    ) { Text("复制", color = AppColors.Primary, fontSize = 14.sp) }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .background(AppColors.Primary, RoundedCornerShape(10.dp))
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center
                    ) { Text("关闭", color = AppColors.OnPrimary, fontSize = 14.sp) }
                }
            }
        }
    }
}

/** 向导表单输入框统一配色 */
@Composable
private fun wizardFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = AppColors.SurfaceHigh,
    unfocusedContainerColor = AppColors.SurfaceHigh,
    focusedBorderColor = AppColors.Primary,
    unfocusedBorderColor = AppColors.Divider,
    cursorColor = AppColors.Primary,
    focusedTextColor = AppColors.Text,
    unfocusedTextColor = AppColors.Text
)
