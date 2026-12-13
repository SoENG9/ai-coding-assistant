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

-keep class com.arm.aichat.* { *; }
-keep class com.arm.aichat.gguf.* { *; }

# [v11.9] 端侧一键出包：apksig 纯 Java 签名库必须完整保留（R8 混淆类名安全，
# 但显式 keep 可防止未来 AGP 升级后误删；签名靠标准 java.security API，无反射依赖）
-keep class com.android.apksig.** { *; }
-dontwarn com.android.apksig.**

-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
