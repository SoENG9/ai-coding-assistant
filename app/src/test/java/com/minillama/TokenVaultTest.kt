package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [v13.5.0] Token 管家纯逻辑单测：额度错误判定 / 轮换池构建 / 余额 JSON 解析。
 */
class TokenVaultTest {

    // ========== QuotaRotator.isQuotaError ==========

    @Test
    fun quotaError_byHttpCode() {
        assertTrue(QuotaRotator.isQuotaError(402, "账户余额不足，请充值后重试"))
        assertTrue(QuotaRotator.isQuotaError(429, "请求过于频繁，请稍后再试"))
    }

    @Test
    fun quotaError_byMessageKeyword() {
        assertTrue(QuotaRotator.isQuotaError(500, "Insufficient Quota in your account"))
        assertTrue(QuotaRotator.isQuotaError(200, "账户欠费，请充值"))
        assertTrue(QuotaRotator.isQuotaError(400, "额度已用尽"))
    }

    @Test
    fun nonQuotaError_notTriggerRotation() {
        assertFalse(QuotaRotator.isQuotaError(401, "API Key 无效或已过期"))
        assertFalse(QuotaRotator.isQuotaError(404, "接口地址或模型名不正确"))
        assertFalse(QuotaRotator.isQuotaError(500, "服务商暂时不可用"))
        assertFalse(QuotaRotator.isQuotaError(200, "连接成功"))
    }

    // ========== QuotaRotator.markKey / buildPoolEx ==========

    @Test
    fun markKey_format() {
        assertEquals("deepseek|deepseek-chat", QuotaRotator.markKey("deepseek", "deepseek-chat"))
    }

    @Test
    fun pool_currentProviderModelsFirst_thenOtherKeyedProviders() {
        val keys = mapOf("deepseek" to "sk-ds", "kimi" to "sk-kimi")
        val models = mapOf(
            "deepseek" to listOf("deepseek-chat", "deepseek-reasoner"),
            "kimi" to listOf("moonshot-v1-8k")
        )
        val pool = QuotaRotator.buildPoolEx("deepseek", "deepseek-chat", keys, models, emptySet())
        // 第一个候选：当前服务商内的下一个模型
        assertEquals("deepseek", pool[0].providerId)
        assertEquals("deepseek-reasoner", pool[0].model)
        assertEquals("sk-ds", pool[0].apiKey)
        // 之后是其它已填 Key 服务商（按 ALL 展示顺序）
        assertTrue(pool.any { it.providerId == "kimi" && it.model == "moonshot-v1-8k" && it.apiKey == "sk-kimi" })
        // 当前 (服务商,模型) 自身不在池中
        assertTrue(pool.none { it.providerId == "deepseek" && it.model == "deepseek-chat" })
    }

    @Test
    fun pool_excludesExhaustedAndUnkeyed() {
        val keys = mapOf("deepseek" to "sk-ds")   // kimi 未填 Key
        val models = mapOf(
            "deepseek" to listOf("deepseek-chat", "deepseek-reasoner"),
            "kimi" to listOf("moonshot-v1-8k")
        )
        val pool = QuotaRotator.buildPoolEx(
            "deepseek", "deepseek-chat", keys, models,
            exclude = setOf("deepseek|deepseek-reasoner")
        )
        assertTrue(pool.none { it.providerId == "kimi" })            // 无 Key 不参与
        assertTrue(pool.none { it.providerId == "deepseek" && it.model == "deepseek-reasoner" })
        assertTrue(pool.isEmpty())
    }

    @Test
    fun pool_fallsBackToProviderDefaults_whenModelListEmpty() {
        val keys = mapOf("kimi" to "sk-kimi")
        val pool = QuotaRotator.buildPoolEx("deepseek", "deepseek-chat", keys, emptyMap(), emptySet())
        // kimi 未提供模型列表 → 用 CloudProviders 表里的 defaultModels
        assertEquals("kimi", pool.first().providerId)
        assertEquals("moonshot-v1-8k", pool.first().model)
    }

    @Test
    fun candidate_toCloudConfig() {
        val c = QuotaRotator.CloudCandidate(
            providerId = "kimi", providerName = "Kimi", model = "moonshot-v1-8k",
            endpoint = "https://api.moonshot.cn/v1/chat/completions", apiKey = "sk"
        )
        val cfg = c.toCloudConfig()
        assertTrue(cfg.enabled)
        assertTrue(cfg.rotationEnabled)
        assertEquals("kimi", cfg.providerId)
        assertEquals("moonshot-v1-8k", cfg.model)
    }

    // ========== BalanceQuerier JSON 解析 ==========

    @Test
    fun jsonValue_basicAndEscaped() {
        assertEquals("12.34", BalanceQuerier.jsonStringValue("""{"total_balance":"12.34"}""", "total_balance"))
        assertEquals("CNY", BalanceQuerier.jsonStringValue("""{"a":1,"currency" : "CNY"}""", "currency"))
        assertEquals("x\"y", BalanceQuerier.jsonStringValue("""{"k":"x\"y"}""", "k"))
        assertNull(BalanceQuerier.jsonStringValue("""{"other":1}""", "missing"))
        // reasoning_content 类似键不误命中（精确匹配 "content" 键名）
        assertNull(BalanceQuerier.jsonStringValue("""{"reasoning_content":"abc"}""", "content"))
    }

    @Test
    fun parseDeepSeekBalance() {
        val body = """{"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"18.90"}]}"""
        val row = BalanceQuerier.parseDeepSeekBalance(body)
        assertTrue(row.ok)
        assertTrue(row.balanceText.contains("18.90"))
        assertTrue(row.balanceText.contains("CNY"))
    }

    @Test
    fun parseDeepSeekBalance_empty() {
        val row = BalanceQuerier.parseDeepSeekBalance("""{"is_available":false}""")
        assertFalse(row.ok)
    }

    @Test
    fun parseMoonshotBalance() {
        val body = """{"code":0,"data":{"available_balance":"96.00","total_balance":"100.00","currency":"CNY"}}"""
        val row = BalanceQuerier.parseMoonshotBalance(body)
        assertTrue(row.ok)
        assertTrue(row.balanceText.contains("96.00"))
        assertEquals("kimi", row.providerId)
    }
}
