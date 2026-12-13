package com.minillama

/**
 * [v13.1] Java 源码端侧打包契约快检与机械修复（纯函数，可单测）。
 *
 * 端侧 shell-res.apk 里的 AndroidManifest 写死主类 = <包名>.MainActivity，
 * 所以 Java 源码必须满足：package = com.example.webapp、class MainActivity、
 * 不用 R 资源（端侧无资源编译，activity_main.xml 只能作为「已描述」的 UI 参考，
 * 因为端侧绕开 aapt2，无法 inflate 布局）。
 *
 * 关于 activity_main.xml：真正的 javac+aapt2 链才能 inflate XML 布局；端侧走的是
 * 「纯代码 UI」壳（无 aapt2）。因此 Java 打包时若代码里出现 setContentView(R.layout.*)，
 * 会给出明确提示让用户用纯代码 UI 重写，而不是打出一个安装即闪退的包。
 */
object JavaSourceGuard {

    class JavaContractException(message: String) : Exception(message)

    /** 去掉外层代码围栏 ```java ... ``` */
    fun stripFence(code: String): String {
        var s = code.trim()
        if (s.startsWith("```")) {
            s = s.replaceFirst(Regex("^```[a-zA-Z]*\\s*\\n?"), "")
                .replaceFirst(Regex("\\n?```\\s*$"), "")
        }
        return s.trim()
    }

    /**
     * 任意 package 行归一化为 com.example.webapp；缺失则补在首行。
     * Java 语法要求 package 语句以分号结尾（Kotlin 不要），这里统一补 `;`。
     */
    fun normalizePackage(src: String): String {
        val pkgLine = "package com.example.webapp;"
        val hasPackage = Regex("""(?m)^\s*package\s+[\w.]+""").containsMatchIn(src)
        return if (hasPackage) {
            src.replace(Regex("""(?m)^\s*package\s+[\w.]+[^\n]*$"""), pkgLine)
        } else {
            "$pkgLine\n\n" + src.trimStart()
        }
    }

    /**
     * 契约快检 + 必要机械修复，返回可直接交给 K2 混合编译的 Java 源码。
     * @throws JavaContractException 主类缺失 / 引用了 R 资源
     */
    fun prepare(raw: String): String {
        var src = stripFence(raw)
        if (src.isBlank()) throw JavaContractException("Java 源码为空")
        if (!Regex("""\bclass\s+MainActivity\b""").containsMatchIn(src)) {
            throw JavaContractException("Java 代码缺少主入口 class MainActivity，无法端侧编译")
        }
        if (Regex("""\bR\.(id|layout|string|drawable|menu)\b""").containsMatchIn(src)) {
            throw JavaContractException(
                "代码引用了 R 资源（端侧无 aapt2 资源表，R.layout/activity_main.xml 无法 inflate）。" +
                    "请改用纯代码创建 UI（new TextView(this)/setContentView(view)）后重新打包"
            )
        }
        src = normalizePackage(src)
        return src
    }
}
