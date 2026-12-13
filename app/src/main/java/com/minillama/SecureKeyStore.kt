package com.minillama

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.util.Base64

/**
 * [v15.0.24] API Key 硬件级加密存储（替代可逆 XOR 混淆）。
 *
 * 背景：旧 [obfuscateKey] 用固定盐 XOR + Base64，属可逆混淆，root/备份下易还原。
 * 本类用 Android Keystore（AES-256/GCM）加密，密钥由系统密钥库保管、不可导出，
 * 大幅提高逆向门槛起。存储格式带 [PREFIX] 前缀以兼容旧数据：
 *   - 新值：`ks:<base64(iv|cipher)>` → Keystore 解密
 *   - 旧值：无前缀的 XOR 混淆 → 交给 [deobfuscateKey] 兼容读取（读后下次保存自动升级）
 *
 * 只依赖 Context，不涉及 JVM 单测（单测仅覆盖 [obfuscateKey]/[deobfuscateKey] 纯函数）。
 */
object SecureKeyStore {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "llama_api_key_aes"
    private const val PREFIX = "ks:"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LEN = 12
    private const val TAG_LEN = 128

    @Volatile
    private var cachedKey: SecretKey? = null

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey?.let {
            cachedKey = it
            return it
        }
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            .apply { init(spec) }.generateKey()
        cachedKey = key
        return key
    }

    /** 加密明文并返回带前缀的存储串；失败返回空串（调用方据此降级到旧混淆） */
    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, getOrCreateKey()) }
            val payload = cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            PREFIX + Base64.encodeToString(payload, Base64.NO_WRAP)
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * 解密存储串：新格式走 Keystore，旧格式（无前缀）回退 [deobfuscateKey] 兼容升级。
     * 任何失败返回空串，绝不抛异常到存储层。
     */
    fun decrypt(stored: String): String {
        if (stored.isEmpty()) return ""
        if (!stored.startsWith(PREFIX)) return deobfuscateKey(stored)  // 旧数据兼容
        return try {
            val payload = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            if (payload.size <= IV_LEN) return ""
            val iv = payload.copyOfRange(0, IV_LEN)
            val cipherText = payload.copyOfRange(IV_LEN, payload.size)
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_LEN, iv))
            }
            String(cipher.doFinal(cipherText), Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }
}
