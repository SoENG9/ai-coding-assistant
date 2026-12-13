package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [v15.0.22] 多对话历史 UI 入口契约测试。
 *
 * 内核（ThreadStore / newThread / openThread / persistCurrentThread）早已存在并单测覆盖，
 * v15.0.22 把 UI 入口接回；v15.0.23 调整：抽屉贴左从左侧滑入、顶部避开挖孔；v15.0.26 新建入口收回右上角＋，抽屉与闲聊菜单均移除。
 * - 左上：历史对话按钮 → 从左侧滑入占屏 2/3 的列表抽屉；
 * - 新建对话：仅保留右上角＋（新建后原对话保留）；抽屉展示历史列表。
 * 这里用源码契约锁定，防止后续改动误删入口或改错抽屉宽度。
 */
class HistoryUiTest {

    private fun chatScreenSrc(): String =
        File("src/main/java/com/minillama/ui/ChatScreen.kt").readText()

    private fun mainActivitySrc(): String =
        File("src/main/java/com/minillama/MainActivity.kt").readText()

    @Test
    fun topBarHasHistoryOnlyNoDuplicateNewChat() {
        val src = chatScreenSrc()
        assertTrue("TopBar 必须接收历史入口回调", src.contains("onOpenHistory: () -> Unit"))
        assertTrue("左上必须是历史按钮（Icons.Filled.History）", src.contains("Icon(Icons.Filled.History"))
        assertTrue("必须描述历史对话按钮", src.contains("contentDescription = \"历史对话\""))
        // [v15.0.23] 顶栏重复「＋」已移除：TopBar 函数体内不得再有 contentDescription="新建对话"
        val topBarStart = src.indexOf("private fun TopBar(")
        val topBarEnd = src.indexOf("private fun HistoryDrawer(", topBarStart)
        val topBarBody = src.substring(topBarStart, topBarEnd)
        // [v15.0.26] 新建对话收回右上角＋，成为全 App 唯一入口；抽屉与闲聊菜单都不再重复
        assertTrue("顶栏必须恢复右上角新建对话＋", topBarBody.contains("contentDescription = \"新建对话\""))
        assertTrue("顶栏＋必须调用 onNewChat", topBarBody.contains("onClick = onNewChat"))
        val hdStart = src.indexOf("private fun HistoryDrawer(")
        val hdEnd = src.indexOf("/** 历史抽屉中的单条会话", hdStart)
        val hdBody = src.substring(hdStart, hdEnd)
        assertTrue("历史抽屉内不得再挂新建对话动作", !hdBody.contains("onNewChat"))
        assertTrue("历史抽屉标题必须是历史对话", hdBody.contains("\"历史对话\""))
        assertTrue("闲聊菜单不得再有新建对话项", !src.contains("Text(\"新建对话\""))
    }

    @Test
    fun historyDrawerSlidesFromLeftAtTwoThirdsWithSafeArea() {
        val src = chatScreenSrc()
        assertTrue("必须存在 HistoryDrawer 组件", src.contains("private fun HistoryDrawer("))
        assertTrue("抽屉宽度必须是屏宽 2/3", src.contains("maxWidth * 2f / 3f"))
        assertTrue("抽屉必须靠左对齐滑入", src.contains("Alignment.CenterStart"))
        assertTrue("不得再靠右对齐", !src.contains("Alignment.CenterEnd"))
        assertTrue("抽屉从左侧屏幕外滑入（负位移）", src.contains("if (entered) 0f else -drawerWidthPx"))
        assertTrue("抽屉必须有滑入动画", src.contains("animateFloatAsState"))
        assertTrue("抽屉必须有遮罩可点击关闭", src.contains("Color.Black.copy(alpha = 0.55f)"))
        // [v15.0.23] 抽屉顶部避开状态栏/摄像头挖孔
        val hdStart = src.indexOf("private fun HistoryDrawer(")
        val hdEnd = src.indexOf("/** 历史抽屉中的单条会话", hdStart)
        val hdBody = src.substring(hdStart, hdEnd)
        assertTrue("抽屉内容必须避开状态栏/挖孔", hdBody.contains(".statusBarsPadding()"))
    }

    @Test
    fun historyDrawerWiresAllActions() {
        val src = chatScreenSrc()
        // ChatScreen 须把 vm.threads 读出来传给抽屉
        assertTrue("必须收集 vm.threads", src.contains("vm.threads.collectAsState()"))
        assertTrue("必须传 onOpenThread", src.contains("actions.onOpenThread(id)"))
        assertTrue("必须传 onDeleteThread", src.contains("actions.onDeleteThread"))
        assertTrue("必须传 onToggleStar", src.contains("actions.onToggleStar"))
    }

    @Test
    fun buildInProgressBannerStaysOnMainScreen() {
        val src = chatScreenSrc()
        // [v15.0.30] 后台编译常驻提示条：编译面板关掉后主界面仍能看到进度
        assertTrue("必须收集 termuxState", src.contains("vm.termuxState.collectAsState()"))
        assertTrue("必须收集 termuxOpen", src.contains("vm.termuxOpen.collectAsState()"))
        assertTrue("必须存在 BuildInProgressBanner 组件", src.contains("private fun BuildInProgressBanner("))
        val bStart = src.indexOf("private fun BuildInProgressBanner(")
        val bEnd = src.indexOf("private fun BottomBar(", bStart)
        val bannerBody = src.substring(bStart, bEnd)
        assertTrue("提示条文案必须含后台编译中", bannerBody.contains("后台编译中"))
        assertTrue("提示条必须为可点击（回面板）", bannerBody.contains(".clickable(onClick = onClick)"))
        // 调用点：面板关闭 && BUILDING/ENV_RUNNING 时显示
        assertTrue("面板关闭时才显示常驻提示", src.contains("!termuxOpen && (termuxState.stage == TermuxStage.BUILDING"))
        assertTrue("点击提示条回到编译面板", src.contains("onClick = { vm.setTermuxOpen(true) }"))
    }

    @Test
    fun settingsDrawerIsGroupedWithCollapsibleNotes() {
        val src = chatScreenSrc()
        val ds = src.indexOf("private fun SettingsDrawer(")
        assertTrue("应能定位 SettingsDrawer", ds >= 0)
        val de = src.indexOf("/**\n * [v15.0.32] 设置分组标题", ds)
        val body = src.substring(ds, if (de > ds) de else src.length)

        // 四个分组齐全
        listOf("推理性能", "模型与云端", "工具与扩展", "维护").forEach { g ->
            assertTrue("必须有分组「$g」", body.contains("SettingsSection(\"$g\""))
        }
        // [v15.0.33] 三段长说明统一收进底部一个「使用说明」折叠区（不再分散到各组），默认收起
        assertTrue("必须有统一的使用说明折叠区", body.contains("label = \"使用说明\""))
        assertTrue("使用说明须含 GPU 口径", body.contains("0 = 纯 CPU 最稳"))
        // [v15.0.35] GPU 层数须明确标注「仅本地生效」，避免误以为对云端加速
        assertTrue("GPU 标题下须注明仅本地生效", body.contains("仅本地模型生效 · 云端走服务器不受影响"))
        assertTrue("使用说明须写明云端不受 GPU 值影响", body.contains("仅对本地模型生效，云端模型在服务器推理、不受此值影响"))
        assertTrue("使用说明须含云端口径", body.contains("关闭后自动切回本地模型"))
        assertTrue("使用说明须含编译重载口径", body.contains("编译前临时释放本地模型"))
        // 三组说明合为一组：SettingsDrawer 里只剩一处 ExpandableNote 调用
        val noteCallCount = body.split("ExpandableNote(").size - 1
        assertEquals("分散说明应合并为单一折叠区", 1, noteCallCount)
        assertTrue("必须存在折叠说明组件", src.contains("private fun ExpandableNote("))
        assertTrue("折叠说明默认收起", src.contains("var expanded by remember { mutableStateOf(false) }"))
        // GPU 刻度数字行已移除（顶部实时显示当前层数即可）
        assertFalse("刻度数字行应移除", body.contains("forEachIndexed { idx, v ->"))
        // 启用云端与云端大模型归到同一组（同一 SettingsSection 块内）
        val modelGroupStart = body.indexOf("SettingsSection(\"模型与云端\"")
        val modelGroupEnd = body.indexOf("SettingsSection(\"工具与扩展\"", modelGroupStart)
        val modelGroup = body.substring(modelGroupStart, modelGroupEnd)
        assertTrue("启用云端须归入模型与云端组", modelGroup.contains("启用云端"))
        assertTrue("云端大模型须归入模型与云端组", modelGroup.contains("云端大模型"))
        // 危险操作隔离在维护组
        val maintStart = body.indexOf("SettingsSection(\"维护\"")
        val maint = body.substring(maintStart)
        assertTrue("退出模型须在维护组", maint.contains("退出模型"))
        assertTrue("清理缓存须在维护组", maint.contains("清理模型缓存"))
        // 图标统一为线性图标，emoji 已从设置页移除
        assertTrue("设置页不得再有 emoji 图标", !body.contains("📱") && !body.contains("☁️") && !body.contains("🧰"))
    }

    @Test
    fun webPreviewEntryMovedToBottomLeftMenuFirst() {
        val src = chatScreenSrc()
        // 设置页不得再有预览网页入口
        val ds = src.indexOf("private fun SettingsDrawer(")
        val de = src.indexOf("/**\n * [v15.0.32] 设置分组标题", ds)
        val settingsBody = src.substring(ds, if (de > ds) de else src.length)
        assertTrue("设置页不应再有预览网页入口（注释不算）", !settingsBody.contains("DrawerRow(\"预览网页效果\""))

        // 左下角菜单：Web 模式首位必须有预览网页项
        assertTrue("BottomBar 须接收预览回调", src.contains("onPreviewHtml: () -> Unit = {}"))
        assertTrue("调用处须传入 onPreviewHtml", src.contains("onPreviewHtml = actions.onPreviewHtml"))
        val chatBranch = src.indexOf("if (isChat) {")
        assertTrue("应能定位左下角菜单分支", chatBranch >= 0)
        val elseBranch = src.indexOf("} else {", chatBranch)
        val progBranch = src.substring(elseBranch, elseBranch + 900)
        assertTrue("Web 菜单首位须有预览网页效果", progBranch.contains("预览网页效果"))
        assertTrue("预览网页须受 Web 模式限制", progBranch.contains("devMode == DevMode.WEB"))
        assertTrue("预览项须在打包为源码之前", progBranch.indexOf("预览网页效果") < progBranch.indexOf("打包为源码"))
        // Kotlin / 闲聊菜单不变
        assertTrue("闲聊菜单仍保留复制对话", src.contains("Text(\"复制对话\""))
        assertTrue("打包为源码入口保持", src.contains("Text(\"打包为源码\""))
    }

    @Test
    fun newChatKeepsOldThreads() {
        val src = mainActivitySrc()
        // openThread 恢复历史消息到当前页（查看原对话的核心）
        assertTrue("必须有 openThread 恢复逻辑", src.contains("private fun openThread(id: String)"))
        assertTrue("openThread 必须从 threads 取历史", src.contains("threads.firstOrNull { it.id == id }"))
        // newThread 不清空 threads（旧线程保留）
        val start = src.indexOf("private fun newThread()")
        val nextFun = src.indexOf("private fun ", start + 12)
        val body = src.substring(start, if (nextFun > start) nextFun else src.length)
        assertTrue("newThread 不得清空历史线程列表", !body.contains("threads.clear()"))
    }
}
