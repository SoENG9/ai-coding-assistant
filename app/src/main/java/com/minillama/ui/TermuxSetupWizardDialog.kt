package com.minillama.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.clip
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.minillama.ChatViewModel
import com.minillama.TermuxScripts

/**
 * [v15.0] Termux 首次联动「防呆向导」。
 *
 * [v15.0.33] 精简改版：只保留三步核心操作，冗长的验证命令 / 悬浮窗 / 存储授权细节
 * 收进「其他必要设置」折叠区，默认不打扰。首次确认后由 MainActivity 持久化标志，
 * 之后不再弹本向导。
 */
@Composable
fun TermuxSetupWizardDialog(vm: ChatViewModel, actions: ChatActions) {
    var showMore by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                vm.setTermuxWizardOpen(false)
            },
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 600.dp)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = AppColors.Surface)
        ) {
            Column(Modifier.padding(18.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("🧰 Termux 首次配置", color = AppColors.Text, fontSize = 17.sp,
                        modifier = Modifier.weight(1f))
                    IconButton(onClick = { vm.setTermuxWizardOpen(false) }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "关闭", tint = AppColors.TextDim)
                    }
                }
                Text(
                    "只需配置一次，之后可直接编译。跟着下面 3 步走，约 10~20 分钟。",
                    color = AppColors.TextDim, fontSize = 11.sp, lineHeight = 16.sp
                )
                Spacer(Modifier.height(14.dp))

                // 步骤 ①
                StepHeader("① 允许本 App 调用 Termux（必须）")
                Text(
                    "整段复制下面命令，到 Termux 长按粘贴后回车一次，打开外部调用开关。",
                    color = AppColors.TextDim, fontSize = 11.sp, lineHeight = 16.sp
                )
                Spacer(Modifier.height(6.dp))
                CopyableCommand(TermuxScripts.ALLOW_EXTERNAL_COMMAND)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { actions.onOpenTermuxApp() },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("打开 Termux", fontSize = 12.sp, color = AppColors.Text) }

                // [v15.0.33] 验证命令 / 悬浮窗 / 存储授权收进折叠区，默认不显示
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            showMore = !showMore
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("其他必要设置（验证 / 悬浮窗 / 存储授权）", color = AppColors.TextDim, fontSize = 11.sp,
                        modifier = Modifier.weight(1f))
                    Icon(
                        if (showMore) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null, tint = AppColors.TextDim, modifier = Modifier.size(16.dp)
                    )
                }
                if (showMore) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .background(AppColors.SurfaceHigh, RoundedCornerShape(8.dp))
                            .border(1.dp, AppColors.Divider, RoundedCornerShape(8.dp))
                            .padding(10.dp)
                    ) {
                        Text("验证：看到 allow-external-apps = true 才算成功", color = AppColors.Primary, fontSize = 10.sp)
                        Spacer(Modifier.height(4.dp))
                        CopyableCommand(TermuxScripts.VERIFY_EXTERNAL_COMMAND)
                        Spacer(Modifier.height(8.dp))
                        Text("Android 10+ 需给 Termux「显示在其他应用上层」权限才能后台编译：",
                            color = AppColors.TextDim, fontSize = 10.sp, lineHeight = 15.sp)
                        Spacer(Modifier.height(4.dp))
                        OutlinedButton(onClick = { actions.onTermuxGrantOverlay() }, modifier = Modifier.fillMaxWidth()) {
                            Text("🔓 授权悬浮窗权限", fontSize = 11.sp, color = AppColors.Primary)
                        }
                        Spacer(Modifier.height(8.dp))
                        Text("让 Termux 访问公共 Download 目录（编译产物走这里），弹框点【允许】：",
                            color = AppColors.TextDim, fontSize = 10.sp, lineHeight = 15.sp)
                        Spacer(Modifier.height(4.dp))
                        CopyableCommand(TermuxScripts.SETUP_STORAGE_COMMAND)
                        Spacer(Modifier.height(4.dp))
                        OutlinedButton(onClick = { actions.onTermuxSetupStorage() }, modifier = Modifier.fillMaxWidth()) {
                            Text("🔑 自动请求存储授权（免手敲）", fontSize = 11.sp, color = AppColors.Primary)
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))

                // 步骤 ②
                StepHeader("② 安装编译环境（JDK + Gradle + Android SDK）")
                Text(
                    "回到本 App 点下面按钮，自动装编译环境（约 300MB，让 Termux 保持前台）。",
                    color = AppColors.TextDim, fontSize = 11.sp, lineHeight = 16.sp
                )
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = { actions.onTermuxInitEnv() },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.Primary)
                ) { Text("② 初始化编译环境", fontSize = 12.sp, color = Color.White) }
                Spacer(Modifier.height(14.dp))

                // 步骤 ③
                StepHeader("③ 检测并继续")
                Text(
                    "环境装完后点下面按钮，全部就位即放行「一键编译 APK」。",
                    color = AppColors.TextDim, fontSize = 11.sp, lineHeight = 16.sp
                )
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = { actions.onTermuxWizardCheck() },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.Primary)
                ) { Text("✅ 我已配置，检测并继续", fontSize = 12.sp, color = Color.White) }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = { actions.onTermuxSkipCheck() },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("已手动配置完成，跳过检测（强制解锁）", fontSize = 11.sp, color = AppColors.TextDim) }
                Spacer(Modifier.height(12.dp))
                Text(
                    "提示：此配置只需做一次，确认后 App 会记住状态，下次直接编译。若以后重装/重置了 Termux，可在编译面板里点「重新配置」。",
                    color = AppColors.TextDim, fontSize = 10.sp, lineHeight = 15.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(AppColors.SurfaceHigh, RoundedCornerShape(8.dp))
                        .border(1.dp, AppColors.Divider, RoundedCornerShape(8.dp))
                        .padding(8.dp)
                )
            }
        }
    }
}

@Composable
private fun StepHeader(text: String) {
    Text(text, color = AppColors.Primary, fontSize = 13.sp)
    Spacer(Modifier.height(4.dp))
}
