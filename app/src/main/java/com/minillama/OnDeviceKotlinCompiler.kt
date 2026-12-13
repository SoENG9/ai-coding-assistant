package com.minillama

import android.content.Context
import dalvik.system.DexClassLoader
import java.io.File
import java.lang.reflect.Method

/**
 * [v12.13] 端侧 Kotlin 编译（测试版）：.kt → .class → dex，全程在手机。
 *
 * 工具链（与 v12.4 Java 端侧编译同思路，上游换成 kotlinc K2）：
 *   - kotlin-compiler-embeddable 2.1.0 + kotlin-stdlib + trove4j + coroutines + reflect
 *     在 PC 构建期用 D8 转成 6 个 dex，内置 assets/compiler/kotlinc/（共 ~51MB）；
 *   - kfascade.dex（4.8K）：编译门面，进程内调用 K2JVMCompiler.exec 完成
 *     .kt → .class，再 D8 把用户 class 与 kotlin-stdlib 合并 dex（stdlib 类必须
 *     进产物 APK，否则运行时 NoClassDefFoundError）。
 *   - 下游复用 OnDeviceApkBuilder.buildFromDex（shell-res.apk + apksig 签名）。
 *
 * 沙箱端到端已验证（同一份 kfascade dex + 同一参数路径）：
 *   kotlinc exit=OK → 1 class → merge stdlib.jar → classes.dex 2.26MB，魔数有效。
 *
 * ⚠️ 真机注意：
 *   - ART 禁止加载可写 dex → 所有 dex 解压后 setReadOnly()（同 v12.7 修复）；
 *   - DexClassLoader optimizedDirectory 必须真实存在（同 v12.7 修复）；
 *   - kotlinc 需要 1~2GB 内存，进程内跑在 App Java 堆上，Manifest 已开 largeHeap；
 *     编译前建议先退出模型释放内存。首次解压 51MB dex + dexopt 会比较慢。
 */
object OnDeviceKotlinCompiler {

    class CompileException(message: String, cause: Throwable? = null) : Exception(message, cause)

    data class CompileResult(val dexBytes: ByteArray, val log: String)

    /** assets/compiler/kotlinc/ 里的组件清单 */
    private val KOTLIN_DEXES = listOf(
        "classes.dex", "classes2.dex", "classes3.dex",
        "classes4.dex", "classes5.dex", "classes6.dex",
        // [v12.14.4] javax.xml.stream（StAX 标准 API，23K）：aalto XML 解析器的
        // 接口继承链需要（StreamReaderImpl implements stax2→javax.xml.stream.*），
        // Android 无此包，真机报 NCDFE: com.fasterxml.aalto.stax.StreamReaderImpl
        "staxapi.dex",
        // [v12.14.6] 资源 jar（78K，无 classes.dex 的纯资源包）：ART 的 DexPathList
        // 只对「非 .dex 后缀的 zip/jar 元素」保留文件路径做资源查找（Element.findResource
        // → ClassPathURLStreamHandler），纯 dex 元素一律无法getResource。
        // 本 jar 含原编译器 jar 的全部 META-INF：services/*（ServiceLoader 找
        // BuiltInsLoaderImpl 等 4 个服务实现）、*.kotlin_module、MANIFEST、compiler.version。
        // 修复 "No BuiltInsLoader implementation was found"（真机 v6 日志）。
        "kotlinc-res.jar"
    )

    /**
     * [v12.13.4] 组件版本戳：assets 更新（如 kfascade 改动）时必须强制重新解压。
     * 此前「文件存在且非空就跳过」，覆盖安装 App 后 filesDir 里旧组件永久残留，
     * 新版门面永远不会生效（真机 65945 日志缺 PROBE 行即此原因）。
     * 改动 assets 后必须同步递增 [COMPONENTS_VERSION]。
     */
    private const val COMPONENTS_VERSION = "v19"

    private fun ensureComponents(ctx: Context): File {
        val dir = File(ctx.filesDir, "compiler").apply { mkdirs() }
        val stamp = File(dir, "kotlinc.stamp")
        if (!stamp.exists() || stamp.readText().trim() != COMPONENTS_VERSION) {
            // 版本不符：清空旧组件全部重解压
            dir.listFiles()?.forEach { it.delete() }
            stamp.writeText(COMPONENTS_VERSION)
        }
        val assets = ctx.assets
        // android-stub.jar 在 compiler/ 根目录（与 Java 端侧编译共用），
        // 用户若从未走过 Java 编译也必须解压，否则 kotlinc 解析不了 java.* 类型
        // [v12.14.8] d8.dex / d8_2.dex：kotlinc exit=OK 后门面还要用 D8 把用户
        // .class 转 dex（真机日志报 NCDFE: D8Command）。与 Java 模式共用同一份
        // 资产（在 compiler/ 根目录，两个模式「存在即跳过」，无覆盖冲突）
        val names = KOTLIN_DEXES + listOf("kfascade.dex", "stdlib.jar", "annotations.jar",
            "android-stub.jar", "d8.dex", "d8_2.dex")
        for (n in names) {
            val f = File(dir, n)
            if (!f.exists() || f.length() == 0L) {
                // 资产里 dex 存成 .bin（aapt2 对 .dex 扩展名强制 STORED 不压缩，
                // 改 .bin 走 DEFLATE 省 ~18MB APK；本类自己解压，AssetManager 透明解压）
                // 注意 kfascade 在 compiler/ 根目录（与 Java 端侧编译组件同级），
                // kotlinc 六个 dex 在 compiler/kotlinc/ 子目录
                val assetPath = when {
                    n == "android-stub.jar" -> "compiler/$n"
                    n == "kfascade.dex" -> "compiler/kfascade.dex.bin"
                    n == "d8.dex" || n == "d8_2.dex" -> "compiler/$n"
                    n.endsWith(".dex") -> "compiler/kotlinc/$n.bin"
                    else -> "compiler/kotlinc/$n"
                }
                assets.open(assetPath).use { input ->
                    java.io.FileOutputStream(f).use { out -> input.copyTo(out) }
                }
            }
            // [v12.7 同款修复] Android 10+/14 ART 禁止加载可写 dex，必须只读。
            // [v12.14.7] 资源 jar（kotlinc-res.jar）同样会被 DexFile.openDexFileNative
            // 校验「Writable dex not allowed」，改为对全部解压组件一律 setReadOnly
            if (f.exists()) {
                f.setReadOnly()
            }
        }
        return dir
    }

    /**
     * [v12.13.5] 伪造 Kotlin home 目录：computeKotlinPaths 只有在 kotlin.home 属性与
     * -kotlin-home 参数都为空时才走 PathUtil 的「getResource(PathUtil.class)」定位，
     * 而 ART 的 dex 里没有 .class 资源，必然 IllegalStateException（真机 65961 日志）。
     * 传入真实存在的目录即可绕开；lib/ 里放真实 stdlib/annotations jar，
     * 让 computeKotlinPaths 的 isDirectory 检查与下游 getLibraryFromHome 全部通过。
     */
    private fun ensureKotlinHome(ctx: Context, compDir: File): File {
        val home = File(compDir, "kotlin-home")
        val lib = File(home, "lib")
        lib.mkdirs()
        File(compDir, "stdlib.jar").takeIf { it.isFile }?.let {
            val target = File(lib, "kotlin-stdlib.jar")
            if (!target.isFile || target.length() != it.length()) it.copyTo(target, overwrite = true)
        }
        File(compDir, "annotations.jar").takeIf { it.isFile }?.let {
            val target = File(lib, "kotlin-annotations-jvm.jar")
            if (!target.isFile || target.length() != it.length()) it.copyTo(target, overwrite = true)
        }
        // [v12.14.3] 扩展点注册目录：真机 65961 后续日志，KotlinCoreEnvironment$Companion
        // .registerApplicationExtensionPointsAndExtensionsFrom 调 PathUtil
        // .getResourcePathForClass 定位"编译器 jar"，dex 无 .class 资源必然
        // IllegalStateException。现在门面 dex 里的 PathUtil 桩返回
        // kotlin-home/plugin-root，这里把真实编译器 jar 里的
        // META-INF/extensions/compiler.xml（4.9K）落到该目录供其读取
        //（PluginDescriptorLoader.loadForCoreEnv 目录模式走纯文件 IO，ART 可用）。
        val extTarget = File(home, "plugin-root/META-INF/extensions/compiler.xml")
        if (!extTarget.isFile || extTarget.length() == 0L) {
            extTarget.parentFile?.mkdirs()
            try {
                ctx.assets.open("compiler/kotlinc/plugin-root/compiler.xml").use { input ->
                    java.io.FileOutputStream(extTarget).use { out -> input.copyTo(out) }
                }
            } catch (_: Exception) {
            }
        }
        return home
    }

    /**
     * 编译 Kotlin 源码成 dex（用户代码 + kotlin-stdlib 已合并）。
     * @param sources Map<文件名, 源码>，如 {"MainActivity.kt" -> "package com.example.webapp ..."}
     */
    fun compile(ctx: Context, sources: Map<String, String>): CompileResult {
        val compDir = ensureComponents(ctx)
        val work = File(ctx.cacheDir, "kotlin-build").apply { deleteRecursively(); mkdirs() }
        val srcDir = File(work, "src").apply { mkdirs() }
        val clsDir = File(work, "classes").apply { mkdirs() }
        val dexDir = File(work, "dex").apply { mkdirs() }
        // [v12.7 同款修复] optimizedDirectory 必须真实存在
        val dexOptDir = File(work, "dexout").apply { mkdirs() }
        check(dexOptDir.isDirectory) { "无法创建 dex 优化目录：${dexOptDir.absolutePath}" }

        sources.forEach { (name, code) ->
            // [v13.1] 支持 Java 源文件：K2JVMCompiler 原生混合编译 .java + .kt，
            // 门面 compileToDex 把 srcDir 作为位置参数交给编译器，.java 会被自动发现。
            // 旧实现把所有非 .kt 名强制补 .kt（MainActivity.java → MainActivity.java.kt），
            // 导致 Java 源码永远进不了编译器。现在 .java/.kt 原样保留，其它无后缀名才补 .kt。
            val fileName = when {
                name.endsWith(".kt") || name.endsWith(".java") -> name
                else -> "$name.kt"
            }
            File(srcDir, fileName).writeText(code)
        }

        // [v12.14.8] d8.dex/d8_2.dex 追加在最后：门面第二阶段（D8）直接同 loader 解析
        val dexPaths = (listOf("kfascade.dex") + KOTLIN_DEXES + listOf("d8.dex", "d8_2.dex"))
            .joinToString(File.pathSeparator) { File(compDir, it).absolutePath }

        val log = java.lang.StringBuilder()
        return try {
            val loader = DexClassLoader(
                dexPaths,
                dexOptDir.absolutePath,
                null,
                OnDeviceKotlinCompiler::class.java.classLoader
            )
            Thread.currentThread().contextClassLoader = loader

            val facade = loader.loadClass("com.example.ondev.KFascade")
            val method: Method = facade.getMethod(
                "compileToDex",
                String::class.java, String::class.java, String::class.java,
                String::class.java, String::class.java, String::class.java,
                java.lang.StringBuilder::class.java
            )
            // 编译 classpath：android API + kotlin 标准库 + 注解（均为 .class jar，kotlinc 直接读）
            val classpath = listOf(
                File(compDir, "android-stub.jar"),
                File(compDir, "stdlib.jar"),
                File(compDir, "annotations.jar")
            ).joinToString(":") { it.absolutePath }
            // 打进产物 APK 的 jar（运行期需要）：kotlin-stdlib
            val mergeJar = File(compDir, "stdlib.jar").absolutePath
            val kotlinHome = ensureKotlinHome(ctx, compDir)
            val result = method.invoke(
                null,
                srcDir.absolutePath, clsDir.absolutePath, dexDir.absolutePath,
                classpath, mergeJar, kotlinHome.absolutePath, log
            ) as? ByteArray
            if (result == null || result.isEmpty()) {
                throw CompileException(summarizeFailure(ctx, log.toString()))
            }
            CompileResult(result, log.toString())
        } catch (e: CompileException) {
            throw e
        } catch (e: Exception) {
            val cause = e.cause ?: e
            android.util.Log.e(TAG, "端侧 Kotlin 编译异常", cause)
            saveLog(ctx, log.toString() + "\n异常: " + cause.stackTraceToString().take(2000))
            throw CompileException("Kotlin 编译异常：${cause.javaClass.simpleName}: ${cause.message}", cause)
        } finally {
            Thread.currentThread().contextClassLoader = OnDeviceKotlinCompiler::class.java.classLoader
        }
    }

    /**
     * [v12.13.2] 失败日志三路输出：
     * ① toast 摘要——优先抽 kotlinc 的 "error:" 行（编译错误一眼可见）；
     * ② 完整日志落盘 getExternalFilesDir/kotlin-compile-log.txt（可直接查看/分享）；
     * ③ logcat。
     */
    private fun summarizeFailure(ctx: Context, full: String): String {
        saveLog(ctx, full)
        // [v12.25.2] PROBE 行是门面对 7 个可选 Java 类（java.beans / management /
        // javax.script 等）的 Class.forName 探测，缺失为非致命懒加载路径。旧版把带
        // "Exception" 字样的 PROBE 行当成错误行，3 条 PROBE 正好占满 take(3)，把真正的
        // kotlinc "error:" 挤出 toast，用户只看到「PROBE missing java.beans」被误导。
        // 现在显式排除 PROBE 行，并优先展示真正的 error: 行。
        val allLines = full.lines()
        val isProbe = { line: String -> line.contains("PROBE ", ignoreCase = true) }
        val errorLines = allLines.filter {
            !isProbe(it) && it.contains("error:", ignoreCase = true)
        }
        val exceptionLines = allLines.filter {
            !isProbe(it) && it.contains("exception", ignoreCase = true)
        }
        android.util.Log.e(TAG, "Kotlin 编译失败完整日志:\n$full")
        val key = when {
            errorLines.isNotEmpty() -> errorLines.take(4).joinToString("\n")
            exceptionLines.isNotEmpty() -> exceptionLines.take(4).joinToString("\n")
            else -> allLines.filter { !isProbe(it) }.joinToString("\n").takeLast(300)
        }
        return "Kotlin 编译失败：$key\n（完整日志已存 kotlin-compile-log.txt）"
    }

    private fun saveLog(ctx: Context, content: String) {
        try {
            File(ctx.getExternalFilesDir(null), "kotlin-compile-log.txt").writeText(content)
        } catch (_: Exception) {
        }
    }

    private const val TAG = "OnDeviceKotlinCompiler"
}
