# AI编程助手

一款运行在 Android 手机上的本地 / 云端双引擎 AI 编程助手。本地基于 llama.cpp 运行 GGUF 模型，支持通过 Termux 在端侧把生成的代码编译为完整 Android 工程并打包 APK；同时可切换云端大模型（通义千问等）走 API 推理。

## 主要功能

- **双引擎推理**：本地 GGUF 模型（llama.cpp + Adreno GPU 加速）/ 云端大模型 API，可随时切换

- **端侧编译**：Kotlin / Web / Java 代码经 Termux 构建为完整 Android 工程并打包 APK

- **多对话管理**：历史会话保存、查看、新建、删除

- **代码辅助**：流式生成、Think 分离、代码自动应用、Web 预览

- **模型管理**：SAF 文件夹授权扫描、GPU 加速层数可调、云端 Key 安全存储

## 目录结构

```
app/          Android 应用主模块（Kotlin + Jetpack Compose）
lib/          推理引擎封装与 JNI 桥接
llama.cpp/    本地推理引擎源码（MIT，内置）
gradle/       Gradle 配置
```

## 编译

环境要求：JDK 17、Android SDK（compileSdk 36 / Build Tools 34.0.0 / NDK）、Gradle 8.13。
推荐模型：Qwen2.5-Coder-0.5B / 1.5B 的 Q4_K_M GGUF（从 ModelScope 或 Hugging Face 自行下载）。

1. 在项目根目录创建 `local.properties`，写入 `sdk.dir=<你的 Android SDK 路径>`

2. Android Studio 打开项目根目录，等待 Gradle Sync

3. 命令行：`./gradlew assembleRelease`

模型权重（.gguf）不包含在本仓库中，需自行下载后通过 App 内「设置 → 本地模型库」授权文件夹并扫描加载。

## 开源协议

- 本软件本体代码：**GPL-3.0**（见 [LICENSE](LICENSE)，copyleft，修改版对外分发须同源开放）

- llama.cpp：**MIT**（见 [llama.cpp/LICENSE](llama.cpp/LICENSE)）

- Qwen 模型：**Apache 2.0**（Qwen2.5-Coder-3B 除外，见 [NOTICE](NOTICE)）

完整第三方声明见 [NOTICE](NOTICE)。