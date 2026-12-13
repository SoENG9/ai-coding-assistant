# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# ===== 混淆加密策略（开源版 com.minillama 包名，2026-12-13） =====
# release/debug 均开启 isMinifyEnabled + isShrinkResources（见 build.gradle.kts）。
# 注意：旧规则的 com.arm.aichat 包名早已失效（现为 com.minillama），已修正，
# 使 keep 规则真正作用于当前代码；Kotlin/Compose/Keystore 逻辑照常混淆重命名。

# JNI Native 桥：lib/src/main/cpp 通过 JNI 按名字反射调用的方法必须保留，否则混淆后找不到。
# 只按成员名保留 native 方法，类名照常混淆，避免整包不混淆。
-keepclasseswithmembernames class * {
    native <methods>;
}

# 保留行号用于崩溃溯源（SourceFile 会被 -renamesourcefileattribute 隐藏，不泄露路径）
-keepattributes SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile

# 注解 / 签名 / 异常属性：Compose 与 Kotlin 协程反射所需；加解密类照常混淆重命名
-keepattributes Exceptions, InnerClasses, Signature, *Annotation*,
    RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations
-dontwarn kotlinx.coroutines.**

# [v11.9] 端侧一键出包：apksig 纯 Java 签名库必须完整保留（R8 混淆类名安全，
# 但显式 keep 可防止未来 AGP 升级后误删；签名靠标准 java.security API，无反射依赖）
-keep class com.android.apksig.** { *; }
-dontwarn com.android.apksig.**

-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
