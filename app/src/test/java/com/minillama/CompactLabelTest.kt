package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * [v12.34.0] compactModelLabel 回归测试：底栏模型 chip 只显示「模型族 + 核心参数」，
 * 让用户在移动端一眼判断速度与上下文限制。锁定多种真实 .gguf 命名格式的输出。
 */
class CompactLabelTest {

    @Test
    fun qwenCoderFamilyKeepsSize() {
        assertEquals("Qwen2.5 1.5B", compactModelLabel("qwen2.5-coder-1.5b-instruct-q4_k_m.gguf"))
        assertEquals("Qwen2.5 3B", compactModelLabel("qwen2.5-coder-3b-instruct-q4_k_m.gguf"))
        assertEquals("Qwen2.5 0.5B", compactModelLabel("qwen2.5-coder-0.5b-instruct-q4_k_m.gguf"))
    }

    @Test
    fun stripsTimestampPathAndUri() {
        assertEquals("Qwen3 4B", compactModelLabel("/data/models/Qwen3-4B-Q4_K_M.gguf?token=x"))
        assertEquals("Qwen3 4B", compactModelLabel("qwen3-1796430116830-4B.gguf"))
    }

    @Test
    fun otherFamiliesAndNoSize() {
        // Llama-3 里的连字符会先匹配到 llama 前缀，归一为 Llama + 8B
        assertEquals("Llama 8B", compactModelLabel("Meta-Llama-3-8B-Instruct-Q5_K_M.gguf"))
        assertEquals("DeepSeek-R1", compactModelLabel("deepseek-r1.gguf"))
    }

    @Test
    fun compactLabelIsMuchShorterThanFullName() {
        val compact = compactModelLabel("qwen2.5-coder-1.5b-instruct-q4_k_m.gguf")
        assertEquals(true, compact.length <= 12)
        assertEquals(false, compact.contains("coder"))
        assertEquals(false, compact.contains("instruct"))
    }

    // [v12.34.1] 去正则化（纯字符串扫描）后的行为锁定：覆盖规模提取的边界与误匹配防护
    @Test
    fun sizeExtractionBoundaries() {
        // 时间戳里的纯数字段、量化代号 Q4_K_M 都不能被当成参数规模
        assertEquals("Qwen3 4B", compactModelLabel("qwen3-1796430116830-4B-Q4_K_M.gguf"))
        // 小写 b/m、带小数点、整数 B 均支持
        assertEquals("Qwen3 4B", compactModelLabel("qwen3-4b.gguf"))
        assertEquals("Qwen2.5 0.5B", compactModelLabel("qwen2.5-0.5b-instruct.gguf"))
        // b 后面紧跟字母不算边界（原正则 (?=\b|...) 同样不匹配），退化为族名 + 下一处规模
        assertEquals("Qwen2.5 1.5B", compactModelLabel("qwen2.5-1.5B-instruct-q4_k_m.gguf"))
    }

    @Test
    fun familyTokenBoundaries() {
        // 族名必须作为独立 token：qwen2.5 的「.」是合法边界，长前缀优先
        assertEquals("Qwen2.5 3B", compactModelLabel("Qwen2.5_Coder_3B.gguf"))
        // 无已知族时回退到首个 '-'/' ' 前的段并首字母大写
        assertEquals("Unknown", compactModelLabel("Unknown-v2-model.gguf"))
    }

    @Test
    fun emptyAndNoGgufSuffix() {
        assertEquals("模型", compactModelLabel(""))
        assertEquals("模型", compactModelLabel("?.gguf"))
        // 无 .gguf 后缀也能解析
        assertEquals("Qwen3 8B", compactModelLabel("Qwen3-8B"))
    }

    // [v15.0.21] 云端模型名同样要走缩短：底栏算力胶囊显示原始云端名（如 openai/gpt-oss-120b）
    // 过长会把右侧 🐞 排错按钮挤变形。缩短后只留「族 + 规模」，宽度可控。
    @Test
    fun cloudModelNamesAreShortened() {
        // openai/gpt-oss-120b → 取路径尾 gpt-oss-120b，识别 gpt 族 + 120b 规模
        val openrouter = compactModelLabel("openai/gpt-oss-120b")
        assertTrue("云端名必须缩短到 12 字以内，实际=$openrouter", openrouter.length <= 12)
        assertFalse("不应残留 openai/ 前缀", openrouter.contains("openai/"))
        // 纯云端名（无 .gguf 后缀）同样缩短
        val qwen = compactModelLabel("qwen-plus")
        assertTrue("qwen-plus 缩短后应很短，实际=$qwen", qwen.length <= 8)
    }
}
