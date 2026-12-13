package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [v12.17.5] 质检：需求向导纯函数单测。
 * 覆盖：正常输入 / 空值 / 边界值 / 冲突拦截 / 关键词路由。
 */
class PromptBuilderTest {

    private fun spec(
        platform: WizardPlatform = WizardPlatform.KOTLIN,
        feature: String = "记事本 App",
        appName: String = "记事本",
        extra: String = ""
    ) = WizardSpec(
        platform, feature, "",
        if (platform == WizardPlatform.KOTLIN) PromptBuilder.KOTLIN_DEFAULT else PromptBuilder.WEB_DEFAULT,
        extra, appName
    )

    // ---------- validate ----------

    @Test
    fun validate_emptyFeature_returnsError() {
        assertNotNull(PromptBuilder.validate(spec(feature = "   ")))
    }

    @Test
    fun validate_featureAtHardLimit_accepted() {
        // 边界：恰好 300 字应放行
        val f = "功".repeat(PromptBuilder.HARD_LIMIT)
        assertNull(PromptBuilder.validate(spec(feature = f)))
    }

    @Test
    fun validate_featureOverHardLimit_rejected() {
        val f = "功".repeat(PromptBuilder.HARD_LIMIT + 1)
        assertTrue(PromptBuilder.validate(spec(feature = f))!!.contains("字数过长"))
    }

    @Test
    fun validate_appNameOver20Chars_rejected() {
        assertTrue(PromptBuilder.validate(spec(appName = "名".repeat(21)))!!.contains("应用名称过长"))
    }

    @Test
    fun validate_webWithAndroidWord_conflict() {
        val s = WizardSpec(WizardPlatform.WEB, "页面", "", PromptBuilder.WEB_DEFAULT, "调用 Android 传感器", "")
        assertTrue(PromptBuilder.validate(s)!!.contains("约束冲突"))
    }

    @Test
    fun validate_kotlinWithHtmlWord_conflict() {
        val s = WizardSpec(WizardPlatform.KOTLIN, "应用", "", PromptBuilder.KOTLIN_DEFAULT, "用 HTML 渲染", "")
        assertTrue(PromptBuilder.validate(s)!!.contains("约束冲突"))
    }

    @Test
    fun validate_cleanSpec_passes() {
        assertNull(PromptBuilder.validate(spec()))
        // WEB 平台必须携带 WEB 标签：KOTLIN_DEFAULT 含 [纯 Kotlin 实现] 会被正确拦截（另测）
        assertNull(PromptBuilder.validate(spec(platform = WizardPlatform.WEB, feature = "贪吃蛇网页")))
    }

    @Test
    fun validate_webSpecWithKotlinDefaultTags_conflict() {
        // 平台切到 WEB 但标签仍是 Kotlin 默认（如持久化恢复/切换竞态）→ 应被拦截，防串台
        val s = WizardSpec(WizardPlatform.WEB, "贪吃蛇网页", "", PromptBuilder.KOTLIN_DEFAULT, "", "")
        assertTrue(PromptBuilder.validate(s)!!.contains("约束冲突"))
    }

    // ---------- suggestPlatform ----------

    @Test
    fun suggestPlatform_webKeywords() {
        assertEquals(WizardPlatform.WEB, PromptBuilder.suggestPlatform("做一个贪吃蛇网页"))
        assertEquals(WizardPlatform.WEB, PromptBuilder.suggestPlatform("HTML 单文件计算器"))
    }

    @Test
    fun suggestPlatform_nativeKeywords() {
        assertEquals(WizardPlatform.KOTLIN, PromptBuilder.suggestPlatform("做一个安卓 APK 计步器"))
        assertEquals(WizardPlatform.KOTLIN, PromptBuilder.suggestPlatform("用蓝牙控制硬件"))
    }

    @Test
    fun suggestPlatform_blank_returnsNull() {
        assertNull(PromptBuilder.suggestPlatform(""))
        assertNull(PromptBuilder.suggestPlatform("   "))
    }

    @Test
    fun suggestPlatform_noKeywords_returnsNull() {
        assertNull(PromptBuilder.suggestPlatform("记事本"))
    }

    // ---------- recommendClasses ----------

    @Test
    fun recommendClasses_noteHit() {
        assertTrue(PromptBuilder.recommendClasses("记事本", WizardPlatform.KOTLIN).contains("Note"))
    }

    @Test
    fun recommendClasses_gameDiffersByPlatform() {
        assertTrue(PromptBuilder.recommendClasses("小游戏", WizardPlatform.KOTLIN).contains("GameView"))
        assertFalse(PromptBuilder.recommendClasses("小游戏", WizardPlatform.WEB).contains("GameView"))
    }

    @Test
    fun recommendClasses_miss_returnsEmpty() {
        assertEquals("", PromptBuilder.recommendClasses("天气查询", WizardPlatform.KOTLIN))
        assertEquals("", PromptBuilder.recommendClasses("", WizardPlatform.KOTLIN))
    }

    /**
     * [v12.18.7·D1] 回归：WEB 平台锚点不得含 MainActivity——LanguageGuard 把
     * "class MainActivity" 列为 Web 违规特征，向导若写进 Web prompt，
     * 模型一照抄就被语言隔离整稿清空（真机截图实测）。
     */
    @Test
    fun recommendClasses_webMustNotMentionMainActivity() {
        for (feature in listOf("记事本", "计算器", "单位换算", "登录", "商品列表"))
            assertFalse(
                "WEB 锚点含 MainActivity 会被 LanguageGuard 误杀：$feature",
                PromptBuilder.recommendClasses(feature, WizardPlatform.WEB).contains("MainActivity")
            )
        assertTrue(
            "KOTLIN 锚点应保留入口类 MainActivity",
            PromptBuilder.recommendClasses("记事本", WizardPlatform.KOTLIN).contains("MainActivity")
        )
    }

    // ---------- mobileAdaptText ----------

    @Test
    fun mobileAdaptText_kotlinMentionsInsetsAndStatusBar() {
        val t = PromptBuilder.mobileAdaptText(spec())
        assertTrue(t.contains("摄像头挖孔"))
        assertTrue(t.contains("状态栏"))
        assertTrue(t.contains("WindowInsets"))
    }

    @Test
    fun mobileAdaptText_webMentionsSafeArea() {
        val t = PromptBuilder.mobileAdaptText(spec(platform = WizardPlatform.WEB))
        assertTrue(t.contains("viewport-fit=cover"))
        assertTrue(t.contains("safe-area-inset-top"))
    }

    // ---------- build ----------

    @Test
    fun build_containsMobileAdaptAndAppName() {
        val p = PromptBuilder.build(spec(appName = "贪吃蛇"))
        assertTrue(p.contains("[手机适配]"))
        assertTrue(p.contains("贪吃蛇"))
        assertTrue(p.contains("[绝对约束]"))
        assertTrue(p.contains("[核心功能]"))
    }

    @Test
    fun build_blankAppName_fallsBackToDefault() {
        val p = PromptBuilder.build(spec(appName = "  "))
        assertTrue(p.contains("Generated App"))
    }

    @Test
    fun build_namedClasses_includesConstraint() {
        val s = WizardSpec(WizardPlatform.KOTLIN, "记事本", "Note, onSave()", emptySet(), "", "记事本")
        assertTrue(PromptBuilder.build(s).contains("[强制类名约束]"))
    }

    // ---------- 分步引擎 ----------

    @Test
    fun usesStepEngine_kotlinOnly() {
        assertTrue(PromptBuilder.usesStepEngine(spec()))
        assertFalse(PromptBuilder.usesStepEngine(spec(platform = WizardPlatform.WEB)))
    }

    @Test
    fun wizardSteps_returnsFourStepsWithAdaptInStep4() {
        val steps = PromptBuilder.wizardSteps(spec())
        assertEquals(4, steps.size)
        assertTrue(steps[3].instruction.contains("手机适配"))
        assertTrue(steps[3].instruction.contains("摄像头挖孔"))
    }
}

class WizardSpecTest {

    private fun spec(feature: String) =
        WizardSpec(WizardPlatform.KOTLIN, feature, "", emptySet(), "", "测试App")

    @Test
    fun packageName_isEighteenCharsWithValidPrefix() {
        val p = spec("记事本").packageName
        assertEquals(18, p.length)
        assertTrue(p.startsWith("com.gen."))
        assertTrue(p.drop(8).all { it in 'a'..'v' })
    }

    @Test
    fun packageName_deterministic() {
        assertEquals(spec("记事本").packageName, spec("记事本").packageName)
    }

    @Test
    fun packageName_differsForDifferentFeatures() {
        val a = spec("记事本 App").packageName
        val b = spec("贪吃蛇游戏").packageName
        assertTrue(a != b)
    }

    @Test
    fun safeAppName_blankFallsBack() {
        assertEquals("Generated App", WizardSpec(WizardPlatform.WEB, "页面", "", emptySet(), "", " ").safeAppName)
        assertEquals("我的应用", WizardSpec(WizardPlatform.WEB, "页面", "", emptySet(), "", " 我的应用 ").safeAppName)
    }

    @Test
    fun webSpec_packageNameSameLengthAsShellDefault() {
        // 与壳 manifest 写死的 com.example.webapp 等长（原地 AXML 替换的前提）
        assertEquals("com.example.webapp".length, spec("任意").packageName.length)
    }

    // ---------- [v12.18.9] Web prompt 混入「入口类 MainActivity」误杀回归 ----------

    @Test
    fun recommendClasses_webHasNoMainActivityAnchor() {
        val classes = PromptBuilder.recommendClasses("记事本 App：增删改查本地笔记", WizardPlatform.WEB)
        assertTrue(classes.contains("Note"))
        assertFalse(classes.contains("MainActivity"))
    }

    @Test
    fun reconcileClasses_autoClassesFollowPlatformSwitch() {
        val feature = "记事本 App：增删改查本地笔记"
        val kotlinClasses = PromptBuilder.recommendClasses(feature, WizardPlatform.KOTLIN)
        assertTrue(kotlinClasses.contains("入口类 MainActivity"))
        // 自动推荐原文 → 切 Web 时重算，去掉入口类锚点
        val web = PromptBuilder.reconcileClasses(kotlinClasses, feature, WizardPlatform.KOTLIN, WizardPlatform.WEB)
        assertFalse(web.contains("MainActivity"))
        assertTrue(web.contains("Note"))
        // 切回 Kotlin 时恢复
        assertTrue(PromptBuilder.reconcileClasses(web, feature, WizardPlatform.WEB, WizardPlatform.KOTLIN)
            .contains("入口类 MainActivity"))
    }

    @Test
    fun reconcileClasses_userEditedClassesNotOverwritten() {
        val feature = "记事本 App"
        val userEdited = "我自己的类 MyManager, 方法 doIt()"
        assertEquals(
            userEdited,
            PromptBuilder.reconcileClasses(userEdited, feature, WizardPlatform.KOTLIN, WizardPlatform.WEB)
        )
        assertEquals(
            "",
            PromptBuilder.reconcileClasses("", feature, WizardPlatform.KOTLIN, WizardPlatform.WEB)
        )
    }

    @Test
    fun webBuild_stripsMainActivityAnchorAsFinalDefense() {
        // 即便上游路径漏改（关键类残留「入口类 MainActivity」），Web prompt 也不允许出现
        val s = WizardSpec(
            platform = WizardPlatform.WEB,
            feature = "记事本",
            keyClasses = "数据类 Note, 列表适配 NoteAdapter, 逻辑方法 onSave() onDelete(), 入口类 MainActivity",
            tags = setOf("[单文件 (HTML/CSS/JS 合并)]"),
            extraConstraint = ""
        )
        val prompt = PromptBuilder.build(s)
        assertFalse(prompt.contains("MainActivity"))
        assertTrue(prompt.contains("Note"))
    }

    // ---------- [v12.25.0] 命名框：新建需求判定 + 软件名推断 ----------

    @Test
    fun isNewAppRequest_createDemand_true() {
        assertTrue(PromptBuilder.isNewAppRequest("制作一个记事本软件"))
        assertTrue(PromptBuilder.isNewAppRequest("开发一个贪吃蛇游戏"))
        assertTrue(PromptBuilder.isNewAppRequest("帮我写个计算器 App"))
    }

    @Test
    fun isNewAppRequest_followUp_false() {
        assertFalse(PromptBuilder.isNewAppRequest("继续"))
        assertFalse(PromptBuilder.isNewAppRequest("改成深色主题"))
        assertFalse(PromptBuilder.isNewAppRequest("加上一个按钮"))
        assertFalse(PromptBuilder.isNewAppRequest("你好"))
    }

    @Test
    fun inferAppName_knownScene_returnsSceneName() {
        assertEquals("记事本", PromptBuilder.inferAppName("制作一个记事本软件"))
        assertEquals("计算器", PromptBuilder.inferAppName("做一个计算器"))
        assertEquals("贪吃蛇", PromptBuilder.inferAppName("开发一个贪吃蛇游戏"))
    }

    @Test
    fun inferAppName_generic_extractsCorePhrase() {
        // 未命中已知场景时，从「制作/做一个XXX」提取核心短语并去掉软件/App 后缀
        assertEquals("记账本", PromptBuilder.inferAppName("帮我做一个记账本软件"))
    }

    @Test
    fun inferAppName_blank_returnsEmpty() {
        assertEquals("", PromptBuilder.inferAppName(""))
    }

    // [v12.26.0] 贴码打包唯一包名：18 字符、合法、同种子稳定、不同种子不同
    @Test
    fun uniquePackageName_is18CharsValid() {
        val pkg = com.minillama.uniquePackageName("记事本", "<html>hello</html>")
        assertEquals(18, pkg.length)
        assertTrue(pkg.startsWith("com.gen."))
        assertTrue(pkg.matches(Regex("[a-z.]+")))
    }

    @Test
    fun uniquePackageName_stableForSameSeed() {
        val a = com.minillama.uniquePackageName("记事本", "code-A")
        val b = com.minillama.uniquePackageName("记事本", "code-A")
        assertEquals(a, b)
    }

    @Test
    fun uniquePackageName_differsForDifferentSeed() {
        val a = com.minillama.uniquePackageName("记事本", "code-A")
        val b = com.minillama.uniquePackageName("记事本", "code-B")
        assertFalse(a == b)
    }
}
