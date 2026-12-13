# 更新日志

本文件记录 AI编程助手 的版本变更。当前版本 15.0.35（versionCode 255）。

## 15.0.35 — 开源发布优化版

面向开源发布做的一次工程整理，不改变应用功能：

- **协议统一**：明确采用 GPL-3.0；补齐仓库根目录 `LICENSE`（GPL-3.0）与 `NOTICE`（第三方声明），README 协议口径与之对齐。
- **包名规范化**：由占位包名 `com.example.llama` 改为 `com.minillama.aichat`（namespace 为 `com.minillama`）。
- **产品名称**：界面与应用名统一为「AI编程助手」，去掉「本地」前缀。
- **构建脚本去本机化**：`build-apk.sh` 不再写死本机 SDK / Gradle 路径，改为读取 `ANDROID_HOME` / `ANDROID_SDK_ROOT` 或 `local.properties`；`lib/build.gradle.kts` 的 OpenCL 路径按当前平台与 SDK 位置自动推导（可用 `opencl.includeDir` / `opencl.library` 覆盖）；release 不再用公开 debug keystore 签名，由使用者自行签名。
- **安全加固**：关闭 `usesCleartextTraffic` 明文流量；云端 API Key 继续由 Android Keystore（AES-256/GCM）加密存储，仓库不含任何密钥与模型权重。
- **文档精简**：新增精简版 `README.md`；原 3215 行历史记录归档为 `README-历史版本记录.md`。
- **API Key 只存本机**：备份规则 `backup_rules.xml` / `data_extraction_rules.xml` 显式排除 `token_vault.xml` 与 `token_exhausted.xml`，密钥密文不进云备份、不随设备迁移离开手机。
- **混淆加密强化**：修正 proguard 中已失效的旧包名 `com.arm.aichat`（现 `com.minillama`）；release/debug 保持 R8 全量混淆与资源压缩，保留 native 桥接方法与崩溃行号，隐藏源码文件名。README 新增「隐私与安全」小节说明。

## 历史版本

15.0.35 之前的迭代记录见 `README-历史版本记录.md`。其中主要节点：

- v15.0.x — 空状态极简化、API Key 硬件级加密、生成速度显示
- v14.5.0 — Termux 联动编译（RUN_COMMAND）
- v13.x — Perplexity 形态改版、联网搜索、贴码打包 Java 源码
- v12.x — 端侧一键出包、多模式编程内核
- v2.x — 接入 OpenCL Adreno GPU 加速（llama.cpp gpu11 方案）
