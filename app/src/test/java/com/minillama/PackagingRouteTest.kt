package com.minillama

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

/**
 * [v15.0.21] 打包入口路由契约测试。
 *
 * 用户要求：Kotlin 的「右下角另存为」与「代码框右上角」打包都直接接到 Termux 联动编译，
 * 去除端侧简易打包；而 Web 套壳打包链路保持原样（非常好用，固定下来）。
 *
 * 这些入口是 Activity 私有方法，无法在 JVM 单测里直接调用，故用源码契约断言锁定路由，
 * 防止后续改动把入口误接回 buildKotlinApkOnDevice 或误伤 Web 链路。
 */
class PackagingRouteTest {

    private fun mainActivitySrc(): String =
        File("src/main/java/com/minillama/MainActivity.kt").readText()

    private fun chatScreenSrc(): String =
        File("src/main/java/com/minillama/ui/ChatScreen.kt").readText()

    @Test
    fun kotlinSaveAsEntryRoutesToTermux() {
        val src = mainActivitySrc()
        // 右下角另存为菜单的 Kotlin 打包入口必须指向 Termux 封装，而非端侧简易打包
        assertTrue(
            "Kotlin 另存为入口必须调用 buildKotlinViaTermux",
            src.contains("onBuildKotlinApk = { buildKotlinViaTermux() }")
        )
        assertFalse(
            "Kotlin 另存为入口不得再指向 buildKotlinApkOnDevice",
            src.contains("onBuildKotlinApk = { buildKotlinApkOnDevice() }")
        )
    }

    @Test
    fun kotlinCodeBlockEntryRoutesToTermuxWithCodeOverride() {
        val src = mainActivitySrc()
        // 代码框右上角打包：Kotlin 分支要以该代码块为源码走 Termux
        assertTrue(
            "必须存在 buildKotlinViaTermux(codeOverride=...) 供代码框传源码",
            src.contains("buildKotlinViaTermux(codeOverride = src)")
        )
        // 只看 buildCodeBlockApk 函数体：其 Kotlin 分支不得再调端侧简易打包。
        // （贴码打包 buildFromPastedCode 里同名调用是独立链路，不在本断言范围）
        val start = src.indexOf("private fun buildCodeBlockApk")
        assertTrue("应能定位 buildCodeBlockApk 函数", start >= 0)
        val nextFun = src.indexOf("private fun ", start + 10)
        val body = src.substring(start, if (nextFun > start) nextFun else src.length)
        assertFalse("代码框 Kotlin 分支不得再走端侧简易打包", body.contains("buildKotlinApkOnDevice"))
    }

    @Test
    fun webPackagingStaysUnchanged() {
        val src = mainActivitySrc()
        // Web 另存为入口保持套壳打包
        assertTrue(
            "Web 打包入口必须保持 buildAndInstallApk",
            src.contains("onBuildApk = { buildAndInstallApk() }")
        )
        // buildCodeBlockApk 的 HTML 兜底分支保持套壳打包
        assertTrue("代码框 HTML 兜底必须保持 buildAndInstallApk", src.contains("buildAndInstallApk(pastedHtml = src)"))
    }

    @Test
    fun termuxBuildSupportsCodeOverride() {
        val src = mainActivitySrc()
        // startTermuxBuild 需支持 codeOverride，否则代码框打包无法只编当前块
        assertTrue(
            "startTermuxBuild 必须带 codeOverride 参数",
            src.contains("codeOverride: String? = null")
        )
        assertTrue(
            "封装函数需申请 RUN_COMMAND 权限后再编译",
            src.contains("withTermuxPermission {\n            startTermuxBuild(codeOverride = codeOverride)")
        )
    }

    @Test
    fun buildApkAutoAppliesCodeToSource() {
        val src = mainActivitySrc()
        // [v15.0.27] 点击打包 APK 必须自动应用到源代码：三条打包链都要经过 autoApplyForBuild
        assertTrue("必须有 autoApplyForBuild 汇聚函数", src.contains("private fun autoApplyForBuild("))
        assertTrue("汇聚函数要写 appliedKotlin / appliedHtml", src.contains("if (isHtml) appliedHtml = trimmed else appliedKotlin = trimmed"))

        fun bodyOf(signature: String): String {
            val start = src.indexOf(signature)
            assertTrue("应能定位 $signature", start >= 0)
            val next = src.indexOf("private fun ", start + signature.length)
            return src.substring(start, if (next > start) next else src.length)
        }
        assertTrue("Termux(Kotlin) 打包链要自动应用", bodyOf("private fun startTermuxBuild(").contains("autoApplyForBuild(code, isHtml = false)"))
        assertTrue("Web 打包链要自动应用", bodyOf("private fun buildAndInstallApk(").contains("autoApplyForBuild(html, isHtml = true)"))
        assertTrue("Java 打包链要自动应用", bodyOf("private fun buildJavaApkOnDevice(").contains("autoApplyForBuild(pastedCode, isHtml = false)"))
    }

    @Test
    fun webBuildPrefersLatestChatHtmlOverAppliedSource() {
        val src = mainActivitySrc()
        val start = src.indexOf("private fun buildAndInstallApk(")
        assertTrue("应能定位 buildAndInstallApk", start >= 0)
        val next = src.indexOf("private fun ", start + 8)
        val body = src.substring(start, if (next > start) next else src.length)
        // [v15.0.29] 排错后新代码在对话里、appliedHtml 还是旧版；打包必须先取对话最新稿。
        val iChat = body.indexOf("latestHtmlFromChat")
        val iApplied = body.indexOf("appliedHtml?.takeIf")
        assertTrue("必须先从对话提取最新 HTML", iChat >= 0)
        assertTrue("appliedHtml 只能作为兜底", iApplied >= 0)
        assertTrue("对话最新稿必须优先于 appliedHtml", iChat < iApplied)
        assertTrue("仍要保留打包即应用（同步回 appliedHtml）", body.contains("autoApplyForBuild(html, isHtml = true)"))
    }

    @Test
    fun apkReturnHasContentUriAndFolderFallback() {
        val pub = java.io.File("src/main/java/com/minillama/PublicDownload.kt").readText()
        val ctrl = java.io.File("src/main/java/com/minillama/TermuxBuildController.kt").readText()
        val script = java.io.File("src/main/java/com/minillama/TermuxScripts.kt").readText()
        // 公共目录 Uri + 只查元数据 + 文件夹 Intent
        assertTrue("必须有 apkContentUri", pub.contains("fun apkContentUri("))
        assertTrue("必须有只查元数据的 apkSize", pub.contains("fun apkSize("))
        assertTrue("必须有打开文件夹的 Intent", pub.contains("fun openFolderIntent("))
        // 安装/分享优先走公共 Uri
        assertTrue("install 必须优先公共 Uri", ctrl.contains("PublicDownload.apkContentUri(activity)"))
        assertTrue("必须有 openApkFolder 保底", ctrl.contains("fun openApkFolder()"))
        assertTrue("成功判定必须查 apkSize 元数据", ctrl.contains("PublicDownload.apkSize(activity) > 1024L"))
        // 脚本：新文件名 + 原子 mv + 媒体扫描广播
        assertTrue("脚本必须写新文件名再 mv", script.contains("app-debug.new.apk"))
        assertTrue("脚本必须发媒体扫描广播刷新元数据", script.contains("MEDIA_SCANNER_SCAN_FILE"))
    }

    @Test
    fun newChatIsFirstRightMostAction() {
        val src = chatScreenSrc()
        val start = src.indexOf("private fun TopBar(")
        val end = src.indexOf("private fun HistoryDrawer(", start)
        val topBar = src.substring(start, end)
        val iNew = topBar.indexOf("contentDescription = \"新建对话\"")
        val iClear = topBar.indexOf("contentDescription = \"清空对话\"")
        assertTrue("顶栏必须有新建对话＋", iNew >= 0)
        assertTrue("顶栏必须有清空按钮", iClear >= 0)
        assertTrue("新建对话＋必须排在清空按钮之前（右上角最前）", iNew < iClear)
    }

    @Test
    fun modelLabelProtectedAgainstLongCloudNames() {
        val src = chatScreenSrc()
        // 算力胶囊源头缩短 + 宽度上限 + 省略号；排错胶囊 minWidth 保护
        assertTrue("cloudLabel 必须走 compactModelLabel 缩短", src.contains("compactModelLabel(it.model)"))
        assertTrue("算力胶囊必须有宽度上限", src.contains(".widthIn(max = 152.dp)"))
        assertTrue("排错胶囊必须有最小宽度保护", src.contains(".widthIn(min = 62.dp)"))
        assertTrue("模型名超长需省略号截断", src.contains("overflow = TextOverflow.Ellipsis"))
    }

    @Test
    fun bottomBarShowsConcreteLocalModelName() {
        val src = chatScreenSrc()
        // [v15.0.35] 本地态显示具体模型简称（如 Qwen2.5 1.5B），不再笼统写死「本地模型」
        assertTrue(
            "本地态须用 shortModelLabel(currentModelFile) 显示具体模型名",
            src.contains("currentModelFile?.let { shortModelLabel(it) }")
        )
        assertTrue("兜底仍应保留「本地模型」占位（未加载模型时）", src.contains("?: \"本地模型\""))
        // 确认 shortModelLabel 对真实文件名给出简短结果（Qwen2.5 1.5B）
        assertTrue("shortModelLabel 必须复用 compactModelLabel", src.contains("private fun shortModelLabel(") && src.contains("com.minillama.compactModelLabel(name)"))
    }
}
