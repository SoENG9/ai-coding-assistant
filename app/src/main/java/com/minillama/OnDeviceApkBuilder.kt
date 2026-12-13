package com.minillama

import android.content.Context
import android.util.Log
import com.android.apksig.ApkSigner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * [v11.9] 端侧「一键出包」——把 AI 生成的 HTML 组装成可安装的签名 APK，全程无需 PC/Java/Termux。
 *
 * 设计（对照 PocketCode 的构建链，但只做 WebView 套壳这一条最稳的路径）：
 *   重工具链（kotlinc + aapt2）由开发者在 PC 上一次性预编译成壳组件，内置在 assets/shell/：
 *     - classes.dex      WebView Activity + iappyx 桥接 + kotlin-stdlib（自包含）
 *     - shell-res.apk    aapt2 编译好的二进制 AndroidManifest + resources.arsc
 *     - signing-key.p8 / signing-cert.der  固定签名密钥的 DER（覆盖安装签名一致；[v12.2] 不再用 JKS）
 *   端侧运行时的活很轻：
 *     ① 读壳组件 + 用户 HTML
 *     ② 用 ZipOutputStream 组装未签名 APK（shell-res.apk 条目 + classes.dex + assets/index.html）
 *     ③ 用 apksig（纯 Java，无 native 依赖）签名 v1+v2+v3
 *     ④ 输出 APK 文件，交给 PackageInstaller 安装
 *
 * 为什么不用端侧 aapt2/kotlinc：aapt2 arm64 官方无产物、Android 10+ 禁 execve 私有目录二进制，
 * 且工具链 ~119MB 与「应用瘦身」冲突。预编译壳把这一切移到构建期，端侧零 native 执行。
 */
object OnDeviceApkBuilder {

    const val SHELL_ASSETS = "shell"

    // [v12.18.0] 壳资产的固定标识（预编译，dex 类名无法随包名变化）
    private const val SHELL_PACKAGE = "com.example.webapp"
    /** 壳 dex 里 activity 的真实全名——manifest patch 后必须用全名指向它，否则 ClassNotFound 闪退 */
    private const val SHELL_MAIN_ACTIVITY = "com.example.webapp.MainActivity"
    /** 壳 resources.arsc 里写死的应用名（patch 成用户向导里填的软件名） */
    private const val SHELL_APP_NAME = "Generated App"

    data class BuildResult(val apkFile: File, val sizeBytes: Long)

    class BuildException(message: String, cause: Throwable? = null) : Exception(message, cause)

    /** 从 assets 读全部字节 */
    private fun readAsset(ctx: Context, path: String): ByteArray = try {
        ctx.assets.open(path).use { it.readBytes() }
    } catch (e: Exception) {
        throw BuildException("缺少内置壳组件：$path（请确认 assets/$path 存在）", e)
    }

    /**
     * 组装未签名 APK。
     * shell-res.apk 里是编译好的 AndroidManifest.xml / resources.arsc / res/...，
     * 全部原样拷入；再追加 classes.dex（未压缩 STORED）与 assets/index.html（DEFLATED）。
     */
    private fun assembleUnsigned(
        resApk: ByteArray,
        dex: ByteArray,
        /** [v12.18.0] 用户 HTML；null = 不带（Kotlin 编译路径无 assets/index.html） */
        html: String?,
        /** [v12.18.0] patch 后的字节表（AndroidManifest.xml / resources.arsc）；缺省 = 原样 */
        patchedEntries: Map<String, ByteArray> = emptyMap()
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            // 1) 拷贝壳资源包的所有条目（保留其原始压缩方式与时间戳）
            val tmp = File.createTempFile("shellres", ".apk")
            tmp.writeBytes(resApk)
            try {
                ZipFile(tmp).use { zf ->
                    val entries = zf.entries()
                    while (entries.hasMoreElements()) {
                        val e = entries.nextElement()
                        if (e.isDirectory) continue
                        val ne = ZipEntry(e.name)
                        ne.time = e.time
                        if (e.name == "AndroidManifest.xml" || e.name == "resources.arsc") {
                            ne.method = ZipEntry.STORED
                            // [v12.18.0] manifest/arsc 用 patch 过的版本（应用名 + 包名 + activity 全名）
                            val data = patchedEntries[e.name] ?: zf.getInputStream(e).readBytes()
                            ne.size = data.size.toLong()
                            ne.compressedSize = data.size.toLong()
                            ne.crc = crc32(data)
                            zos.putNextEntry(ne)
                            zos.write(data)
                        } else {
                            ne.method = ZipEntry.DEFLATED
                            zos.putNextEntry(ne)
                            zf.getInputStream(e).use { it.copyTo(zos) }
                        }
                        zos.closeEntry()
                    }
                }
            } finally {
                tmp.delete()
            }

            // 2) classes.dex —— 必须 STORED（Android 要求 dex 不压缩）
            val dexEntry = ZipEntry("classes.dex").apply {
                method = ZipEntry.STORED
                size = dex.size.toLong()
                compressedSize = dex.size.toLong()
                crc = crc32(dex)
                time = 0
            }
            zos.putNextEntry(dexEntry)
            zos.write(dex)
            zos.closeEntry()

            // 3) assets/index.html —— 用户 HTML（Kotlin 编译路径无此项）
            if (html != null) {
                val htmlBytes = html.toByteArray(Charsets.UTF_8)
                val htmlEntry = ZipEntry("assets/index.html").apply {
                    method = ZipEntry.DEFLATED
                    time = 0
                }
                zos.putNextEntry(htmlEntry)
                zos.write(htmlBytes)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun crc32(data: ByteArray): Long {
        val crc = java.util.zip.CRC32()
        crc.update(data)
        return crc.value
    }

    /**
     * [v12.18.0] 壳 manifest + resources.arsc 的统一 patch（取代 v12.17.1 的等长字节替换）：
     *  ① package：com.example.webapp → 唯一包名（安装不覆盖）；
     *  ② activity：相对名 .MainActivity → 全名。旧实现只换 package，activity 被解析成
     *     <新包>.MainActivity，而壳 dex 的类还是 com.example.webapp.MainActivity →
     *     ClassNotFound → 打开闪退（HTML 路径的真凶）。[activityClass] 由调用方按 dex 实际类名给：
     *     HTML 路径 = SHELL_MAIN_ACTIVITY（壳 dex 类名不变）；Kotlin 编译路径 = <新包>.MainActivity。
     *  ③ 应用名：壳 arsc 的 app_name（写死 "Generated App"）→ 用户向导填的软件名。
     *  全部走 BinaryResPatcher 字符串池重建；任一替换未命中即抛异常，不产出损坏 APK。
     */
    private fun patchShellEntries(
        resApk: ByteArray, newPackage: String, activityClass: String, appName: String
    ): Map<String, ByteArray> {
        val out = mutableMapOf<String, ByteArray>()

        val manifest = extractEntry(resApk, "AndroidManifest.xml")
        val axml = BinaryResPatcher.patch(
            manifest,
            mapOf(
                SHELL_PACKAGE to if (newPackage.isBlank()) SHELL_PACKAGE else newPackage,
                ".MainActivity" to activityClass
            )
        )
        if (!axml.allHit) throw BuildException("壳 manifest 结构不匹配，无法安全 patch（missed=${axml.missed}）")
        // [v12.18.6] 出包前自检：字符串池编码一旦写错，打包本身不会报错，
        // 用户要到点安装才看到「解析软件包时出现问题（33）packageInfo is null」。
        BinaryResPatcher.validate(axml.bytes)
        out["AndroidManifest.xml"] = axml.bytes

        val name = appName.trim().ifBlank { SHELL_APP_NAME }
        if (name != SHELL_APP_NAME) {
            val arsc = extractEntry(resApk, "resources.arsc")
            val patchedArsc = BinaryResPatcher.patch(arsc, mapOf(SHELL_APP_NAME to name))
            if (!patchedArsc.allHit) throw BuildException("壳 resources.arsc 结构不匹配（missed=${patchedArsc.missed}）")
            BinaryResPatcher.validate(patchedArsc.bytes)
            out["resources.arsc"] = patchedArsc.bytes
        }
        return out
    }

    /** 从壳 zip 字节里取单个条目 */
    private fun extractEntry(zipBytes: ByteArray, name: String): ByteArray {
        val tmp = File.createTempFile("entry", ".zip")
        tmp.writeBytes(zipBytes)
        try {
            ZipFile(tmp).use { zf ->
                val e = zf.getEntry(name) ?: throw BuildException("壳组件缺失：$name")
                return zf.getInputStream(e).readBytes()
            }
        } finally {
            tmp.delete()
        }
    }

    /**
     * [v12.2] 从内置的 DER 文件读取签名密钥对（固定密钥→覆盖安装兼容）。
     *
     * 旧实现用 KeyStore.getInstance("JKS") 读 signing.jks，沙箱 JVM 兼容所以验证通过，
     * 但真机 Android 没有 JKS provider，直接抛 KeyStoreException: JKS not found，
     * 导致 Web 模式「一键生成 APK」必然失败。
     * 即便改成 PKCS12，Android 各版本 provider 的别名/密码处理也有差异。
     * 这里改为把同一把密钥预先导出成 PKCS8 私钥 + X509 证书 DER，
     * 用纯 java.security 加载（Android 全版本支持），既绕开 provider 差异，
     * 又与原 JKS 同一密钥，保证覆盖安装签名一致。
     */
    private fun loadSigningConfig(ctx: Context): ApkSigner.SignerConfig {
        val keyBytes = readAsset(ctx, "$SHELL_ASSETS/signing-key.p8")
        val certBytes = readAsset(ctx, "$SHELL_ASSETS/signing-cert.der")
        val key: PrivateKey = KeyFactory.getInstance("RSA")
            .generatePrivate(PKCS8EncodedKeySpec(keyBytes))
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(java.io.ByteArrayInputStream(certBytes)) as X509Certificate
        return ApkSigner.SignerConfig.Builder("CERT", key, listOf(cert)).build()
    }

    /**
     * 构建：HTML → 已签名可安装 APK。
     * @param html 完整的单文件 HTML（<!DOCTYPE html> 开头）
     * @param outFile 输出 APK 路径
     */
    fun build(
        ctx: Context, html: String, outFile: File,
        /** [v12.17.1] 唯一包名；空/默认时保持壳原始包名 */
        packageName: String = "com.example.webapp",
        /** [v12.18.0] 应用名：下发到壳 arsc 的 app_name，安装后显示真实软件名 */
        appName: String = ""
    ): BuildResult {
        if (!html.trimStart().startsWith("<!DOCTYPE", ignoreCase = true) &&
            !html.trimStart().startsWith("<html", ignoreCase = true)) {
            throw BuildException("生成的内容不是完整 HTML（首字符不是 <!DOCTYPE 或 <html>）")
        }
        try {
            val resApk = readAsset(ctx, "$SHELL_ASSETS/shell-res.apk")
            val dex = readAsset(ctx, "$SHELL_ASSETS/classes.dex")
            // [v12.18.0] activity 用壳 dex 的真实全名（防 ClassNotFound 闪退）+ 应用名下发
            val patched = patchShellEntries(resApk, packageName, SHELL_MAIN_ACTIVITY, appName)
            val unsigned = assembleUnsigned(resApk, dex, html, patched)

            val workDir = File(ctx.cacheDir, "apkbuild").apply { mkdirs() }
            val inFile = File(workDir, "unsigned.apk")
            inFile.writeBytes(unsigned)

            outFile.parentFile?.mkdirs()
            val signerConfig = loadSigningConfig(ctx)
            ApkSigner.Builder(listOf(signerConfig))
                .setInputApk(inFile)
                .setOutputApk(outFile)
                .setMinSdkVersion(24)
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(true)
                .build()
                .sign()

            inFile.delete()
            return BuildResult(outFile, outFile.length())
        } catch (e: BuildException) {
            throw e
        } catch (e: Exception) {
            throw BuildException("打包失败：${e.javaClass.simpleName}: ${e.message}", e)
        }
    }

    /**
     * [v12.4] 端侧真编译路径：直接用编译产出的 dex 组装 APK（无 assets/index.html）。
     * 复用 shell-res.apk 里预编译的 AndroidManifest（声明 com.example.webapp.MainActivity）
     * 与 resources.arsc，因此要求 Java 源码 package=com.example.webapp、主类=MainActivity。
     * 这样完全绕开 aapt2（纯代码 UI 不需要资源编译）。
     */
    fun buildFromDex(
        ctx: Context, dex: ByteArray, outFile: File,
        /** [v12.17.1] 唯一包名（须与源码 package / dex 类名一致）；空或 18 字符外的用默认壳包名 */
        packageName: String = "com.example.webapp",
        /** [v12.18.0] 应用名：下发到壳 arsc 的 app_name */
        appName: String = ""
    ): BuildResult {
        try {
            val resApk = readAsset(ctx, "$SHELL_ASSETS/shell-res.apk")
            // [v12.18.0] Kotlin 路径：源码 package 已在编译前替换成新包名，dex 类名 =
            // <新包>.MainActivity，activity 全名按此给；应用名同时下发到 arsc。
            val patched = patchShellEntries(resApk, packageName, "$packageName.MainActivity", appName)
            val unsigned = assembleUnsigned(resApk, dex, null, patched)

            val workDir = File(ctx.cacheDir, "apkbuild").apply { mkdirs() }
            val inFile = File(workDir, "unsigned-java.apk")
            inFile.writeBytes(unsigned)

            outFile.parentFile?.mkdirs()
            val signerConfig = loadSigningConfig(ctx)
            ApkSigner.Builder(listOf(signerConfig))
                .setInputApk(inFile)
                .setOutputApk(outFile)
                .setMinSdkVersion(24)
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .setV3SigningEnabled(true)
                .build()
                .sign()
            inFile.delete()
            return BuildResult(outFile, outFile.length())
        } catch (e: Exception) {
            throw BuildException("打包失败：${e.javaClass.simpleName}: ${e.message}", e)
        }
    }
}
