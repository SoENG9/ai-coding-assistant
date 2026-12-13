#!/usr/bin/env bash
# 一键编译「AI编程助手」APK（arm64-v8a）
# 用法： ./build-apk.sh [debug|release]   （默认 release）
#
# 环境要求：
#   - 安装 JDK 17、Android SDK（compileSdk 36 / Build Tools 34.0.0 / NDK）
#   - 设置环境变量 ANDROID_HOME 或 ANDROID_SDK_ROOT，或在项目根目录
#     创建 local.properties 写入 sdk.dir=你的SDK路径
#   - Gradle 由 ./gradlew 自动下载，无需本机预装
set -euo pipefail

BUILD_TYPE="${1:-release}"
cd "$(dirname "$0")"

# ---- SDK 路径：优先环境变量，其次 local.properties ----
SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK_DIR" ] && [ -f local.properties ]; then
    SDK_DIR=$(sed -n 's/^sdk.dir=//p' local.properties | head -1)
fi
if [ -z "$SDK_DIR" ]; then
    echo "找不到 Android SDK：请设置 ANDROID_HOME，或在 local.properties 写 sdk.dir" >&2
    exit 1
fi
echo "sdk.dir=$SDK_DIR" > local.properties

GRADLEW="./gradlew"
[ -x "$GRADLEW" ] || chmod +x "$GRADLEW"

echo "==> 开始编译 $BUILD_TYPE APK ..."
"$GRADLEW" "assemble${BUILD_TYPE^}" --no-daemon

if [ "$BUILD_TYPE" = "release" ]; then
    APK="app/build/outputs/apk/release/app-release-unsigned.apk"
else
    APK="app/build/outputs/apk/debug/app-debug.apk"
fi
[ -f "$APK" ] || { echo "未找到产物：$APK" >&2; exit 1; }
echo "==> 编译完成：$APK"
ls -lh "$APK"

# release 产物为未签名 APK。出于安全，本仓库不携带任何签名密钥，
# 也不再用公开的 debug keystore 给 release 签名。请改用你自己的
# keystore 签名后再分发，例如：
#   apksigner sign --ks <你的keystore> --ks-key-alias <别名> --out <输出.apk> "$APK"
if [ "$BUILD_TYPE" = "release" ]; then
    echo "==> release 输出为未签名 APK，请用你自己的 keystore 签名（见本脚本注释）。"
fi
