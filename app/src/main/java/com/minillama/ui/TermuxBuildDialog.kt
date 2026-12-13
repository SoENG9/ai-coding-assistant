package com.minillama.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
import android.content.ClipboardManager
import android.content.Context
import android.content.ClipData
import android.widget.Toast
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.minillama.ChatViewModel
import com.minillama.TermuxStage

/**
 * [v14.5.0] Termux 联动编译面板。
 *
 * 两步走：
 *   ① 初始化编译环境：生成 setup_termux.sh → Termux 执行（换源、装 JDK17/gradle、下 SDK）
 *   ② 一键编译 APK：生成 ProjectBuild 工程 → build_apk.sh 后台 gradle → 轮询产物
 * 编译成功后按钮变成「安装 APK」，失败时把 build_log.txt 尾部直接显示出来。
 */
@Composable
fun TermuxBuildDialog(vm: ChatViewModel, actions: ChatActions) {
    val state by vm.termuxState.collectAsState()
    val envReady by vm.termuxEnvReady.collectAsState()
    val busy = state.stage == TermuxStage.ENV_RUNNING || state.stage == TermuxStage.BUILDING
    // [v15.0] 面板打开期间每 3 秒重读一次环境标志：用户在 Termux 装完回来，按钮自动解锁
    // [v15.0.24] while(true) 改为 isActive 守卫：Dialog 关闭/组合销毁时随协程取消退出，避免后台持续唤醒
    LaunchedEffect(Unit) {
        while (currentCoroutineContext().isActive) {
            actions.onTermuxRefreshEnv()
            delay(3_000)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                vm.setTermuxOpen(false)
            },
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 620.dp)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = AppColors.Surface)
        ) {
            Column(Modifier.padding(18.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "🧰 Termux 联动编译",
                        color = AppColors.Text, fontSize = 17.sp,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { vm.setTermuxOpen(false) }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "关闭", tint = AppColors.TextDim)
                    }
                }
                Text(
                    "App 负责生成标准 Gradle 工程，Termux 负责真实编译——AndroidX / Compose / 资源表都能编。",
                    color = AppColors.TextDim, fontSize = 11.sp, lineHeight = 16.sp
                )
                Spacer(Modifier.height(12.dp))

                // 状态卡
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(AppColors.SurfaceHigh, RoundedCornerShape(10.dp))
                        .border(1.dp, AppColors.Divider, RoundedCornerShape(10.dp))
                        .padding(12.dp)
                ) {
                    Text(
                        when (state.stage) {
                            TermuxStage.IDLE -> "未开始"
                            TermuxStage.ENV_RUNNING -> "环境初始化中"
                            TermuxStage.BUILDING -> "编译中（${state.elapsedSec}s）"
                            TermuxStage.SUCCESS -> "编译成功"
                            TermuxStage.FAILED -> "失败"
                        },
                        color = when (state.stage) {
                            TermuxStage.SUCCESS -> AppColors.Primary
                            TermuxStage.FAILED -> AppColors.Red
                            else -> AppColors.Text
                        },
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(state.message, color = AppColors.TextDim, fontSize = 11.sp, lineHeight = 16.sp)
                }

                // [v15.0.9] 失败时显式指向下方的可复制补救命令，别让用户再去聊天里找
                if (state.stage == TermuxStage.FAILED) {
                    Spacer(Modifier.height(8.dp))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(AppColors.Red.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
                            .border(1.dp, AppColors.Red.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                            .padding(10.dp)
                    ) {
                        Text("🆘 失败排查（先看这里）", color = AppColors.Red, fontSize = 12.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "若提示「超过 12 分钟没有日志」或「无法调起 Termux」，多半是 Termux 全新/重置，" +
                                "App 发的指令根本没执行。请到本面板底部「🆘 Termux 全新/重置？」区，" +
                                "在 Termux 里手动依次执行 ① 外部调用 ② 验证 ③ 存储授权 ④ 检查环境；" +
                                "若④报错说明 SDK 也丢了，回 App 点「① 初始化环境」重装，最后再点「② 一键编译 APK」。",
                            color = AppColors.Text, fontSize = 10.sp, lineHeight = 15.sp
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { actions.onTermuxInitEnv() },
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("① 初始化环境", fontSize = 12.sp, color = AppColors.Text)
                    }
                    Button(
                        onClick = { actions.onTermuxBuild() },
                        enabled = !busy && envReady,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = AppColors.Primary)
                    ) {
                        Text(if (envReady) "② 一键编译 APK" else "② 待配置环境", fontSize = 12.sp, color = Color.White)
                    }
                }
                if (state.stage == TermuxStage.SUCCESS && state.apkPath != null) {
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { actions.onTermuxInstall() },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = AppColors.Primary)
                        ) { Text("安装 APK", color = Color.White, fontSize = 13.sp) }
                        OutlinedButton(
                            onClick = { actions.onTermuxShareApk() },
                            modifier = Modifier.weight(1f)
                        ) { Text("分享 APK", fontSize = 13.sp, color = AppColors.Text) }
                    }
                }
                // [v15.0.29] 回传失败保底：编译已成功、APK 其实在公共目录时，用户可自行打开文件夹安装。
                // 成功/失败两种状态都显示——「编译成功但回传失败」正是最常见的场景（失败态）。
                if (state.stage == TermuxStage.SUCCESS || state.stage == TermuxStage.FAILED
                    || state.message.contains("回传")
                ) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { actions.onTermuxOpenApkFolder() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("📂 打开 APK 文件夹（回传失败时从这里装）", fontSize = 12.sp, color = AppColors.Primary) }
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { actions.onTermuxExportZip() }, modifier = Modifier.weight(1f)) {
                        Text("📦 导出完整工程 ZIP", color = AppColors.Primary, fontSize = 11.sp)
                    }
                    TextButton(onClick = { actions.onOpenTermuxApp() }, modifier = Modifier.weight(1f)) {
                        Text("打开 Termux", color = AppColors.TextDim, fontSize = 11.sp)
                    }
                }
                // [v15.0.33] 首次确认已持久化，这里提供重置入口，供重装/重置 Termux 后重新走向导
                TextButton(onClick = { actions.onTermuxResetWizard() }, modifier = Modifier.fillMaxWidth()) {
                    Text("🔄 重新配置 Termux / 重看向导", color = AppColors.TextDim, fontSize = 11.sp)
                }

                // [v15.0.10] 报错块只在真正失败时显示：编译中日志尾部是解压/进度，标红会误导用户
                if (state.stage == TermuxStage.FAILED && state.errorLines.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text("⚠️ 编译报错", color = AppColors.Red, fontSize = 11.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        state.errorLines,
                        color = AppColors.Red,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 18,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(AppColors.Red.copy(alpha = 0.08f), RoundedCornerShape(8.dp))
                            .padding(8.dp)
                    )
                }

                if (state.logTail.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text("build_log.txt 尾部", color = AppColors.TextDim, fontSize = 10.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        state.logTail,
                        color = AppColors.TextDim,
                        fontSize = 9.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 14,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0x22000000), RoundedCornerShape(8.dp))
                            .padding(8.dp)
                    )
                }

                // [v15.0.9] 全新/重置 Termux 的全部手动命令集中在这里，均可一键复制；失败时上方会提示来这里
                Spacer(Modifier.height(12.dp))
                Text(
                    "🆘 Termux 全新/重置？手动补救（4 步都可复制）",
                    color = AppColors.Red, fontSize = 12.sp
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "如果 Termux 重装/清过数据，之前的 allow-external-apps 和 SDK 全没了，" +
                        "App 发的指令会被静默拒绝——自动配置按钮也会失效。" +
                        "必须在 Termux 里手动敲一次（整段复制粘贴，别拆开逐行敲）：",
                    color = AppColors.TextDim, fontSize = 10.sp, lineHeight = 15.sp
                )
                Spacer(Modifier.height(6.dp))
                Text("① 打开外部调用并立即生效（必须）", color = AppColors.Primary, fontSize = 10.sp)
                CopyableCommand(com.minillama.TermuxScripts.ALLOW_EXTERNAL_COMMAND)
                Spacer(Modifier.height(4.dp))
                Text("② 验证：看到 allow-external-apps = true 才算成功", color = AppColors.Primary, fontSize = 10.sp)
                CopyableCommand(com.minillama.TermuxScripts.VERIFY_EXTERNAL_COMMAND)
                Spacer(Modifier.height(4.dp))
                Text("③ 存储授权（弹出授权框点【允许】）", color = AppColors.Primary, fontSize = 10.sp)
                CopyableCommand(com.minillama.TermuxScripts.SETUP_STORAGE_COMMAND)
                Spacer(Modifier.height(4.dp))
                Text("④ 检查环境：JDK / Gradle / SDK 缺任一都会报错", color = AppColors.Primary, fontSize = 10.sp)
                CopyableCommand(com.minillama.TermuxScripts.CHECK_ENV_COMMAND)
                CopyableCommand(com.minillama.TermuxScripts.CHECK_PUBLIC_DIR_COMMAND)
                Spacer(Modifier.height(6.dp))
                Text(
                    "正确顺序：①→②→③→回 App 点「① 初始化环境」装 SDK → 再用④确认全通过 → 最后点「② 一键编译 APK」。",
                    color = AppColors.TextDim, fontSize = 10.sp, lineHeight = 15.sp
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { actions.onTermuxSetupStorage() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("🔑 自动存储授权", fontSize = 10.sp, color = AppColors.Text)
                    }
                    OutlinedButton(
                        onClick = { actions.onTermuxAutoConfig() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("⚡ 自动配置（环境已装好时）", fontSize = 10.sp, color = AppColors.Text)
                    }
                }
                Spacer(Modifier.height(6.dp))
                // [v15.0.4] Android 10+ Termux 后台启动会话必需「显示在其他应用上层」权限
                Button(
                    onClick = { actions.onTermuxGrantOverlay() },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.SurfaceHigh)
                ) {
                    Text("🔓 授权悬浮窗权限（弹 Display over other apps 时必点）", fontSize = 11.sp, color = AppColors.Primary)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "若 Termux 弹「Display over other apps」提示，点上面按钮跳转到 Termux 的「显示在其他应用上层」开关并打开——" +
                        "Android 10+ Termux 从后台启动终端必须开它，否则编译指令会被拒。",
                    color = AppColors.TextDim, fontSize = 10.sp, lineHeight = 15.sp
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "编译已全自动：App 会把工程打包到公共目录、由 Termux 编译后自动回传 APK 与日志，无需手动 cd。" +
                        "若提示无权限访问公共目录，请先点上面的「🔑 自动请求 Termux 存储授权」并允许，再编译。",
                    color = AppColors.TextDim, fontSize = 10.sp, lineHeight = 15.sp
                )
            }
        }
    }
}

/**
 * [v15.0.3] 可一键复制的命令块：只复制命令本身（不含中文说明），
 * 点整块或右上角复制图标即写入剪贴板并 Toast 确认。
 */
@Composable
internal fun CopyableCommand(command: String) {
    val ctx = LocalContext.current
    val copy: () -> Unit = {
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Termux 命令", command))
            Toast.makeText(ctx, "已复制命令，到 Termux 长按粘贴", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(ctx, "复制失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .background(Color(0x22000000), RoundedCornerShape(8.dp))
            .clickable(onClick = copy)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            command,
            color = AppColors.Primary,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(4.dp))
        Text("📋 复制", color = AppColors.TextDim, fontSize = 10.sp)
    }
}
