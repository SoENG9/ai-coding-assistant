package com.minillama.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * [v10.0] 无状态代码块 Composable —— 性能优化的核心。
 *
 * 性能设计（对应需求的 5 条要求）：
 * 1) 节流：由 ViewModel 上游控制，本组件只在被发布新内容时重组。
 * 2) 限制重组范围：本组件无状态，行号与高亮都 remember/derivedStateOf 缓存；
 *    只有 code 字符串真正变化才重新计算，且计算放后台。
 * 3) 禁用光标动画：用只读 Text + 行号 Text，不用 TextField，天然无光标闪烁。
 * 4) 滚动防抖：外层横向滚动状态 remember 复用，不随重组重建。
 * 5) 异步语法高亮：LaunchedEffect(Dispatchers.Default) 后台解析，完成后更新 State。
 */
@Composable
fun CodeBlock(
    code: String,
    language: String,
    modifier: Modifier = Modifier,
    // [v12.27.0] 排错闭环：代码块上直接「应用到原代码」/「编译(套壳)打包 APK」。
    // 传 null 表示不显示对应按钮（闲聊模式、流式输出中、语言与当前模式不匹配时）。
    onApply: (() -> Unit)? = null,
    onBuild: (() -> Unit)? = null,
    buildLabel: String = "编译打包 APK",
    // [v12.29.0] 审查未通过草稿的「带着问题排错」。单独放在代码块底部一条，
    // 不挤进本来就紧张的标题栏（语言标签 + 应用 + 打包 + 复制）。
    onDebug: (() -> Unit)? = null
) {
    // 代码按行拆分（remember 缓存，code 不变不重算）
    val lines = remember(code) { code.split('\n') }
    /**
     * [v12.30.0] ANR 修复：单个 Text 一次最多排 80 行。
     * 长代码块整段交给 StaticLayout 做折行/measure 会占主线程数秒（日志栈：
     * StaticLayoutFactory → TextLayout → AndroidParagraph）。折叠后布局成本恒定，
     * 复制按钮仍然复制完整代码，展开按钮可看全文。
     */
    var expanded by remember { mutableStateOf(false) }
    val collapsed = !expanded && lines.size > 80
    val shownLines = if (collapsed) lines.take(80) else lines
    val shownText = remember(code, collapsed) { shownLines.joinToString("\n") }

    // 行号字符串（灰色细体）——纯静态，只依赖行数
    val gutter = remember(shownLines.size) {
        buildAnnotatedString {
            for (i in shownLines.indices) {
                if (i > 0) append('\n')
                append((i + 1).toString())
            }
        }
    }

    // 异步语法高亮：后台线程解析，避免主线程每次重组全量高亮
    var highlighted by remember { mutableStateOf<AnnotatedString?>(null) }
    LaunchedEffect(shownText) {
        val result = withContext(Dispatchers.Default) { SyntaxHighlighter.highlight(shownText) }
        highlighted = result
    }

    val textStyle = TextStyle(
        fontFamily = JetBrainsMono,
        fontSize = 12.5.sp,
        lineHeight = 18.75.sp, // 1.5 倍行距
        color = AppColors.Text,
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.None
        )
    )
    val gutterStyle = textStyle.copy(color = AppColors.TextDim)

    val scrollState = rememberScrollState()
    val shape = RoundedCornerShape(16.dp)
    val ctx = LocalContext.current
    var copied by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(AppColors.CodeBg)
    ) {
        // [v12.17.4] 语言标签条 + 右上角复制按钮（一键复制当前代码块）
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (language.isBlank()) "CODE" else language.uppercase(),
                color = AppColors.TextDim,
                fontSize = 10.sp,
                fontFamily = JetBrainsMono,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            // [v12.27.0] 排错闭环按钮：应用修正版 → 直接打包，省掉手动复制替换
            if (onApply != null) {
                CodeAction("应用到原代码", AppColors.Primary, onApply)
                Spacer(Modifier.width(2.dp))
            }
            if (onBuild != null) {
                CodeAction(buildLabel, AppColors.Green, onBuild)
                Spacer(Modifier.width(2.dp))
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                        val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("code", code))
                        copied = true
                        android.widget.Toast.makeText(ctx, "已复制代码", android.widget.Toast.LENGTH_SHORT).show()
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (copied) "✓" else "复制",
                    color = if (copied) AppColors.Green else AppColors.Primary,
                    fontSize = 11.sp
                )
            }
        }
        Row(
            modifier = Modifier
                .horizontalScroll(scrollState)
                .padding(start = 10.dp, end = 12.dp, top = 2.dp, bottom = 12.dp)
        ) {
            // 行号栏（固定，灰色细体）——softWrap=false 保证与正文逐行 1:1 对齐
            Text(
                text = gutter,
                style = gutterStyle,
                color = AppColors.TextDim,
                softWrap = false,
                modifier = Modifier
                    .padding(end = 12.dp)
                    .background(AppColors.CodeGutter)
            )
            // 代码正文（等宽、高亮、可横向滚动）
            // [v11.2] softWrap=false：长代码行不折行，改由横向滚动查看。
            //   修复此前长行折行导致「视觉行数 > 逻辑行数」、行号与代码错位、后半段代码无行号的问题。
            Text(
                text = highlighted ?: AnnotatedString(shownText),
                style = textStyle,
                softWrap = false
            )
        }
        if (collapsed || expanded && lines.size > 80) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .height(26.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(AppColors.Primary.copy(alpha = 0.12f))
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (collapsed) "展开剩余 ${lines.size - 80} 行" else "收起代码",
                        color = AppColors.Primary,
                        fontSize = 10.5.sp,
                        maxLines = 1
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "折叠只影响显示，复制/打包始终用完整代码",
                    color = AppColors.TextDim,
                    fontSize = 10.sp,
                    maxLines = 1
                )
            }
        }
        // [v12.29.0] 审查未通过草稿的排错入口：审查发现问题不再"把代码收走"，
        // 而是留在屏幕上，点这里带着问题清单直接修（代码仍可复制/打包）。
        if (onDebug != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .height(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(AppColors.Primary.copy(alpha = 0.16f))
                        .clickable { onDebug() }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "🐞 带着问题排错",
                        color = AppColors.Primary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "审查未通过 · 代码可改可打包",
                    color = AppColors.TextDim,
                    fontSize = 10.sp,
                    maxLines = 1
                )
            }
        }
    }
}

/** [v12.27.0] 代码块标题栏上的小文字按钮（应用 / 打包），28dp 高，不抢代码显示空间 */
@Composable
private fun CodeAction(label: String, color: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(28.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text = label, color = color, fontSize = 10.5.sp, maxLines = 1)
    }
}
