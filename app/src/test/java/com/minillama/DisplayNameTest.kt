package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [v12.22.9] displayNameForModel 回归测试。
 * 该函数在模型切换后的主线程 UI 刷新路径上高频调用，本版把内部的 Regex/集合
 * 提为文件级单例以消除内存压力下的 native 分配阻塞（ANR）。这些用例锁定
 * 单例化前后显示名完全一致，杜绝性能优化引入回归。
 */
class DisplayNameTest {

    @Test
    fun stripsGgufSuffixAndTimestamp() {
        // URI 参数 + 目录 + .gguf 后缀 + 纯数字时间戳都要去掉
        assertEquals("Qwen3", displayNameForModel("qwen3-1796430116830.gguf"))
        assertEquals("Qwen3", displayNameForModel("/data/models/qwen3-1796430116830.gguf?token=x"))
    }

    @Test
    fun keepsQuantAndSizeTokens() {
        // 锁定既有规范化行为：含点号的量化名按原样保留（本测试只验证单例化不改变输出）
        assertEquals("Nanbeige4.1-3B.Q4_K_M", displayNameForModel("Nanbeige4.1-3B.Q4_K_M.gguf"))
        val qwen = displayNameForModel("Parable-Qwen3-4B-Claude-Fable-5-GGUF-Q4_K_M.gguf")
        assertEquals(true, qwen.contains("Qwen3") && qwen.contains("4B"))
    }

    @Test
    fun normalizesFamilyCase() {
        assertEquals("MiniCPM-v", displayNameForModel("minicpm-v.gguf"))
        assertEquals("DeepSeek-R1", displayNameForModel("deepseek-r1.gguf"))
    }

    @Test
    fun repeatedCallsAreStable() {
        // 单例化后重复调用结果必须稳定（模拟主线程多次刷新）
        val name = "MiniCPM-V-4_7-1B-Q8_0.gguf"
        val first = displayNameForModel(name)
        repeat(100) { assertEquals(first, displayNameForModel(name)) }
    }
}
