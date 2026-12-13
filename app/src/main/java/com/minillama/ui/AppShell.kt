package com.minillama.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.minillama.ChatViewModel

/**
 * [v13.4] 极简单页形态：按用户要求移除底部四 tab 导航栏（含中央 ⊕ 按钮）与
 * 发现/资料库/我的三个二级页，回归 ChatGPT 式单页对话流。
 * 线程持久化（ThreadStore）与新建对话内核保留，仅不再提供 tab 入口。
 */
@Composable
fun AppShell(vm: ChatViewModel, actions: ChatActions) {
    Box(modifier = Modifier.fillMaxSize().background(AppColors.Bg)) {
        ChatScreen(vm = vm, actions = actions)
    }
}
