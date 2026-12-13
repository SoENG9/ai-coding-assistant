# AI 编程助手（MiniLlama 衍生版）

一个**纯本地运行 + 可选联网搜索 + 可选云端大模型**的 AI 编程助手：用自然语言描述需求，本地 Coder 模型（或云端模型）生成代码，可以直接复制或保存成源码文件，并在端侧真编译打包成 APK。带自动联网搜索编程资料（必应国内版 + StackOverflow），全程不上传你的对话内容，只把搜索到的公开资料喂给本地模型。

> **v13.1.0（当前）**：
> - **Perplexity 形态**：底部四 tab（搜索 / 发现 / 资料库 / 我的）、居中提问页、Answer Card 带引用来源 ¹²³、会话线程本地持久化（ThreadStore）、暗黑橙蓝配色；三模式 / 排错 / 审查 / 贴码打包等编程内核完整保留。
> - **端侧打包增强**：贴码打包新增 **Java 源码** 选项——复用 K2 编译器（`kotlinc` 原生混合编译 `.java` + `.kt`，**零新增 jar/资产**），classpath 链接 `android-stub.jar`（等价 android.jar），再经 D8 → apksig 签名出包；HTML 套壳打包输入自动规范化（剥离围栏/解释文字，提取完整 HTML）。
> - 注意：端侧无 aapt2，Java/HTML 均需**纯代码 UI**（不可引用 `R.layout`），否则打包前会明确提示。
> - v13.0.0 为 Perplexity 形态首版。127 项单测全绿，release 签名通过。
>

> **v2.2 更新（GPU 探测修复）**：修复 v2.0/v2.1 里 GPU 始终未激活的 bug——原探测只检查第一个 OpenCL platform，而很多设备的 GPU 不在第一个，导致误判「无 GPU」而回退 CPU。现在遍历全部 platform 枚举 GPU 设备，并补齐 `clGetPlatformInfo` 预检防崩溃。同时后端状态栏会显示**具体失败原因**（如「CPU（无 GPU 设备）」「CPU（libOpenCL.so 加载失败）」），一眼定位问题。
>
> **v2.1 更新**：模型信息栏现在直接显示「后端：GPU (OpenCL) / CPU」和「量化：Q4_K_M (fileType=15)」等中文信息，不用再连电脑看日志就能确认 GPU 是否生效、模型量化类型是什么。
>
> **v2.0 更新（gpu11）**：接入 Operit gpu11 方案——OpenCL Adreno GPU 加速，把模型全部层 + KV cache 卸载到 GPU。同时保留纯 CPU fallback。构建层还加了 `-O3` 强制优化（debug 构建也全速）。
>
> **v1.1.1 更新**：每条回复实时显示生成速度（`生成中… N tokens · X token/s`），生成结束显示 `已完成 · 共 N tokens · 平均 X token/s`，主动取消显示 `已取消`。速度只统计纯生成阶段，与 llama.cpp 官方 `tg` 口径一致。

## 一、成品

| 文件 | 体积 | 说明 |
| --- | --- | --- |
| `AI编程助手-v2.0-GPU11-arm64-release.apk` | 7.2MB | 发布版，已签名，推荐安装（含 OpenCL GPU 后端） |
| `AI编程助手-v2.0-GPU11-arm64-debug.apk` | 9.4MB | 调试版，已签名 |

- 架构：仅 arm64-v8a（现代安卓手机，需 Adreno GPU 才加速）
- 包名：`com.minillama.aichat`，minSdk 33 / targetSdk 36
- GPU 版 SHA-256：`ddc4b0971af2d4df247db0f94059632c3949663cbb589c45e1f0ecf337de23d1`

### GPU 加速说明与验证

- **工作原理**：启动时默认保持 CPU 安全基线；加载模型时保守探测 `libOpenCL.so` 能否枚举到 Adreno GPU（带 SIGSEGV/SIGBUS 信号防护，驱动崩溃会自动回退 CPU，不会闪退）。探测到 GPU 后设 `n_gpu_layers=-1`（全部层）+ `offload_kqv=1`（KV 卸载），并强制关闭 flash_attn（OpenCL 下会崩）。
- **如何确认 GPU 真的生效**：加载模型后，看顶部模型信息栏的「后端：」一行——显示 `GPU (OpenCL)` 即 GPU 生效，显示 `CPU` 即回退。同一栏的「量化：」会把 fileType 数值翻译成中文量化名（如 `Q4_K_M (fileType=15)`、`Q4_0 (fileType=2)`）。深度排查仍可用 `adb logcat | grep gpu11`：出现 `[gpu11] OpenCL backend ACTIVATED` = GPU 生效；出现 `no GPU detected` 或 `probe CRASH` = 回退 CPU。
- **强制回退纯 CPU**：在手机 `Download/` 目录放一个空文件 `minillama_cpu_only`，重启 App 即走纯 CPU。
- **兼容性**：理论上支持 Adreno GPU（骁龙），实测加速效果因机型/驱动而异；沙箱无法真机验证，需你在手机上确认。若某机型 GPU 路径异常，用上面的空文件回退即可。

## 二、模型下载（必须，App 本身不含模型）

推荐 **Qwen2.5-Coder-0.5B Q4_K_M（469MB）**，手机流畅，代码能力够用于日常小任务：

```
https://www.modelscope.cn/models/Qwen/Qwen2.5-Coder-0.5B-Instruct-GGUF/resolve/master/qwen2.5-coder-0.5b-instruct-q4_k_m.gguf
```

如果手机内存 4GB+ 且想要更好的代码质量，用 **1.5B（1.07GB）**：

```
https://www.modelscope.cn/models/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/master/qwen2.5-coder-1.5b-instruct-q4_k_m.gguf
```

（备用源：把 `www.modelscope.cn/models/.../resolve/master/` 换成 `hf-mirror.com/.../resolve/main/`，文件名相同。）

**更大的模型（旗舰机 8GB+ 内存才建议）**：

- Qwen2.5-Coder-3B Q4_K_M（约 2.1GB）：`https://www.modelscope.cn/models/Qwen/Qwen2.5-Coder-3B-Instruct-GGUF/resolve/master/qwen2.5-coder-3b-instruct-q4_k_m.gguf`
- Qwen3-4B Q4_K_M（约 2.5GB，通用非代码专用）：`https://www.modelscope.cn/models/Qwen/Qwen3-4B-GGUF/resolve/master/Qwen3-4B-Q4_K_M.gguf`
- 4B 在手机上约 2~5 token/s，比 0.5B 慢 5~8 倍；4GB 内存机型大概率加载失败，务必先试 0.5B。

## 三、使用步骤

1. 安装 APK，用上面的链接下载 Coder 模型的 `.gguf` 文件到手机。
2. 打开 App → 点右下角发送按钮 → 选择该 `.gguf`（首次会解析并复制到 App 私有目录，稍等）。
3. 加载完成后在输入框用自然语言写需求，例如：
   - "用 Kotlin 写一个带倒计时的按钮"
   - "Python 读取 CSV 并画折线图"
   - "Android 的 RecyclerView 报错 `IllegalStateException` 怎么解决？" ← 这类问题会自动联网搜资料
4. **顶部「搜索」开关**：开=自动判断（含"报错/文档/最新/怎么用"等词时联网搜必应和 StackOverflow，把结果作为参考喂给模型）；关=纯本地离线。
5. 生成的代码在回复中以 ```围栏块呈现。点输入框左侧的**保存按钮**（灰蓝色文件夹图标）→ 选代码块 → 用系统文件选择器保存到想要的位置；也可一键复制全部代码。
6. 「清空对话」重置聊天（模型不用重新加载）。

## 四、功能与实现要点

- 本地推理：复用 llama.cpp JNI 栈（arm64-v8a，NDK 26.3），模型数据不出手机。
- 编程助手人设：模型加载后注入 system prompt，要求中文回答、代码放围栏块、标注建议文件名。
- 自动搜索：`SearchHelper.kt`，关键词判断 + 手动开关；必应国内版（`cn.bing.com`）抓结果、StackOverflow API（`api.stackexchange.com`）取问答；两个源在国内网络均可直连（已实测）。
- 源码落盘：`CodeBlockParser.kt` 解析围栏块、推断语言与扩展名；SAF `CreateDocument` 保存到用户指定位置。
- 全中文界面：strings.xml 与布局均已中文化。

## 五、一键重编

改完代码后，在工程目录执行：

```bash
cd /workspace/MiniLlama
./build-apk.sh release     # 或 ./build-apk.sh debug
```

脚本会设置 SDK 路径 → 调用本机 Gradle → 编译 JNI + llama.cpp → 打包 → 对 release 签名 → 输出到 `/workspace`。首次全量约 5 分钟，之后增量很快。

## 六、构建环境（本机已就绪）

Android SDK `/opt/android-sdk`（platform 34/36）、NDK 26.3、CMake 3.22.1、Gradle 8.13、JDK 17。
隔离 Gradle home `/root/.gradle-build` 规避全局 init.gradle 与工程仓库策略冲突。

## 七、已知边界

- 0.5B 模型代码能力有限，适合小工具/学习/片段；复杂工程建议换 1.5B 或直接找我在电脑端编译。
- 手机本地无法直接编译 APK（缺完整 Android 编译工具链）；**要把生成的源码变成 APK，把源码发给我，我在电脑端用 Gradle 编译签名后给你安装包**。
- 搜索结果仅作参考，模型可能不完全采纳；联网会消耗流量（搜索本身很轻量）。
- 上下文窗口 8192 tokens，超长对话会自动做上下文裁剪。

## 八、v2.2-GPU11 更新（GPU 后端识别修复）

这次修的是"明明有 Adreno GPU，界面却显示 CPU"的问题，以及反过来"显示 GPU 实际跑 CPU"的误报。

- **遍历全部 OpenCL platform**：旧逻辑只取 `platform[0]`，部分设备第一个 platform 不是 GPU，直接误判为无 GPU。现在逐个 platform 枚举 `CL_DEVICE_TYPE_GPU`。
- **按 App 的 lib 目录加载后端**：`init()` 用 `ggml_backend_load_all_from_path(nativeLibDir)`，而激活逻辑之前调用不带路径的 `ggml_backend_load_all()`，在 Android 上默认搜索路径拿不到 `libggml-opencl.so`，后端根本没注册。现在直接按绝对路径 `ggml_backend_load("<libdir>/libggml-opencl.so")` 加载。
- **注册后二次校验设备**：加载成功不等于能用，会再统计一次已注册的 GPU 类型设备；为 0 就如实回退并显示原因，不再假报 GPU。
- **界面直接显示设备名**：模型信息栏的"后端"一栏现在形如 `GPU (OpenCL) · Adreno (TM) 740` 或 `CPU（无 GPU 设备）`，失败原因一眼可见，不用抓 logcat。

排查用的日志：`adb logcat | grep gpu11`，会打印每个 platform 的名称、GPU 设备数、最终激活结论。

强制纯 CPU 的回退通道不变：在 `/sdcard/Download/` 建一个空文件 `minillama_cpu_only`，重启 App 即走 CPU。

## 九、v2.3-GPU11 更新（OpenCL 库加载失败排查）

v2.2 在真机上显示 `CPU（libOpenCL.so 加载失败）`，说明探测跑到了但拿不到 OpenCL 库。本版做三件事：

- **逐路径尝试加载**：按 `libOpenCL.so`（系统 ICD loader）、`/vendor/lib64/`、`/system/lib64/`、`/system/vendor/lib64/`、`/odm/lib64/`、`/vendor/lib64/hw/` 顺序 dlopen，任一成功即用。部分 ROM 只认绝对路径。
- **失败原因直接上屏**：状态栏会显示 linker 的原始错误（截断到 120 字符），例如 `not found`、`not accessible for the namespace`、`cannot locate symbol ...`。这三种原因对应完全不同的修法，不用再猜。
- **targetSdk 36 → 34**：与在真机上验证过 GPU 的 Operit 包保持一致，排除高 targetSdk 带来的行为差异。

日志仍为 `adb logcat | grep gpu11`，会逐条打印候选路径的成败。

## 十、v2.4-GPU11 更新（绕过 namespace 限制）

v2.3 的真机回报定位到根因：`/vendor/lib64/libOpenCL.so` 存在，但报 `not accessible for the namespace "classloader-namespace"`——这个 ROM 没把 `libOpenCL.so` 写进 `public.libraries.txt`，普通 App 按路径 `dlopen` 会被 linker 挡住。降 targetSdk 无效（该限制自 API 24 起与 targetSdk 无关）。

本版改动：

- **FD 通道加载**：路径被拒时改用 `open()` + `android_dlopen_ext(..., ANDROID_DLEXT_USE_LIBRARY_FD)`，绕过路径可见性检查（SELinux 仍可能拦）。
- **`RTLD_GLOBAL` 预加载**：让 `libOpenCL.so` 的 soname 先登记到全局，这样随后加载 `libggml-opencl.so` 时其 `DT_NEEDED libOpenCL.so` 能命中已加载的这份，不会再去撞 namespace。
- **白名单自检**：读取 `/system/etc/public.libraries.txt`、`/vendor/etc/public.libraries.txt` 判断 `libOpenCL` 是否被公开，据此区分"ROM 未公开"还是"已公开但被 SELinux 拦"，直接写进界面状态。

## 十一、v2.5 更新（CPU 路径提速）

OpenCL 在该机上被 SELinux 拦死，先把手上的 CPU 路径榨干。三处改动：

- **`-march=armv8.2-a+dotprod+fp16+fp16fml`**：之前只按默认 `armv8-a` 编译，量化矩阵乘走标量路径。开了 dotprod 后 `libggml-cpu.so` 里出现 923 条 `sdot` 指令，这是 Q4_0/Q8_0 解码的主力。不加 i8mm（需 ARMv8.6，老机会 SIGILL）。
- **线程上限 4 → 6**：`n_threads = clamp(核数-2, 2, 6)`，8 核机从 4 线程提到 6。
- **CPU 下 flash-attn 交回 AUTO**：原来无条件 DISABLED（为 OpenCL 兼容），纯 CPU 时关掉 FA 会拖慢 prefill。现在只有 GPU 激活时才强制关。

预计解码速度提升 20%~40%，具体看 SoC 是否吃 dotprod。

## 十二、v2.6 更新（标准 NDK 接口诊断版）

按标准 NDK 做法做两处诊断修正：

- **按名字 `dlopen("libOpenCL.so")` 改用 `RTLD_LAZY`**：`RTLD_NOW` 会强制立即解析所有符号，某些 vendor ICD 会因间接依赖未就绪而失败；`RTLD_LAZY` 是系统加载库时更宽松的标准方式。失败时不再丢弃 `dlerror()`，精确原文带进界面。
- **白名单原文上屏**：读取 `/system/etc/public.libraries.txt`、`/vendor/etc/public.libraries.txt`、`/odm/etc/public.libraries.txt`，把匹配 `OpenCL` 的整行原文显示出来（而不是简单的"已公开/未公开"）。这样能看出 ROM 到底写的是 `libOpenCL.so` 还是别的变体名，或是行尾/注释问题。

注意：EGL/GLES 那套链接（`target_link_libraries(... EGL GLESv2)`）对 llama.cpp 不适用——llama.cpp 没有 GLES 推理后端，它只认 OpenCL 或 Vulkan。所以本版只收敛到 OpenCL 标准加载路径。

## 十三、v2.7 更新（uses-native-library 声明）

v2.6 的诊断结果：`libOpenCL.so` 确实在白名单里，但按名字 dlopen 仍报 `not found`；按绝对路径报 `not accessible for classloader-namespace`。这是 Android 12+ 的典型行为——**vendor 公共库即使写进 public.libraries.txt，App 还必须在 manifest 里用 `<uses-native-library>` 显式声明，才会被纳入 classloader-namespace 的搜索路径**。

本版：

- AndroidManifest.xml 的 `<application>` 里加 4 条 `<uses-native-library android:name="…" android:required="false" />`：`libOpenCL.so`、`libOpenCL-qti.so`、`libOpenCL_qti.so`、`libOpenCL-pixel.so`。`required=false` 保证设备没有这些库也能安装。
- C++ 探测的按名加载候选同步扩为这 4 个名字，先用 `RTLD_LAZY` 再退 `RTLD_NOW`，精确错误继续上屏。

已用 `aapt dump xmltree` 确认 4 条声明确实写进了 APK 的二进制 manifest。

## 十四、v2.7 验证通过：GPU (OpenCL) 成功激活 ✅

真机实测（2026-11-28，Qwen2.5-Coder-1.5B.gguf，Q4_0）：

```
后端：GPU (OpenCL) · GPUOpenCL · 量化：Q4_0 (fileType=2)
```

**最终有效的组合（缺一不可）**：

1. `AndroidManifest.xml` 里 `<uses-native-library android:name="libOpenCL.so" android:required="false" />`（+ 常见变体名）。
   —— 这是关键。Android 12+ 下，vendor 的 `libOpenCL.so` 即使已列进 `/vendor/etc/public.libraries.txt`，App 仍必须显式声明，linker 才会把它纳入 classloader-namespace 的搜索路径，否则按名字 `dlopen("libOpenCL.so")` 会报 `not found`。
2. C++ 侧按**名字** `dlopen`（不是绝对路径），用 `RTLD_LAZY`。
3. 探测成功后 `ggml_backend_load(<libdir>/libggml-opencl.so)`，并以 `n_gpu_layers = -1` 全量卸载 + `offload_kqv = true`。
4. `flash_attn_type = DISABLED`（OpenCL 缺 kernel，llama.cpp #21501）。

**排查路径回顾**（供以后同类问题参考）：

| 版本 | 现象 | 定位 |
|---|---|---|
| v2.1 | 界面显示 CPU | 探测只看 platform[0]，且按名加载失败被吞 |
| v2.2 | `libOpenCL.so 加载失败` | 探测跑到了，dlopen 拿不到库 |
| v2.3 | `not found` / `not accessible for namespace` | 路径被 namespace 拒，降 targetSdk 无效 |
| v2.4 | FD 通道也被拒 | ROM 白名单有但 SELinux 仍拦（误判，实为缺 manifest 声明） |
| v2.6 | 白名单有 `libOpenCL.so` 但按名仍 `not found` | 确诊缺 `<uses-native-library>` |
| v2.7 | `GPU (OpenCL)` ✅ | 声明后 linker 放行 |

注：v2.5 的 CPU 优化（dotprod 指令 + 6 线程 + CPU 下 FA=AUTO）仍保留在代码里，GPU 模式下不冲突。Vulkan 后端已临时关闭，OpenCL 既已可用，无需再推。

## 十五、v2.8 更新（修复小模型重复循环）

GPU 通了之后实测速度 15.8 token/s（1039 tokens），比 CPU 快一倍多。但输出出现小模型典型的"卡带"：同一组 `androidx.core.graphics.drawable.shapes` 的 import 反复吐十几遍。根因是采样参数——温度 0.3 过低且完全没设重复惩罚。

本版改动：

- 温度 `0.3 → 0.8`（`DEFAULT_SAMPLER_TEMP`）
- 新增 `penalty_repeat = 1.15`、`penalty_last_n = 64`（对最近 64 个 token 施加重复惩罚）
- 新增 `top_p = 0.9`、`top_k = 40`（截断低概率尾部，减少胡乱重复）
- 每轮生成前调用 `common_sampler_reset()`，避免上一轮的历史 token 累积进惩罚窗口

这些参数在 `new_sampler()` 里集中设置，重编即可生效。

## 十六、v2.9 更新（信息栏精简）

真机反馈：GPU 已激活、14.4 token/s、代码不再重复循环（v2.8 修复生效）。但顶部模型信息栏被一大坨原始元数据淹没——`metadata.toString().take(300)` 把 GGUF 结构体的括号套括号内容直接上屏，又长又被截断，还把对话区挤下去。

本版改动：

- 信息栏只保留三行：`已加载模型：<文件名>` / `后端：<后端> · 量化：<量化名>` / `架构：<名称> · 参数：<规模>`。
- 去掉量化名里的 `(fileType=N)` 调试后缀，只显示中文量化名。

GPU/采样逻辑未动，v2.7~v2.8 的验证结果继续有效。

## 十七、v2.10 更新（修复锁屏自动取消）

真机反馈：息屏/锁屏后生成立刻变成「已取消」，点「继续」才能接着生成。根因是 `MainActivity.onStop()` 里有一句 `generationJob?.cancel()`——息屏会触发 onStop，把生成协程掐断。

本版改动：

- **删掉 `onStop()` 的取消**：生成协程绑定 `lifecycleScope`，只在 Activity 真正销毁（onDestroy）时结束。息屏、切后台、锁屏都不再中断生成，回到前台能看到已经生成的内容。
- **加 WakeLock**：生成开始时获取 `PARTIAL_WAKE_LOCK`（应用级、非引用计数、10 分钟超时兜底），锁屏后 CPU 不进休眠，推理不会被系统冻住；生成结束在 finally 里释放，onDestroy 也兜底释放。Manifest 加 `android.permission.WAKE_LOCK`。
- 主动停止仍走「清空对话」按钮（那里保留 `generationJob?.cancel()`）。

注：截图里的蓝色「继续」是输入法键盘的回车键，不是 App 的按钮，与本次修复无关。

## 十八、v3.0 更新（投机解码 Speculative Decoding）

真机为小米13 / 骁龙8 Gen2 / Adreno 740（A7x）。按需求引入投机解码，用 0.5B 草稿模型为 1.5B 主模型起草，目标是提升持续生成速度。经评估，用户原列的 5 项里只有投机解码作用于逐 token 生成阶段；KV 量化+FA 在 A7x 上 kernel 会被跳过且有崩溃先例（llama.cpp #21501），n_ubatch 只影响 prefill，n_ctx 当前已是 8192——故本版只落地投机解码。

### 实现要点

- 新增 JNI `loadDraftModel(path)`：加载草稿模型，与主模型同样卸载到 GPU；加载前做词表校验（类型、大小差≤8、逐 token 文本、BOS/EOS），不兼容自动回退单模型，绝不崩。
- 草稿模型用贪心采样（temp=0）连吐 `SPEC_N_DRAFT=3` 个候选；主模型把 3 个 token 作为一个 batch 解码，用 `llama_get_logits_ith` 手动 argmax 逐个贪心比对。
- 第一个不匹配处用主模型的贪心 token 纠正，回退两侧 KV 到接受位置，重新 decode 真正输出的 token，保证两 context 与 `current_position` 严格对齐；target sampler 同步 accept 维持重复惩罚窗口。
- 一次 `generateNextToken()` 现在返回多个 token 拼接的文本；Kotlin 层零改动（Flow 语义不变）。
- 任何一步失败自动 `g_spec_enabled=false` 回退单 token 路径，App 始终可用。

### 如何使用（配置两个模型路径）

1. 先按正常流程选主模型（如 Qwen2.5-Coder-1.5B.gguf）并加载。
2. 点模型信息栏下方的「投机解码：关」按钮，选择草稿模型 `Qwen2.5-Coder-0.5B.gguf`。
3. App 会把草稿模型复制为 app 私有目录的 `draft_model.gguf`，并自动用主+草稿重新加载。按钮变成「投机解码：开」即生效。
4. 想关闭：卸载 App 数据里的 `draft_model.gguf`，或重新选主模型时不选草稿。

说明：贪心验证下输出确定性提高，但草稿模型只负责提候选、不决定最终分布，最终 token 仍由主模型贪心 argmax 决定——这与 v2.8 的 0.8 温度随机采样不同。若发现输出变得过于死板/重复，说明贪心验证的副作用，可回退 v2.10。

日志：`adb logcat | grep -E "gpu11|spec"`，会打印草稿加载、词表校验、投机接受情况。

### 预期收益

草稿 0.5B 约为目标 1.5B 的 3 倍速，接受率若 ~70%，理论提速有限（估 14 → 16~18 token/s）。投机解码是小模型加速的常规手段，但移动端收益不如桌面端显著。

## 十九、v3.1 更新（关掉投机解码 + 三项优化）

真机反馈：v3.0 投机解码开启后速度从 17.8 掉到 0.8 token/s，且输出退化为乱码（`:: 文件 Snake.k` / `k` / 20 tokens）。根因是每轮投机做了 3(draft) + 1(target batch) + 2N(回退重解码) 次 decode，外加 6 次遍历 15 万词表的 argmax——开销远超收益，是负优化。本版彻底停用投机，并落实三项优化。

### 0. 停用投机解码（恢复 17.8 t/s）
- C++ `prepare()` 里强制 `SPECULATION_DISABLED=true`，永不激活投机（代码保留便于以后修复）。
- UI 按钮从「投机解码」改为「GPU卸载层数」切换，不再能选草稿模型。始终走稳定的单 token 路径。

### 1. Prompt 前缀缓存（降低首字延迟）
- 先说明架构事实：本 App 的历史 KV cache 本来就常驻复用——`processUserPrompt` 用 `common_chat_format_single` 只取增量 diff，`current_position` 逐轮累加不清零，所以连续对话不会重算历史。
- 真正的浪费点是 `processSystemPrompt`：它每次都 `reset_long_term_states()` 清空 KV 重算 system 前缀。本版改为**幂等缓存**：缓存已 decode 的 system 文本+token 数，文本未变且 KV 有效时直接复用（跳过 reset 与 decode）。Activity 重建导致 setSystemPrompt 再次调用也不重算。换模型时缓存自动失效。
- 日志：`adb logcat | grep prompt-cache`，命中打印 `prefix HIT (N tokens), reuse KV cache`，未命中 `prefix MISS, rebuild`。

### 2. 代码场景生成参数
- 温度 `0.8 → 0.2`（输出更确定、少自然语言废话）；`repeat_penalty 1.15 → 1.1`；`top_p 0.9`、`top_k 40` 不变。集中在 `new_sampler()` / `DEFAULT_SAMPLER_TEMP`。

### 3. Q4_K_M 兼容 + GPU 卸载层数可调
- **Q4_K_M 兼容**：加载走通用 `llama_model_load_from_file`，量化格式由 GGUF 文件自描述，代码无需改动。`quantName()` 已含 fileType=15=Q4_K_M。直接换文件即可。
- **n_gpu_layers 可调**：新增 JNI `setNGpuLayers(n)`（须在 load 前调用），`load()` 用 `g_n_gpu_layers` 代替写死的 -1。UI 按钮循环切换档位 `-1(全部) / 99 / 40 / 20 / 0(纯CPU)`，切换后自动 cleanUp + 重载模型生效。
  - 注：llama.cpp 中 n_gpu_layers ≥ 模型层数即全部卸载，所以 99 与 -1 对你这个 28 层模型效果相同；20/40 才是真正的"部分卸载"。
  - 实测建议：切到 20 看是否比全卸载快/慢，再切回 -1 对比。日志 `[gpu11] model load: n_gpu_layers=N` 可确认生效值。

## 二十、v3.2 更新（Qwen3-4B 死循环修复）

用户反馈：Qwen3-4B Q4_K_M 加载后输出死循环（反复吐 `%` 和重复句子）、速度掉到 4.4 t/s。1.5B 各卸载层数实测：全部 17.9 / 99 17.8 / 40 18.7 / 20 12.0 / 纯CPU 15.2 t/s（40 层略快于全卸载，20 层明显变慢，符合预期）。

三点修改全部落地：

### 1. 关闭思考模式（真正的根因修复）
- 当前代码用 `common_chat_format_single(use_jinja=false)` 绕过了 GGUF 自带的 jinja chat template，而 `enable_thinking` 开关**只在 jinja 路径生效**——Qwen3 的思考模式因此从未关闭，模型在 `<think>` 里反复输出直至死循环。
- 新增 `format_chat_no_thinking()`：复刻官方 format_single 的 diff 逻辑，改用 `use_jinja=true` 并强制 `enable_thinking=false`（同时写入 `inputs.enable_thinking` 和 `chat_template_kwargs["enable_thinking"]`，兼容两种模板写法）。system prompt 与 user prompt 的格式化都走新路径。
- **兜底**：jinja 解析抛异常时 catch 并回退旧的 format_single，绝不因模板问题崩溃。Qwen2.5-Coder 的模板无 thinking 分支，关闭开关对它无副作用。

### 2. 采样参数（全局默认）
按用户给的 OpenAI 风格参数映射到 llama.cpp 字段：

| 用户要求 | llama.cpp 字段 | 值 |
|---|---|---|
| presence_penalty=1.5 | `penalty_present` | 1.5 |
| temperature=0.7 | `temp` | 0.7（>0，非贪心） |
| top_p=0.8 | `top_p` | 0.8 |
| top_k=20 | `top_k` | 20 |
| repeat_penalty=1.0 | `penalty_repeat` | 1.0（llama.cpp 中=关闭） |

注：`penalty_last_n` 保持 64（presence 惩罚的窗口）。注意这版把 v3.1 的 temp=0.2/repeat=1.1 覆盖为全局新值，1.5B 的生成风格也会随之改变。

### 3. 停止词严格校验
- 新增 `is_stop_token()`：同时比对 `llama_vocab_is_eog` + `llama_vocab_eos` + `llama_vocab_eot`，覆盖 Qwen3 把 `<|im_end|>` 标成 eot 的情况。
- 文本层兜底：解码文本里出现字面量 `<|im_end|>` 时立即截断，防止模型把结束符当正文继续吐。
- Chat Template 已确认走 jinja 正确应用（见第 1 点）。

日志：`adb logcat | grep -E "thinking|stop|prompt-cache"`。

## 二十一、v3.3 更新（最终配置固化）

用户实测 Q4_K_M 模型速度稳定在 16-18 t/s，表现很好，做最后的软件配置固化。四点全部落地：

### 1. 写死参数
- **GPU 卸载层数固化为 40**：C++ 全局 `g_n_gpu_layers` 默认值由 `-1` 改为 `40`；Kotlin 侧 `nGpuLayers=40` 常量直接传给 `loadModel()`。日志 `[gpu11] model load: n_gpu_layers=40` 可确认。
- **隐藏投机解码/GPU 切换开关**：删除布局中的 `spec_btn` 按钮（`activity_main.xml`）、对应字符串（`strings.xml`）以及 MainActivity 中全部切换逻辑（档位数组、点击重载、草稿模型选择器 `draftLauncher`）。界面上不再有可误触的开关。C++ 的投机代码仍保留但 `SPECULATION_DISABLED=true` 强制关闭。

### 2. 清理 Qwen3 废弃逻辑
- 删除 `format_chat_no_thinking()`（jinja + `enable_thinking=false`）及其异常兜底，回到标准的 `common_chat_format_single(..., use_jinja=false)`——Qwen2.5-Coder 模板无 thinking 分支，标准路径即可。
- 删除 `is_stop_token()`（eog/eos/eot 三渠道合并）与文本层字面量 `<|im_end|>` 截断，统一回退到 `llama_vocab_is_eog()`（Qwen2.5 的 `<|im_end|>` 已由词表标记为 EOG）。
- 采样参数注释去掉 Qwen3 字样，数值保持不变（当前 Q4_K_M 表现良好）。

### 3. 强制 System Prompt（每次请求头部注入）
`MainActivity.systemPrompt` 固化为：

> 你是一个资深的 Android 开发专家。请直接输出完整可运行的代码，不要做多余的解释。务必注意 Android 框架的 API 约束，不要生成不存在的 R.id 或使用过时的库。

模型加载后立即 `setSystemPrompt()`，作为对话第一条消息放在头部。末尾保留一行极简的输出格式约定（代码块 + 文件名），确保「保存代码块」功能仍可用。

### 4. 保留前缀缓存（Prompt Caching）
- System prompt 作为 `chat_msgs[0]` 固化在头部；`processSystemPrompt()` 用 `g_cached_system_prompt` 做幂等判断，文本未变则 HIT 直接复用 KV，不重算前缀。
- 每轮 user prompt 经 `common_chat_format_single` 的 diff 逻辑只输出增量文本，历史 KV 稳定复用，降低首字延迟。
- 换模型 / unload 时缓存自动失效重建。日志 `grep "prompt-cache"` 可见 HIT/MISS。

### 5. 版本与产物
- `versionCode 34` / `versionName 3.3`。
- 产物：`AI编程助手-v3.3-配置固化-GPU40-arm64-release.apk`（debug keystore 签名，可直接安装）。
- 逐行核对：`grep -n "spec\\|thinking" lib/src/main/cpp/ai_chat.cpp app/src/main/java/com/minillama/MainActivity.kt` 应只剩投机代码保留项与注释。

## 二十二、v3.4 更新（模型控制栏 + GPU 层数可调）

用户反馈：需要在界面最上面加「加载模型」「退出模型」按钮；GPU 层数默认 40 但仍需可调。三点落地：

### 1. 顶部新增模型控制栏
`activity_main.xml` 在顶部工具栏下方新增一排三个按钮（等宽）：
- **加载模型**（`load_model_btn`）：打开文件选择器选 .gguf，行为与右下角 FAB 一致。
- **退出模型**（`unload_model_btn`）：调用 `engine.cleanUp()` 卸载模型，清空对话、复位输入框与状态栏，回到「请先选择模型」。未加载时点按提示「当前没有已加载的模型」。
- **GPU层数**（`gpu_layer_btn`）：显示当前档位，点击循环切换（见第 2 点）。

### 2. GPU 卸载层数可调（默认 40）
- v3.3 曾把层数写死，本版恢复可调：档位循环 `40(默认) → -1(全部) → 99 → 20 → 0(纯CPU) → 40…`，默认索引指向 40。
- 切换后立即 `cleanUp()` 卸载当前模型，再用记住的 `mainModelUri` 重新 `loadModel(path, null, nGpuLayers)` 生效（n_gpu_layers 属 model_params，必须重载）。
- C++ 侧 `g_n_gpu_layers=40` 仍作为默认值；Kotlin 侧用 getter `nGpuLayers` 随档位返回实际值。日志 `[gpu11] model load: n_gpu_layers=N` 确认。

### 3. 强制 System Prompt 与前缀缓存保持不变
沿用 v3.3：Android 开发专家人设头部注入、`prompt-cache` KV 复用逻辑未动。

### 4. 版本与产物
- `versionCode 35` / `versionName 3.4`。
- 产物：`AI编程助手-v3.4-模型控制栏-GPU可调-arm64-release.apk`。

## 二十三、v3.5 更新（过时 Android API 净化）

用户反馈：1.5B 速度极佳，但总生成过时的废弃 API。三条要求全部落地，其中前两条走 System Prompt，第三条必须靠代码层后处理。

### 1+2. System Prompt 强化（最高优先级规则）
在 `MainActivity.systemPrompt` 头部注入三条无条件规则：
1. 绝对禁止 `kotlinx.android.synthetic`（含任何 `kotlinx.*` import 与 synthetic 属性写法），控件只能用 `findViewById` 或 ViewBinding，例：`findViewById<Button>(R.id.btn)`。
2. 自定义 View（如 GameView）必须真正显示：要么 `setContentView(gameView)`，要么 `rootView.addView(gameView)` / `findViewById<ViewGroup>(R.id.root).addView(gameView)`，绝不只 new 不挂载。
3. 不输出任何 `import kotlinx` 开头的语句，控件先显式声明变量再用。

### 3. 输出后处理：自动删除 kotlinx import 并替换为 findViewById
新增 `CodeSanitizer.kt`（`app/src/main/java/com/minillama/`）：
- **流式过滤**：`quickFilter()` 在每 token 显示前删除 kotlinx import 行，过时 import 不在屏幕上闪现。
- **完成净化**：`sanitize()` 在生成结束后对完整文本处理：
  - 删除所有 `import kotlinx...` 行；
  - 收集未被声明的裸控件引用（synthetic 属性写法，如 `startBtn.text`）；
  - 为每个注入 `private val <id>: <Type> by lazy { findViewById<Type>(R.id.<id>) }`，按用法推断控件类型（TextView/ImageView/CompoundButton/RecyclerView/ProgressBar，兜底 View）。`by lazy` 保证在 `setContentView` 之后查找。
  - 这样原文 `<id>.xxx` 写法无需逐处改写即可编译，等价于把控件改用 findViewById 获取。
- **零副作用**：只在检测到 kotlinx import 时才转换，普通代码原样返回。
- 日志：`adb logcat | grep CodeSanitizer` 可见删除/注入数量。

### 4. 版本与产物
- `versionCode 36` / `versionName 3.5`。
- 产物：`AI编程助手-v3.5-API净化-arm64-release.apk`。

## 二十四、v3.6 更新（四道拦截网：针对 1.5B 能力受限）

底层 1.5B 只会写基础逻辑、爱吐废弃 API，因此把「约束」从提示词升级为**代码层架构**。

### 第 1 道：分步生成（Chain of Thought）
顶部工具栏新增「分步」开关。开启后发送需求，App 自动拆成三步依次提问，每步只让模型写一类文件：
1. 数据层：只生成实体类/数据类（如 `Point.kt`）
2. 渲染层：只生成自定义 View（独立 Thread 循环 + `postInvalidate()`，退出时停止）
3. 界面层：只生成 `MainActivity` 与布局（必须把自定义 View 加入布局）

模型信息栏下方出现步骤条：`第 1/3 步` + 「下一步」按钮。**只有当前步通过审查，才允许点下一步**，防止错误层层叠加；未通过则停在该步并提示。清空对话 / 退出模型会复位分步进度。

### 第 2 道：铁律级 System Prompt（高权重置顶）
`MainActivity.systemPrompt` 改为四条铁律原文，位于消息头部（稳定前缀，KV 缓存可复用）：
1. 严禁 kotlinx.android.synthetic，控件必须 ViewBinding 或 findViewById
2. 严禁主线程 while(true) / Thread.sleep()，游戏循环必须独立 Thread 或 Handler
3. 子线程更新 UI 必须 postInvalidate() 或 runOnUiThread()
4. 代码必须包含完整 import 与变量声明，不可出现未定义变量或类

### 第 3 道：代码后置校验 + 自动重试（核心）
删除 v3.5 的正则注入方案（`CodeSanitizer.kt` 已删）——**不再往模型代码里插 findViewById**。新增 `CodeReviewer.kt`，只判定不注入：
- `kotlinx.android.synthetic` → 整段作废
- 有 `while(true)` 却没有 Thread/Runnable/Handler/协程承载，或循环直接写在 onCreate/onDraw 里 → 作废
- 直接 `Thread.sleep()` 且没有任何线程载体 → 作废
- 用了 `Point(...)` 但没有类定义或 `import android.graphics.Point` → 作废
- Activity 里 `new XxxView(this)` 却完全没有 `addView` / `setContentView` → 作废
- `invalidate()`（非 `postInvalidate()`）→ 记为可机械修正项

流程：生成 → 审查 → 不通过则把**问题清单作为追问**发回模型重写，最多 3 稿。被拦下的稿不会留在屏幕上当成品，会替换为「⚠️ 第 N 稿被审查拦下 + 问题清单 + 正在重写」；3 稿仍不通过则照实展示但顶部标注「请勿直接使用」。状态栏显示「审查通过（第 N 稿）」/「审查未通过」。

### 第 4 道：Few-Shot 参考范例
System Prompt 内嵌约 25 行标准范例（`data class Point` + `GameView`：`@Volatile running` + 独立 `Thread` 循环 + `postInvalidate()` + `onDraw` 只负责画），让 1.5B 直接模仿结构，减少自创旧写法。

### 版本与产物
- `versionCode 37` / `versionName 3.6`
- 产物：`AI编程助手-v3.6-四道拦截网-arm64-release.apk`
- 日志：`adb logcat -s AIProgrammer` 可见「第 N 稿未通过审查：…」「审查通过：第 N 稿」

## 二十五、v3.7 更新（多端模式：Android / Web / 小程序）

1.5B 单模型跨端时最容易"语法串台"，因此把「端」做成显式状态，提示词与审查规则一起切换。

### 1. UI：顶部模式切换器
标题栏右侧新增模式按钮（`mode_btn`），显示「模式：Android / Web / 小程序」。点击弹出单选对话框，选中即切换；选择写入 SharedPreferences（`dev_mode`），下次启动自动恢复。为避免挤占，搜索/分步开关移到下方独立开关栏。

### 2. 逻辑：动态注入专属 System Prompt
三个模式的提示词全部集中在 `DevMode.kt`（enum：`ANDROID` / `WEB` / `MINI`），各自包含「铁律 + 同构 Few-Shot 范例 + 输出格式」：
- **Android**：只出 Kotlin；禁 kotlinx.synthetic、禁主线程 while(true)/sleep、子线程用 postInvalidate、import 完整；附 GameView 范例
- **Web**：只出单文件 HTML，CSS 在 `<style>`、JS 在 `<script>`，原生 JS 或 CDN Vue；禁止 Android/小程序语法；附完整 HTML 范例
- **小程序**：严格区分 wxml/wxss/js/json，用 `<view>`、`rpx`、`this.setData`；禁止 `<div>`、`document.*`、完整 HTML；附四文件范例

**切换不重载模型**：新增 `InferenceEngine.switchSystemPrompt()`，直接调 native `processSystemPrompt`。native 侧发现前缀文本变化 → 判定 `prompt-cache MISS` → `reset_long_term_states()` 清空 `chat_msgs` 与 KV cache → 重新 decode 新前缀；本次同时在 MISS 分支加了 `common_sampler_reset()`，避免上一模式的频率惩罚污染新会话。切换耗时约 1–3 秒。
切换后自动清空对话、复位分步进度；Web / 小程序模式会强制关闭「分步」（它们要求单文件输出）。

### 3. 校验：分平台拦截器
`CodeReviewer.review(text, mode)` 按模式走不同检查集：
- **Web**：出现 `class MainActivity` / `import androidx` / `AppCompatActivity` / `fun onCreate` / `LinearLayout`，或出现 `<view>` / `Page({})` → 「语法串台」；缺 `<!DOCTYPE html>` / `<html>` → 「结构缺失」
- **小程序**：出现 `<div>/<span>/<p>/<h1-6>` → 「HTML 标签」；`document.getElementById/querySelector` → 「DOM API」；样式出现 `px` → 「单位错误」（`600rpx` 不会误判）；出现 Android 代码或完整 HTML → 「语法串台」
- **Android**：沿用 v3.6 六项（kotlinx / 主线程 while / 主线程 sleep / Point 未定义 / invalidate / View 未挂载）

命中即打回重写（最多 3 稿），打回提示词首行会写明「当前处于 X 模式，只能用该端语法」。已用样本验证：正确 HTML 与正确小程序代码零命中，错误样例全部命中。

### 版本与产物
- `versionCode 38` / `versionName 3.7`
- 产物：`AI编程助手-v3.7-多端模式-arm64-release.apk`

## 二十六、v3.8 更新（"3 个 token 就结束"事故修复）

现象：发"写一个名为 Point 的数据类"，模型只吐 ```obj 就结束，App 还判定"审查通过"。
查出四个独立缺陷，全部修复。

### 1. ChatML 分词多加了 special token（最可能的根因）
`common_tokenize(..., add_special=has_chat_template, ...)`：走模板时输入本身已是完整 ChatML
（`<|im_start|>system ... <|im_end|>`），却又让分词器追加 special token。若该 GGUF 的
`tokenizer.ggml.add_bos_token=true`，序列开头会多一个 `<|endoftext|>`，Qwen 见到它就认为
"文档结束"，表现正是吐两三个 token 就 EOG。
**修复**：走模板时 `add_special=false`、`parse_special=true`；无模板时才加 BOS。
新增日志 `[chatml] system first tokens: 151644 ...`（151644=`<|im_start|>`，151643=`<|endoftext|>`）。

### 2. stop_generation_position 重复计入 prompt 长度
旧代码 `stop_generation_position = current_position + user_prompt_size + n_predict`，
而 `current_position` 上一行已 `+= user_prompt_size`，预算被放大一整份 prompt，
n_predict 形同虚设。**修复**为 `current_position + max(64, n_predict)`，并打印
`[gen] n_predict=… prompt_tokens=… start_pos=… stop_pos=…`。

### 3. 停止判定只有 EOG，无法区分"写完了"和"被截断"
新增 `g_last_stop_reason`（1=EOG，2=预算用尽，3=decode 失败，0=未知），经
`lastStopReasonNative()` 暴露给 Kotlin。**只有 1 才算完成**，其余一律按截断打回重写。
顺带修了 EOG 分支的顺序错误：原先先写历史再并入最后一段文本，历史里会少结尾几个字。

### 4. 审查器把"没有代码块"当成通过
v3.6/v3.7 的 `review()` 在 `blocks.isEmpty()` 时直接 `return ReviewResult(emptyList())`，
等于"空输出=通过"。**修复**为强制结构校验，任一不满足即视为未通过：
- 必须有成对 ``` 代码块（`blocks.isEmpty()` → 「无完整代码块」）
- ``` 出现次数必须为偶数（否则「围栏未闭合」）
- 代码正文 < 20 字符 → 「输出过短」
- 必须命中该模式关键字（Kotlin: class/fun/import/val；Web: `<html>/<script>/function`；小程序: `<view>/Page(/rpx`）
- native 报告截断（reason≠1）→ 「输出截断」
3 稿用尽仍截断时 Toast「模型输出截断，请重试」。

### 5. 采样参数回稳
`temp 0.7 → 0.2`、`top_p 0.8 → 0.9`、`top_k 20 → 40`、`presence 1.5 → 1.0`。
1.5B 在 0.7 温度下容易自创语法后提前收尾；presence 1.5 属偏极端，已下调。

### 6. System Prompt 也打印出来核对
`[chatml] system chunk head/tail` 会输出格式化后的 system 前缀首尾。

### 版本与产物
- `versionCode 39` / `versionName 3.8`
- 产物：`AI编程助手-v3.8-截断修复-arm64-release.apk`
- 复现验证：`adb logcat -s AIProgrammer` 关注 `[chatml]`、`[gen] n_predict`、`第 N 稿结束：stopReason=`

## 二十七、v3.9 更新（"3333…" 退化复读修复）

现象：Web 模式下生成 176 个 token 全是 `3 3 3 3…`，速度 14.4 t/s 却一直停不下来，审查器也没拦住。

### 1. 根因：v3.8 的采样参数本身就是退化诱因
v3.8 为了"稳定"，把 `temp` 从 0.7 压到 **0.2**，同时把 `penalty_repeat` 留在 **1.0（= 关闭）**。
后果是：温度除以 0.2 等于把 logit 差距放大 5 倍，采样分布被压成近似贪心；此时只要采到
数字 token 这类高频 token，惩罚项（presence 1.0，加性）相对 20+ 的 logit 差距完全无效，
于是锁死在单 token 循环。**低温 + 关重复惩罚 = 复读机**。

**修复**（`new_sampler()`）：
| 参数 | v3.8 | v3.9 |
|------|------|------|
| temp | 0.2 | **0.6** |
| penalty_repeat | 1.0（关） | **1.15** |
| penalty_last_n | 64 | **128** |
| penalty_present | 1.0 | **0.25** |
| top_p / top_k | 0.9 / 40 | 0.92 / 40 |
| min_p | 未设 | **0.05** |
| DRY | 关 | **0.8 / base 1.75 / allowed 2**（官方序列复读惩罚，专治整段重复且不误伤正常标识符） |

### 2. 新增"退化硬闸"（native，超阈值直接停）
采样器再稳也可能死循环，所以在生成循环加两道硬闸，命中即终止并把结束原因标为
`STOP_REASON_REPEAT = 4`（上层按截断处理，自动重写）：
- **token 级**：同一 token 连续 16 次
- **字符级**：同一字符连续 24 次（能抓到被 tokenizer 拆开的 `3333…`）

日志：`[repeat-guard] token 3 repeated 16 times -> degenerate, stop`。

### 3. 重试逐稿升温（跳出锁死）
新增 JNI `setGenerationTempNative(float)`，每稿重设采样器：
第 1 稿 **0.6** → 第 2 稿 **0.75** → 第 3 稿 **0.95**。
低温锁死时靠惩罚救不回来，必须换分布重走一遍。

### 4. 搜索噪声限长
`SearchHelper.formatContext()` 之前把整页网页摘要原样灌进 prompt。1.5B 对含大量数字的
摘要极敏感（正是"顺着数字复读"的诱因）。现在每条摘要截断 **140 字符**、整段上限 **900 字符**。

### 5. 截断原因日志细化
`检测到输出截断（stopReason=4/退化复读…, temp=0.6）`，一眼看出是预算、解码还是复读。

### 版本与产物
- `versionCode 40` / `versionName 3.9`
- 产物：`AI编程助手-v3.9-反退化-arm64-release.apk`
- 排查命令：`adb logcat -s AIProgrammer | grep -E "repeat-guard|gen\] sampler temp|stopReason"`

## 二十八、v4.0 更新（Prompt 拼接重构 + 停止键 + 自动装载模型）

### 1. Prompt 拼接整体重构（修 "把系统提示词当回答吐出来"）
v3.x 用 `common_chat_format_single` 自己算「相对历史的增量」，其内部是
`fmt_new_msg.substr(fmt_past_msg.size())`：**没有前缀校验**，模板一抖动就截出半截标签；
`fmt_past` 比 `fmt_new` 长时还会抛 `std::out_of_range` 穿过 JNI。模型于是从半截标签续写，
表现就是"把内部提示词当正文吐出来"。

v4.0 改为「整段渲染 + 前缀校验」：
- `push_message(role, content)`：system / user / assistant 只作为**独立消息**进 `chat_msgs`，不再做字符串拼接；
- `render_conversation(add_ass)`：每轮用模型自带模板（jinja 优先，失败回退内置）**重新渲染完整对话**；
- 只有 `full.compare(0, decoded_prefix.size(), decoded_prefix) == 0` 成立才只喂增量，
  否则 `reset_long_term_states()` 清 KV 整段重建；
- `log_prompt()`：把真实 prompt 转义换行打全量日志，并自检
  `start_ok / assistant_tail / im_start / im_end` 计数，格式异常直接 WARNING。

### 2. 停止词显式化
`prepare()` 里 `common_tokenize("<|im_end|>")` 解析真实 id（Qwen2.5 为 151645），
生成循环判停改为 `is_eog || eos || eot || id==g_stop_im_end`，命中即 break。

### 3. 清空对话 / 换模式 彻底清 KV
新增 `resetConversationNative()`：`reset_long_term_states()`（清 KV + 历史 + 位置）
+ `reset_repeat_guard()` + `common_sampler_reset()` + 清 `g_decoded_prefix`。
「清空对话」按钮现在会调用 `engine.resetConversation(devMode.prompt)` 并重新注入 system prompt。
同时删掉了旧版 `processSystemPrompt` 的 HIT 提前返回（它会导致"清了 UI 却没清显存"）。

### 4. 右下角按钮：发送 ↔ 停止
- 空闲：三角（发送）；未加载模型：文件夹（选模型）。
- 生成中：变成**圆形停止键**（`outline_stop_circle_24.xml`），按钮保持可点，点一下立即中断；
- 中断保留已输出的半截内容，状态标为「已取消」，并 Toast「已停止生成」。
- `setGeneratingUi()` 不再禁用 FAB（旧版生成中把 FAB 禁掉，等于没有取消入口）。

### 5. 自动装载上次的模型
- 首次选模型时 `takePersistableUriPermission()` 申请长期读权限，并把 URI + 文件名写入
  SharedPreferences（`model_uri` / `model_name`）。
- 启动时 `restoreLastModel()` 自动装载，不用每次手动选 .gguf。
- 权限失效兜底：`filesDir/models` 里已存有副本，URI 打不开就直接读本地文件。
- 两者都失效才清空记录并提示重新选择。

### 版本与产物
- `versionCode 41` / `versionName 4.0`
- 产物：`AI编程助手-v4.0-Prompt重构-停止键-arm64-release.apk`
- 日志关键字：`[prompt]`、`[stop]`、`[reset]`、`[gen]`、`用户点击停止`

---

## 第 29 章 v4.1 —— GPU 层数安全上限锁 20（复读乱码最终根因修复）

### 根因实锤
用户真机 A/B 对比（v3.1 正常 ↔ v3.3+ 复读）证实：
**Qwen1.5B（28 层）卸载 40 层（等效全量卸载）会超出 Adreno OpenCL 显存边界，
矩阵计算溢出，输出退化为"3333"复读乱码。20 层为完美状态。**
与采样参数、Prompt 拼接均无关——此前 v3.9/v4.0 的反退化修复属于对症治疗，v4.1 断根。

### 三道钳制防线（UI 改不掉、代码绕不过）
1. **UI 层**（MainActivity.kt）：档位数组 `intArrayOf(20, 16, 12, 0)`，
   默认 20，仅可在 20/16/12/纯CPU 之间循环；按钮文本显示「GPU层数：20（上限20）」。
   删除了 40 / -1（全部） / 99 三个危险档位。
2. **Kotlin 引擎层**（InferenceEngineImpl.kt）：`MAX_GPU_LAYERS = 20`，
   `loadModel` 里 `nGpuLayers < 0 || > 20` 一律钳到 20 并打 WARN 日志。
   接口默认值同步改为 20。
3. **C++ native 层**（ai_chat.cpp）：`kMaxGpuLayers = 20`，
   `setNGpuLayers()` 对 `<0` 或 `>20` 的入参强制钳制为 20（`g_n_gpu_layers` 默认值同步改 20）。
   0（纯 CPU）合法保留。

### 版本与产物
- `versionCode 42` / `versionName 4.1`
- 产物：`AI编程助手-v4.1-GPU上限20-arm64-release.apk`
- 验证日志：`setNGpuLayers=20`、`model load: n_gpu_layers=20`、出现超限请求时
  `exceeds safe cap 20, clamped`。

---

## 第 30 章 v4.2 —— 意图路由 + 提示词泄露清洗 + 大核线程

### 1. 拦截指令泄露（第 5 道拦截网：PromptLeakSanitizer）
现象：模型把 System Prompt 规则原话（「// 不能出现未定义的变量」「// 循环在本线程」）
当代码注释输出，注释还会折行成残句。两层清洗：
- 行内注释命中规则短语 → 掐掉 `//` 及其后内容，保留代码；
- 整行（含折行残句「内，不阻塞 UI 线程」）命中 → 整行删除。
清洗在 CodeReviewer 审查之前执行，审查器看到的是干净文本。
**治本**：Few-Shot 范例代码里的规则注释已全部删除（模型就是照着示例抄的）。

### 2. 意图路由（IntentRouter，修复"你好吐代码"）
- GREETING：输入按标点拆段后全部命中问候词（你好/hi/你是谁/谢谢…）→ 轻量提示词，
  明确禁止输出代码；输出预算降到 384 token。
- CODE：命中编程关键词（写一个/代码/实现/函数/kotlin/小程序…）→ 正常 devMode 提示词。
- CHAT：其余普通问题 → 轻量问答提示词，不主动写代码。
- 模糊追问（继续/下一步/重写等，≤8 字）沿用上一次意图，避免把代码上下文切没了。
- 切换走 engine.switchSystemPrompt()：native 前缀 MISS → 清 KV 重算（约 1–3 秒），
  等价于按意图开新会话。日志：`意图路由：GREETING → 切换 System Prompt`。

### 3. 速度优化（8.8 t/s → 冲 12+）
- CPU 线程收紧到大核：N_THREADS_MAX 6→5、HEADROOM 2→3（8 核机 = 5 线程，
  正好排除 3 颗 A510 小核——decode 是带宽瓶颈，小核掺入反而拖慢）。
- Android Few-Shot 提示词删掉规则注释（prefill 与 KV 都少一截）。
- 闲聊/问候轮输出预算 384，短问题秒回。
- KV 说明：8.8 t/s 是 decode 速度，主要由 GPU20 层 + 剩余层的带宽决定；
  长对话 KV 增长影响的是每轮 prefill 时长，不是 t/s。若实测仍 <12 t/s，
  可 A/B 试 16 层档位（速度更快、能力略降）。

### 版本与产物
- `versionCode 43` / `versionName 4.2`
- 产物：`AI编程助手-v4.2-意图路由-防泄露-arm64-release.apk`

---

## 第 31 章 v4.3 —— 语言硬隔离 + 废话清洗

### 1. 语言硬隔离拦截器（第 6 道拦截网：LanguageGuard）
现象：Android 模式输出了 Python 的 Pygame 代码。
- 流式输出开头 24 字符内做特征检测（覆盖"前 20 字符"要求）：
  Android 禁 `import pygame / #include / print( / def main` 等；
  Web 禁 `import android / fun main / AppCompatActivity` 等；小程序同 Web + C 特征。
- 命中即通过 takeWhile 向上游取消 flow（sendUserPrompt 是拉模式，native 立即停发
  token，状态自动回 ModelReady，不污染状态机）。
- 随后清 KV（错误语言的半截输出不能留在上下文），把修正指令
  「错误：当前是 Android 原生开发环境，请使用 Kotlin 重写，禁止使用 Python。」
  作为 critique 打回重写，占用正常 3 稿额度；屏幕上显示「检测到错误语言输出…已中断」。
- 3 稿全错才停，展示修正指令。

### 2. 废话清洗（ProseTrimmer + System Prompt 双保险）
- System Prompt 三个模式最前面加【最高权重指令】："请直接输出 Markdown 代码块，
  不要说任何一句废话"。
- 后处理：输出含代码块且块外纯文本（非空、非"文件：xxx"行）>2 行时，块外文本全部
  折叠，开头留一行「（说明文字已折叠，只保留代码）」；≤2 行原样保留；
  文件名行永不折叠；连续 3+ 空行压缩。

### 版本与产物
- `versionCode 44` / `versionName 4.3`
- 产物：`AI编程助手-v4.3-语言隔离-废话清洗-arm64-release.apk`
- 日志：`语言硬隔离触发：命中特征「print(`。

---

## 第 32 章 v4.4 —— 硬拦截补丁（针对"贪吃蛇→Pygame"漏网事故）

### 漏洞复盘
截图证实：Android 模式输入"制作一款贪吃蛇游戏"→ 输出 Python Pygame 代码且一路"审查通过"。
三个漏洞叠加：
1. 语言守卫只查前 24 字符，而输出开头是中文废话，`import pygame` 出现在窗口之后；
2. "制作一款贪吃蛇游戏"不含旧关键词（写/代码/kotlin），被判为 CHAT 意图 → **跳过代码审查**；
3. 后续"自动添加这些功能""你来添加"同样被判 CHAT，错误延续到"继续"。

### 修复
1. **Negative Prompt**：三个模式 System Prompt 末尾追加
   「【绝对禁止】在任何情况下输出 Python、Pygame 或 Java 代码。如果你在 Android 模式下，必须只输出 Kotlin 语言！」（Web/小程序用各自适配文案）。
2. **全流语言扫描**：LanguageGuard 从"前 24 字符"改为**每个 token 扫描全部已输出文本**；
   黑名单扩充 `import sys`、`def `、`` ```python ``、`python 代码` 等；
   闲聊轮也有 chatGuard（禁止冒出任何代码块）。
3. **红字提示**：Message 增加 `isError` 字段，Adapter 无条件设色避免 View 复用残留；
   命中时显示红字「检测到语言错误，请强制要求模型用 Kotlin 重写」，并清 KV + 带修正指令重写。
4. **意图路由加固**：新增"游戏/贪吃蛇/制作/做一个/开发/应用/程序/脚本"关键词；
   **CODE 会话继承**（上一轮是代码意图，后续非问候输入默认继续写代码）——
   修复"自动添加这些功能"被误判闲聊。
5. **敷衍生成硬闸 CodeQualityGate（第 7 道网）**：代码意图下无 ``` 代码块、
   代码块内有效行 <5、或残留 Python/C 特征 → 该稿**不予显示**，红字提示拦截原因并重写；
   3 稿全失败才显示红字错误横幅。

### 版本与产物
- `versionCode 45` / `versionName 4.4`
- 产物：`AI编程助手-v4.4-硬拦截-防敷衍-arm64-release.apk`

---

## 第 33 章 v4.5 —— Java 语法混入拦截 + 提示词回显清理

### 漏洞复盘（v4.4 真机截图）
Python/Pygame 已被 v4.4 拦死，但模型改吐 **Java**：
`class SnakeGame extends AppCompatActivity`、`@Override`、`public static int getRandomPort()`、
`protected void onCreate` —— 代码块标着 ```kotlin 内容却是 Java，且状态仍显示"审查通过"。
另外模型把 System Prompt 原话「输出格式：」当成段落标题吐了出来。

### 修复
1. **审查器 RE_JAVA_SYNTAX**（CodeReviewer.kt）：检测 `extends X`、`@Override`、
   `public/protected/private static/void`、`void onCreate/main(...)`、`System.out.`、
   `new Xxx(`、`Math.random` → 硬性问题「Java 语法混入」，整稿打回重写。
   （此前只查 Kotlin 关键字是否存在，Java 代码里恰好有 `import`/`class` 就被误放行。）
2. **LanguageGuard 流式层**：androidPatterns 同步加入上述 Java 特征，Java 代码开头几 token
   即断流 + 红字提示 + 重写，不等写完再打回。
3. **PromptLeakSanitizer**：加入「输出格式：」「下面是符合上述规范的标准范例」
   「参考结构（模仿它」「最高权重指令」「【绝对禁止】」等 System Prompt 原话片段，
   模型回显时自动删行。

### 版本与产物
- `versionCode 46` / `versionName 4.5`
- 产物：`AI编程助手-v4.5-Java语法拦截-arm64-release.apk`

---

## 第 34 章 v4.6 —— 结构审查三规则 + 宏观需求自动拆解三连发

### 1. 审查器三条硬规则（CodeReviewer.androidChecks）
- **Point 查漏补缺**：`RE_POINT_USE` 从只认 `Point(` 扩到任何 `\bPoint\b`
  （截图里 `ArrayList<Point>` 漏检就是这个原因）；出现 Point 类型却没有
  `data class Point` 定义 → 硬性失败并重写。分步第 2/3 步传 `assumePointDefined=true`，
  因为 Point 由第 1 步提供。
- **防缝合怪**：`extractActivityBodies()` 按花括号配对提取 Activity 类体，
  类体内出现 `postInvalidate / invalidate / Paint( / onDraw(` → 判定
  「Activity 与 View 混淆」，提示"请不要在 Activity 中写 View 的代码"，整稿重写。
- **方法约束**：声明了 Activity 子类却缺少 `override fun onCreate` → 硬性失败并重写。

### 2. 宏观需求自动拆解三连发（WorkBuddy 内部强制拆解）
输入命中宏观关键词（贪吃蛇/游戏/小游戏/做一个 App/应用/从零/全套…）时，
自动开启分步并按顺序发起三次对话，**每问审查通过才自动进下一问**：
- 第一问：只生成 `data class Point`。
- 第二问：基于 Point 生成继承 View 的 GameView（onDraw + 独立 Thread + sleep + postInvalidate）。
- 第三问：基于 Point 和 GameView 生成 MainActivity（必须有 onCreate，用 addView/setContentView
  挂载 GameView 并 start()，Activity 内禁止写 View 代码）。
任一步 3 稿审查不过 → 自动拆解中止并 Toast 提示，不让错误层层叠加。
清空/卸载/切模式都会复位 `autoDecompose` 标记。

### 版本与产物
- `versionCode 47` / `versionName 4.6`
- 产物：`AI编程助手-v4.6-结构审查-自动拆解-arm64-release.apk`

---

## 第 35 章 v4.7 —— 失败轮回滚（修复"第三步失忆死循环"）

### 根因（不是模型笨，是 harness 把上下文删了）
v4.6 真机：分步三连发前两步（Point + GameView）完美，第三步 Activity 连续 3 稿吐 `def`。
复盘发现是 v4.4 引入的 bug：语言拦截命中后调用 `engine.resetConversation()`，
native 侧 `reset_long_term_states()` 把 chat_msgs **整个清空**——
前两步的 Point/GameView 全丢；重写时模型只看一句
「错误：禁止使用 Python...」，既无代码上下文，又被 "Python" 这个 token 反向激活，
于是"违规→清空→失忆→更违规"死循环三次。

### 修复（对照 tinyharness 的"失败稿隔离"原则）
1. **native 新增检查点 + 回滚函数**（ai_chat.cpp）
   - `processUserPrompt()` 在压入 user 之前保存检查点：chat_msgs / current_position / g_decoded_prefix；
   - 新增 `rollbackFailedTurnNative()`：用 `llama_memory_seq_rm` 删除失败轮写进 KV 的 token，
     精确恢复到上一轮结束状态——**system + 已确认的 Point/GameView 完整保留**。
   - 与 `resetConversationNative()` 明确分工：后者仍用于「清空对话」按钮（彻底清）。
2. **引擎层**：InferenceEngine 新增 `rollbackFailedTurn()`，Impl 实现（不重新注入 system）。
3. **正面锚定重写指令**：LanguageGuard / CodeQualityGate 的 critique 全部去掉
   「禁止 Python/Pygame/Java」这类负面词（1.5B 对否定词无抵抗力，越禁越吐），
   改为直接给出目标语言第一行（Kotlin: `import android.os.Bundle`；Web: `<!DOCTYPE html>`；
   小程序: `<view>` + rpx）。重写指令末尾拼回 `basePrompt`，避免"继续上面的需求"指代错乱。
4. **三处打回统一回滚**：语言违规 / 敷衍生成 / 审查不通过，打回前都调 `rollbackFailedTurn()`，
   隔离失败稿，不让错误稿留在 KV 里污染下一稿。

### 版本与产物
- `versionCode 48` / `versionName 4.7`
- 产物：`AI编程助手-v4.7-上下文修复-arm64-release.apk`
- 日志：`[rollback] failed turn rolled back: history=N msgs, pos=M (system + confirmed code kept)`

---

## 第 36 章 v4.8 —— "审查通过的废码"四类漏网 + 内置 GitHub 规范范式

### 漏洞复盘（真机截图：三段全"审查通过"，实际编译不过）
1. 第1步 `class Snake`（普通类）里写 `paint = Paint()` + `postInvalidate()` —— 普通类没有该方法；
2. 第3步 MainActivity 调 `newGame()` —— 全文无 fun 定义；
3. `startGame()` 只有注释"启动游戏循环" —— 空壳方法；
4. Android 的 `<activity>` manifest 被塞进 ```html 代码块 —— 语言标记串台。
外加"第二问（业务层）…"分步标题只 1 行，没触发 ProseTrimmer 的 >2 行阈值，混进输出。

### 修复
**审查器 CodeReviewer 四类新规则：**
1. `extractClassBodies()` 提取 (类名, 父类, 类体)；类体用了 postInvalidate/Paint/onDraw
   但父类不是 View/SurfaceView 子类 → "非 View 类用 View API" 硬性打回。
2. `RE_FUN_DECL` 方法定义集合 vs `RE_FUN_CALL` 调用集合（排除系统 API/关键字白名单），
   差集 → "调用未定义方法" 打回。
3. 按花括号配对计算方法体，过滤注释/空行后为空 → "空方法体" 打回。
4. 代码块 `language` 标记与内容交叉校验：```html 里出现 `<activity>`/import android → "代码块标记错"。

**ProseTrimmer**：识别"第N步/第N问/业务层/代码如下"分步标题行，存在即强制折叠（不再受 >2 行阈值限制）。

**内置 GitHub 规范范式（离线 Few-Shot，App 无需联网）：**
联网核实 GitHub/Gist 上规范的游戏 View 实现（SurfaceView.Callback/Runnable + 独立 Thread + lockCanvas/postInvalidate），
把 Android 范例从"单 GameView 类"升级为 **GameView + MainActivity 双类范式**：
- Activity 用 `setContentView(GameView(this))` 直接挂载（不依赖分步生成时对不上的 R.id/R.layout）；
- onCreate 里 start()、onDestroy 里 stop()，都是真实方法调用；
- 明确规则：不编造方法、不留空壳、不 findViewById。
第三问分步模板同步写入这些约束。

### 版本与产物
- `versionCode 49` / `versionName 4.8`
- 产物：`AI编程助手-v4.8-废码审查-参考范式-arm64-release.apk`

---

## 第 37 章 v4.8.1 —— 修复"跑一会儿闪退"（shift 与回滚检查点位置错位）

### 根因（native 层崩溃，需多轮+打回才触发，故表现为"走了一会儿闪退"）
context 到 8192 时 `shift_context()` 丢弃前半段 KV、`current_position` 从 ~8000 降到 ~4000，
但 v4.7 的回滚检查点 `g_rollback_checkpoint_pos` 存的是 shift 前的绝对位置（~7800）。
本轮一旦被语言拦截/敷衍生成打回，`rollbackFailedTurnNative()` 把 `current_position` 设回 7800，
而 KV 实际只到 4000 → 后续在空洞 KV 上 `llama_decode` → native SIGSEGV 闪退。
需要连续多轮生成 + 至少一次打回才触发，正好符合"跑一会儿才崩"。

### 修复（三处，ai_chat.cpp）
1. **shift_context() 同步平移检查点**：n_discard 后 `g_rollback_checkpoint_pos -= n_discard`；
   若检查点落在被丢弃区间则清空标记失效。
2. **stop_generation_position 同步前移**：它同为绝对 KV 位置，shift 后不减会让生成预算凭空
   多出 n_discard token；声明前移到全局区以保证 shift_context 可见（修编译顺序）。
3. **rollbackFailedTurnNative() 加合法性防御**：若检查点 pos > 当前 pos（陈旧/已 shift），
   绝不把位置设回去，退化为「保留 chat_msgs 历史 + 清 KV 归零 + 空前缀触发整段重建」——
   system + 已确认的 Point/GameView 文本仍在，不失忆也不崩。
4. **兜底**：即使检查点失效走 full rebuild，arena 前缀被清空后下一轮自然 prefix MISMATCH 重建。

### 版本与产物
- `versionCode 50` / `versionName 4.8.1`
- 产物：`AI编程助手-v4.8.1-闪退修复-arm64-release.apk`
- 验证日志：`[shift] rollback checkpoint invalidated` 或 `[rollback] checkpoint pos X > current Y -> full rebuild`

---

## 第 38 章 v4.8.2 —— 闪退真根因（batch 中途 shift 越界）+ SurfaceView 官方规范 Few-Shot

### 闪退真根因（v4.8.1 那版没修到点子上）
v4.8.1 猜的是 rollback 检查点错位，实则真正崩溃点在这里：
`decode_tokens_in_batches()` 的 batch 循环里，当 `start_pos + i + n >= 8188` 时会
**在循环中调用 shift_context()**。shift 把 KV 前移了 n_discard，但循环后续 token 的
position 仍按旧 `start_pos+i+j` 计算 —— 与 KV 实际位置错位，`llama_decode` 在
越界/空洞位置读写 -> native SIGSEGV。触发条件是"对话累积到接近 8192 后又在增量 decode"，
所以表现为"走了一会儿才闪退"，与 rollback 无关。

### 修复（native，ai_chat.cpp）
1. `decode_tokens_in_batches()`：移除中途 shift，放不下直接 `return 2` 安全中止。
2. `processUserPrompt()`：增量 decode 前做容量预判
   `current_position + tokens >= 8188` 时强制整段重建（从头 decode），
   chat_msgs 里 system + 已确认代码都保留，只多一次 prefill，不丢上下文。
   （v4.8.1 的 rollback 检查点平移/stop_pos 同步修复一并保留，作为防御纵深。）

### Few-Shot 升级：Google 官方 SurfaceView 游戏架构
按用户建议，把 Android 范例从"普通 View + onDraw + postInvalidate"换成官方规范：
- SurfaceView + SurfaceHolder.Callback + Runnable；
- 独立 RenderThread 里 lockCanvas()/unlockCanvasAndPost() 绘制、Thread.sleep(16)；
- onTouchEvent 处理滑动方向；surfaceDestroyed 里 join() 停线程；
- Activity 只 setContentView(GameView(this))，不碰 XML id。
三连发第二问模板同步改为 SurfaceView 规范。
审查器适配：systemCalls 白名单加入 lockCanvas/unlockCanvasAndPost/addCallback/join/
drawColor 等系统 API；surfaceChanged 豁免空方法体检测（官方允许空实现）。

### 版本与产物
- `versionCode 51` / `versionName 4.8.2`
- 产物：`AI编程助手-v4.8.2-SurfaceView规范-闪退修复-arm64-release.apk`
- 日志：`[prompt] incremental would overflow KV ... -> full rebuild`（容量预判生效）

---

## 第 39 章 v4.9 —— 回退到 v4.6 稳定底座，仅保留 FewShot（闪退根治）

### 决策背景
v4.7 引入的 rollback 检查点机制，经 v4.8.1（检查点 shift 平移）、v4.8.2（batch 中途 shift 越界）
两次修复均未能止住闪退。既然两次围绕 rollback 的修复都失败，且无法连真机抓 logcat，
最稳妥的做法是**彻底移除整个 rollback 机制**，回到用户实际验证过稳定的 v4.6 native 底座，
只叠加用户要求的 few-shot 功能。

### 回退内容（native ai_chat.cpp）
- 删除 g_rollback_checkpoint_* 全局检查点变量；
- 删除 processUserPrompt() 中的检查点保存；
- 删除 rollbackFailedTurnNative() 整个 JNI 函数；
- shift_context() 恢复原始逻辑（不再平移检查点/stop_generation_position）。

**保留的两处纯防御性越界保护**（不涉及 rollback，防止长 few-shot prompt 撑爆 KV）：
- decode_tokens_in_batches() 中"batch 不放不下即安全中止，绝不中途 shift"；
- processUserPrompt() 中"增量路径容量预判，不够则整段重建"。

### Kotlin 层
- InferenceEngine.kt / InferenceEngineImpl.kt 删除 rollbackFailedTurn 接口、实现、external 声明；
- MainActivity 三处打回（语言违规/敷衍生成/审查不通过）改回 v4.6 行为：
  语言违规走 resetConversation 清 KV + 重新注入 system，其余直接 critique 重写。

### 完整保留的 FewShot / 审查功能（Kotlin 层，与 native 无关）
- DevMode.kt：Google 官方 SurfaceView + SurfaceHolder.Callback + RenderThread + onTouchEvent 双类范例；
- MainActivity stepTemplates 第二问 SurfaceView 模板、第三问挂载约束；
- CodeReviewer 系统 API 白名单（lockCanvas/unlockCanvasAndPost/addCallback/join 等）+ surfaceChanged 空实现豁免；
- ProseTrimmer 分步标题行强制折叠。

### 版本与产物
- `versionCode 52` / `versionName 4.9`
- 产物：`AI编程助手-v4.9-回退稳定版-保留FewShot-arm64-release.apk`
- 验证：源码与 native so 均无 rollback 业务符号；三连发/审查/few-shot 全部保留。

---

## 第 40 章 v4.9.1 —— 崩溃抓包诊断版（不猜了，直接拿堆栈）

### 为什么要这一版
v4.9 已把 native 回退到 v4.6 底座（无 rollback），只留 few-shot，用户仍闪退。
这证明闪退与 rollback 无关，且四次盲改均未命中。无 logcat 的情况下继续改代码 = 盲射。
本版**代码逻辑与 v4.9 完全相同**，唯一新增：崩溃自动抓包 + 重开自动回显。

### 两层捕获
1. **native 层**（ai_chat.cpp）：`JNI_OnLoad` 后由 Kotlin 调用 `setCrashLogPathNative()`，
   注册 SIGSEGV/SIGABRT/SIGBUS/SIGILL/SIGFPE 处理器；崩溃时用 `backtrace_symbols_fd`
   把信号名 + 符号化栈写进 `filesDir/crash_report.log`，再交还默认 handler。
2. **Java 层**（CrashReporter.kt）：`Thread.setDefaultUncaughtExceptionHandler` 捕获
   未捕获的 Java/Kotlin 异常，stack trace 追加进同一文件。

### 使用流程（重要）
1. 装本版（覆盖安装即可），正常跑直到闪退；
2. **重新打开 App**，会自动弹出「检测到上次崩溃」对话框，里面是完整堆栈；
3. 点对话框里的「复制堆栈」，粘贴发回 —— 有信号名和函数名/行号即可一次定位。

注：日志读过即清空，下次启动不会重复弹。native 栈依赖 so 未 strip（本版 CMake release
带 `-g` 且未 strip，backtrace 可符号化）。若弹出的是 JAVA CRASH，则直接是 Kotlin 栈。

### 版本与产物
- `versionCode 53` / `versionName 4.9.1`
- 产物：`AI编程助手-v4.9.1-崩溃抓包诊断-arm64-release.apk`

---

## 第 41 章 v4.9.2 —— 闪退根因根治（正则静态初始化崩溃）

### 抓到的真凶（用户回传的 JAVA CRASH 堆栈）
```
Caused by: java.util.regex.PatternSyntaxException: Syntax error in regexp pattern near index 9
\{[^{}]*}
  at com.android.icu.util.regex.PatternNative.compileImpl(Native Method)
  at java.util.regex.Pattern.compile(Pattern.java:921)
  at n1.f.<clinit>        ← CodeReviewer（R8 混淆后）
  ... 10 more
ExceptionInInitializerError at MainActivity.x → 类加载即崩
```

### 根因
`CodeReviewer.kt` 第 77 行（v4.8 引入）：
```kotlin
private val RE_EMPTY_BODY = Regex("""\{[^{}]*}""")   // 末尾 } 没转义
```
- **OpenJDK 的 `java.util.regex`** 对孤立的 `}` 宽容，当字面量处理 → 本地编译、单元测试、桌面 JVM 全部通过，发现不了；
- **Android API 28+ 的 `java.util.regex.Pattern` 底层换成 ICU 引擎**（`com.android.icu.util.regex.PatternNative`），它严格要求闭合花括号必须写成 `\}`；
- 该正则是 `object CodeReviewer` 的静态成员，在 `<clinit>` 里编译，PatternSyntaxException 包成 `ExceptionInInitializerError`，第一次走到审查逻辑加载类时崩溃 —— 这就是"走了一会儿才闪退"、且 v4.7/v4.8.1/v4.8.2/v4.9 四次 blind fix 全部无效的原因（根本不在 native / KV Cache）。

### 修复
```kotlin
private val RE_EMPTY_BODY = Regex("""\{[^{}]*\}""")   // 末尾 } → \}
```
一处字符改动，语义不变（仍匹配不含嵌套花括号的 `{}`）。已全量排查 app 下所有 `Regex(...)`，其余均无孤立花括号。

### 版本与产物
- `versionCode 54` / `versionName 4.9.2`
- 产物：`AI编程助手-v4.9.2-崩溃根治-arm64-release.apk`
- 说明：v4.9.2 逻辑与 v4.9.1 完全相同（native 已是 v4.6 稳定底座 + few-shot 全保留），唯一差异就是这处正则转义。安装覆盖即可，无需清数据。

---

## 第 42 章 v4.9.3 —— 面包屑诊断版（专治「崩溃但无日志」）

### 为什么又崩了、却没日志
v4.9.2 修掉正则后，程序第一次真正跑到 native 密集操作（加载模型/生成代码），
**底下一直存在的 native 崩溃才暴露出来**——之前它一直被更早的 Kotlin 正则崩溃挡在前面。
而抓包器有三个结构性盲区，导致这次什么也没留下：
1. Java handler 原来在第 35 行才装，第 29 行先触发 so 加载/引擎构造，崩在中间就抓不到；
2. native 的 `gpu_probe`（sigsetjmp/siglongjmp）用 `sigaction` 覆盖了 `native_crash_handler`，
   probe 恢复时若还原成 SIG_DFL，后续 native 崩溃无人捕获；
3. 若是系统级 OOM/LMK 杀进程，任何 handler 都不会触发；且旧版日志「读后即删」，看过一次就没了。

### 本版做了什么（目标：无论如何都留下线索）
1. **Java handler 最先装**：`install()` 第一行装 UncaughtExceptionHandler，再碰 so；并把完整 cause 链写进日志。
2. **修信号处理器冲突**：`gpu_probe_restore_handlers()` 恢复后重新安装诊断 handler；
   `native_crash_handler` 先写「信号名 + tombstone 标记」再写 backtrace，保证至少信号名能落盘。
3. **面包屑（breadcrumb）**：每到一个关键阶段立即 append 到 `crash_report.log`（带时间戳 + 内存快照）：
   - Kotlin 侧：`APP_START` → `KT_LOAD_MODEL_BEGIN/DONE` → `KT_GENERATION_BEGIN` → `KT_SEND_PROMPT` → `KT_GENERATION_DONE`
   - native 侧：`LOAD_MODEL_BEGIN` → `MODEL_FILE_LOADING/LOADED` → `DECODE_BEGIN` → `DECODE_OK/FAILED`
   - 重开后看日志里**最后一条面包屑**，就知道崩在加载模型的哪一步、还是生成的哪一次 decode。
4. **日志读后改名备份**：`crash_report.prev-<类型>-<时间戳>.log`，不再删除，避免丢失。

### 使用流程
1. 装本版覆盖安装；
2. 正常跑直到闪退；
3. 重新打开 App → 自动弹出「上次会话记录」，点「复制全部」发我；
   - 即使没弹窗（极端 OOM），也可让我教你用 `adb pull` 拉 `/data/data/com.minillama.aichat/files/crash_report.log*`。

### 【立即可以做的二分测试，不用装新包】
native 内置强制 CPU 开关：用文件管理器在手机 `Download` 目录新建一个**空文件** `minillama_cpu_only`（无扩展名），
然后重开 App 加载模型、生成代码：
- **不崩了** → 确定是 GPU/OpenCL（Adreno 驱动/显存）问题，方向是把卸载层数再调低或修 GPU 路径；
- **还崩** → 与 GPU 无关，看面包屑定位到具体 native 调用。
测完删除该文件即可恢复 GPU。

### 版本与产物
- `versionCode 55` / `versionName 4.9.3`
- 产物：`AI编程助手-v4.9.3-面包屑诊断-arm64-release.apk`

---

## 第 43 章 v4.9.4 —— JNI 异常隔离（抓到真凶后的根治）

### 用户回传的面包屑日志（决定性证据）
```
11:20:12 KT_LOAD_MODEL_DONE  availMB=3195     ← 模型加载成功
11:21:12 KT_GENERATION_DONE attempt=1 tokens=25   ← 第1稿 OK
11:21:25 KT_GENERATION_DONE attempt=2 tokens=140  ← 第2稿 OK
11:21:26 KT_SEND_PROMPT attempt=3 len=451          ← 第3稿发出（critique 重写稿）
   ... 之后 47 秒无任何 GENERATION_DONE，进程重启 ...
11:22:13 APP_START
11:22:13 CRASH_HANDLER_INSTALL_FAILED: UnsatisfiedLinkError
         No implementation found for setCrashLogPathNative   ← native 抓包从没装上！
```
关键读数：`availMB=2948 low=false` → **不是系统 OOM**。崩在第 3 稿 native 生成/解码阶段。

### 两个确定的根因
1. **native 抓包从未生效**：`System.loadLibrary("ai-chat")` 在 `InferenceEngineImpl.init{}` 的
   异步协程里，而 `installCrashHandler` 同步调用时 so 尚未加载 → `UnsatisfiedLinkError`，
   所以 v4.9.1~v4.9.3 的 native 崩溃一个都没抓到，「没日志」由此而来。
2. **C++ 异常穿透 JNI 边界杀进程**：所有 JNI 入口（load / processUserPrompt /
   generateNextToken / processSystemPrompt）都没有顶层 try-catch。第 3 稿 prompt 最长
   （451 字符 critique）、chat_msgs 历史累积最多，`common_tokenize` / Jinja render /
   `substr` 等抛出的 `std::out_of_range` / `bad_alloc` 直接穿出 JNI →
   ART `std::terminate` → 进程秒死、无 Java 日志、内存看起来还很充足。
   代码第 979 行注释早已记录过 substr 穿 JNI 崩进程的先例，只是只修了那一处。

### 修复
1. **JNI 顶层异常隔离宏**（ai_chat.cpp）：
   ```cpp
   #define JNI_TRY try {
   #define JNI_CATCH_RET(safe) } catch(const std::exception&e){ ...; return safe; } catch(...){ ...; return safe; }
   ```
   给 `load` / `processSystemPrompt` / `processUserPrompt` / `generateNextToken`
   四个高危 JNI 函数整体包上 try/catch，异常就地转安全返回值，绝不穿出 JNI。
   - load 异常 → 返回 1（加载失败，Kotlin 侧优雅提示，不再崩进程）
   - generateNextToken 异常 → 返回 nullptr（转成"停止生成"，走正常截断流程）
   - processUserPrompt 异常 → 返回 4（新错误码，Kotlin 当作生成失败处理）
2. **修 native 抓包时机**：`installCrashHandler` 先记下路径到 `pendingCrashLogPath`，
   `init{}` 里 `System.loadLibrary` + `init()` 成功后自动补装 `setCrashLogPathNative`。
   从本版起，若真发生 SIGSEGV，日志里会出现 `NATIVE CRASH` + tombstone 标记。

### 预期效果
- 第 3 稿即使再有 C++ 异常：被 JNI 边界拦下 → 本稿判失败/截断，**App 不再闪退**；
- 若仍闪退：native handler 已真正就位，日志会出现 `NATIVE CRASH`，可精确定位信号与栈。

### 版本与产物
- `versionCode 56` / `versionName 4.9.4`
- 产物：`AI编程助手-v4.9.4-JNI异常隔离-arm64-release.apk`
- 面包屑日志、CPU-only 开关（`/sdcard/Download/minillama_cpu_only`）全部保留。

---

## 第 44 章（v4.9.5）：并发生成导致 KV 踩踏——闪退的真正根源

### 决定性证据（v4.9.4 的 native 面包屑首次完整落盘）
用户回传的日志第一次带上了 `[native]` 阶段标记，从而锁定了真凶：

```
11:47:59 KT_SEND_PROMPT attempt=1 len=113  → 18 token DONE ✓
11:48:03 KT_SEND_PROMPT attempt=2 len=60   → 403 token DONE ✓
11:48:38 KT_SEND_PROMPT attempt=3 len=545  → 生成 56 token（无 DONE）
11:49:34 KT_GENERATION_BEGIN len=2          ← 第二条生成线插进来了！
         [native] DECOD                      ← 日志在此截断
```

关键点：**attempt=3 还没结束，`len=2` 的新一轮生成就启动了**。两条生成线同时
调用 native 的 `processUserPrompt` / `generateNextToken`，并发读写同一批全局变量
（`g_context` / `g_batch` / `g_sampler` / `current_position` / `chat_msgs`），而
这些状态**没有任何互斥保护** → KV 内存踩踏 → SIGSEGV。

这解释了此前所有反常现象：
- **无 Java 日志**：崩在 native 信号的瞬间，还没写进任何 handler；
- **内存充足（availMB 2700+，low=false）**：不是 OOM，是内存越界；
- **v4.9.4 的 JNI try-catch 无效**：SIGSEGV 是硬件信号，C++ 异常捕获管不着；
- **「走一会儿才闪退」**：要点停止键、再发一条新消息，才会触发并发；
- **日志被 30000 字节截断**：每 token 写 2 行 DECODE，403 token 就 800+ 行，
  把真正的崩溃标记挤出了对话框可见范围。

### 修复（三层防护）
1. **native 全局互斥锁 `g_generation_mutex`**：`load` / `processSystemPrompt` /
   `processUserPrompt` / `generateNextToken` / `resetConversationNative` / `unload`
   全部用 RAII 守卫 `GenLockGuard` 串行化，任一时刻只有一条生成线能操作 KV。
   这是根治——即便上层并发，也不会内存踩踏。
2. **native 停止标志 `g_cancel_generation` + JNI `requestCancelNative()`**：
   Kotlin 点「停止」时立即置位，`generateNextToken` 在下一个 token 边界退出；
   `sendPrompt` 启动新生成前也先停旧线。Kotlin 侧 `InferenceEngine.requestCancel()`
   同时置位 Kotlin 与 native 标志。
3. **面包屑节流**：DECODE 由逐 token 2 行改为每 32 token 1 行（`DECODE_TICK`），
   失败仍必记（`DECODE_FAILED`）。日志不再爆炸，下次崩溃能看到真正的 `NATIVE CRASH`。

### 版本与产物
- `versionCode 57` / `versionName 4.9.5`
- 产物：`AI编程助手-v4.9.5-并发根治-arm64-release.apk`
- 安装覆盖即可，无需清数据。这次是**有日志铁证支撑的定点修复**，不再是盲改。

---

## 第 45 章（v4.9.6）：默认改 CPU —— GPU 路径真机确诊

### 决定性证据（用户实机截图 + 日志对照）
- **CPU 模式**（GPU 层数 `0(CPU)`、后端 `CPU（已放置强制 CPU 文件）`）：
  "你好"、贪吃蛇三连发、**1705 tokens / 3 稿重写全部跑完，显示"模型就绪"，不崩**。
- **GPU 模式**（日志 `KT_LOAD_MODEL_BEGIN ... gpu=20`，加载仅 3 秒）：
  `KT_SET_SYSTEM_PROMPT` 后 8 秒进程就没了，**连 GENERATION_BEGIN 都没有**，
  无任何 `NATIVE CRASH` / `JAVA CRASH` 标记，`availMB` 充足。

### 结论
- 崩的是 **20 层 GPU 路径**，且崩在 `processSystemPrompt` 解码超长 few-shot
  system prompt（DevMode.kt 约 9KB，Android 模式含整段 SurfaceView 范例）阶段。
  GPU 驱动在该阶段触发系统级保护（SIGKILL，不可捕获，故无堆栈）。
- **0 层 CPU 稳定**。此前"20 层完美"是在无 few-shot 的简单版本测得；v4.9 加入
  超长范例后 GPU 扛不住。并发锁 / JNI 异常隔离 / stop 标志均非本问题根因，全部保留。

### 修复
1. **默认 GPU 层数改为 0（CPU）**：`gpuLayerIndex` 默认指向档位数组里的 `0`。
   `gpuLayerOptions = intArrayOf(20, 16, 12, 0)`，index 3 = 0 层。开箱即用不崩。
2. **GPU 档位保留可切**：用户点「GPU层数」按钮仍可切到 20/16/12（想快但自担风险）。
3. **抓系统日志兜底**：`CrashReporter.install()` 启动时执行 `logcat -d -t 800 *:E`，
   过滤 FATAL/tombstone/Killing/lowmemorykiller/ANR/SIGSEGV 等致命行写入崩溃日志顶部。
   若将来仍被系统杀，重开后复制日志即可看到内核/系统给出的真正原因。
   （注意：普通 app 读全局 logcat 受 Android 权限限制，能读到多少取决于 ROM；读不到会如实标注。）

### 版本与产物
- `versionCode 58` / `versionName 4.9.6`
- 产物：`AI编程助手-v4.9.6-默认CPU稳定-arm64-release.apk`
- 安装覆盖即可，无需清数据。默认 CPU 稳定；想用 GPU 加速请手动点「GPU层数」按钮切换。

---

## 第 46 章（v4.9.7）：审查分级降噪，终结"审查死循环"

### 现象
默认 CPU 版已稳定不再闪退，但实机截图暴露新问题：模型明明写了 `data class Point(...)`，
审查器仍报"Point 未定义"；`onDraw`/`move` 只有注释占位就被反复打回，3 稿用完吐出一堆
编译不过的废码，顶部挂着"请勿直接使用"。用户描述"一直这样"。

### 两个独立根因
1. **硬误判**：`CodeReviewer` 的"调用未定义方法"规则只把 `fun xxx()` 收进 declared，
   `class`/`data class`/`enum class` 的构造调用（如 `Point(...)`）不在其中 → 被当成
   "未定义方法"冤枉。虽然另有"未定义类型"规则认 `data class Point`，但构造调用那条照样报。
2. **打回机制反噬**：1.5B 模型对"空方法体/未定义方法/构造写法"这类结构性瑕疵反复改不好，
   "不合格就打回重写"导致 critique 越堆越长、prompt 越来越长，模型被长文本淹没，越写越敷衍。

### 修复
- **修误判**：declared 集合并入所有 `class`/`data class`/`enum class` 声明名，构造调用不再算未定义方法。
- **问题分级**：`CodeIssue` 新增 `blocker: Boolean`（默认 true）。
  - 致命 blocker（仍打回）：输出截断、无完整代码块、输出过短、缺关键结构、围栏未闭合、
    代码块标记错（语言串台）、Java 语法混入、废弃 API、主线程死循环。
  - 警告 warning（放过+提示）：Point 未定义、未定义方法、空方法体、Activity/View 混淆、
    缺 onCreate、主线程阻塞、View 未挂载、非 View 类用 View API，以及 Web/小程序端各类串台瑕疵。
  - 可机械修正（invalidate→postInvalidate）仍视为通过并兜底改名。
- **展示降级**：`passedHard` 改为"只看 blocker"。仅有 warning 时照常展示代码，顶部加一条
  ℹ️ 静态审查提示让用户自行核对，不再挂"请勿直接使用"；打回 critique 只念 blocker，不念 warning。

### 版本与产物
- `versionCode 59` / `versionName 4.9.7`
- 产物：`AI编程助手-v4.9.7-审查分级降噪-arm64-release.apk`
- 覆盖安装即可，无需清数据。默认仍是 CPU 稳定配置。

---

## 第 47 章（v4.9.8）：修掉 Point / SurfaceView / catch 误报

### 现象
v4.9.7 实机截图确认审查死循环已根治（三稿都"审查通过（第 1 稿）"、CPU 14~21 tps），
但顶部警告仍报"未定义类型 Point""调用了 Point、SurfaceView、catch 等函数"——
而这些代码里明明有 `data class Point(val x:Int, val y:Int)` 和 `SurfaceView` 继承。

### 根因
v4.9.7 的白名单用 `RE_CLASS_DECL` 收集类名，但该正则要求类体紧跟 `{`——
单行 `data class Point(...)` 没有 `{`，直接漏收。同时：
- `SurfaceView(context)` 出现在继承链（RE_CLASS_DECL 的 group 2），也没进白名单；
- `catch (...)` 是 Kotlin 关键字，被"调用未定义方法"正则 `(?<![.\w])(\w+)\s*\(` 误抓。

### 修复
- 新增 `RE_TYPE_DECL`：宽松提取类型名，不要求类体 `{`，覆盖 data/enum/sealed/open/abstract/inner class 与 object/interface。
- 继承链里的所有大写类型名（SurfaceView/SurfaceHolder/Callback/Runnable 等）纳入白名单。
- Kotlin 关键字（catch/try/finally/is/as/in 等）纳入排除集。
- `RE_POINT_DEF` 增加识别 `import android.graphics.Point`。
- 静态自检通过：模拟截图代码后，误抓调用清单为空。

### 版本与产物
- `versionCode 60` / `versionName 4.9.8`
- 产物：`AI编程助手-v4.9.8-误报修正-arm64-release.apk`
- 覆盖安装即可，无需清数据。默认仍是 CPU 稳定配置。

---

## 第 48 章（v4.9.9）：代码质量三修 —— 幻觉 Import / stop() 补全 / SDK 白名单

用户反馈：架构（SurfaceView + 独立渲染线程）已完美，但三个细节导致无法直接编译。逐条定点修复。

### 1. 清理幻觉 Import（`PromptLeakSanitizer.cleanHallucinatedImports`）
- 现象：模型输出 `import kotlin.data.reactive.BuilderFactory` —— 一个根本不存在的包，直接编译报 Unresolved reference。
- 修复：清洗链首环新增 import 清理，接入 `MainActivity` 清洗链（洗提示词泄露 → 删幻觉 import → 折叠废话）。
- 策略保守，避免误删真实依赖：
  - `kotlin.*` 严格校验：第二段必须是标准库真实子包（collections/io/math/text/coroutines…），否则删除；
  - 第二段大写开头视为顶层类（`kotlin.String`），放行；
  - 明确幻觉前缀黑名单（kotlin.data / kotlin.reactive / kotlin.rx…）命中即删；
  - 其它根包（java / android / androidx / kotlinx / com / org）一律保留。
- 静态自检：`kotlin.data.reactive` 删；`kotlin.String`/`kotlin.collections.ArrayList`/`android.graphics.Canvas`/`kotlinx.coroutines.launch` 全保留。

### 2. 自动补全 `stop()`（`CodeReviewer.injectStopMethod`）
- 现象：Activity 的 `onDestroy` 调 `gameView.stop()`，但渲染 View 类忘写 `fun stop()` —— 1.5B 高频漏写。
- 修复：并入 `applyMechanicalFixes`（唯一允许机械修正处）。当检测到 `.stop()` 调用 + 存在 `var running` 循环标志 + 没有任何 `fun stop()` 定义时，在含 `running` 的类体闭合 `}` 前注入 `fun stop() { running = false }`。
- 纯增量补全，不改已有代码语义；已有 stop() 定义则完全不动。

### 3. 审查器 SDK 白名单（`CodeReviewer.SDK_BUILTIN_CLASSES`）
- 现象：`IllegalArgumentException(...)`、`Activity(...)`、`Canvas(...)` 被报"调用未定义方法" —— 全是 java/kotlin/android 平台内置类。
- 修复：新增 SDK 内置类大集合（java.lang/util、kotlin 标准库、android/androidx 常用类 + 常见 override 方法），并把代码里 `import` 进来的类名末段一并纳入"已定义符号"。
- 效果：平台类与已 import 的类不再误报，只剩真正自定义的未定义调用（仍为 warning 不阻挡）。

### 验证与交付
- 三项逻辑均通过静态自检（模拟截图真实代码）。
- `versionCode 61` / `versionName 4.9.9`
- 产物：`AI编程助手-v4.9.9-代码质量三修-arm64-release.apk`
- 覆盖安装即可，无需清数据。默认仍是 CPU 稳定配置。
- **范围说明**：本次修的是"App 后处理能自动修/自动不误报"的部分；模型生成的代码业务逻辑正确性（如蛇身移动算法）仍受 1.5B 能力限制，不在 App 层修复范围。

---

## 第 49 章（v5.0）：第3步提示词对齐 + 恢复 Qwen3 思考关闭

用户换用 MiniCPM5-2.6B 后：Point → GameView 两步正常（4.1 t/s、审查通过），但第3步 MainActivity 连续 3 稿只吐纯文本解释、无代码块，被敷衍生成硬闸拦截。另有 Qwen3-4B 之前思考模式耗尽 token 的问题。两项一并修复。

### 1. 第3步模板与 few-shot 对齐（`MainActivity.stepTemplates[2]`）
- 根因：System Prompt 的 MainActivity few-shot 明确写「SurfaceView 通过 Callback 自己管理 start/stop，Activity 里**不需要**调用」；但第3步模板却要求 `gameView.start()` / `onDestroy 里 gameView.stop()`——**两处指令直接打架**。再加一堆"严禁 findViewById / 严禁 R.layout / 严禁编造方法 / 严禁空方法体"负面指令，小模型（2.6B/1.5B）被淹没，最后只吐解释文字不出代码。
- 这与模型无关：1.5B/2.6B/4B 换谁都会卡在第3步。
- 修复：Activity 只需 `super.onCreate` + `gameView = GameView(this)` + `setContentView(gameView)`；明确告诉模型"SurfaceView 自管理线程、Activity 不应调 start/stop"；删除全部"严禁"负面指令，改为正面强指令"第一行就写 ```kotlin、代码后不写解释"。
- 效果：第3步与第2步的 few-shot 架构一致，模型不再纠结不存在的方法，能像第2步一样直接出码。

### 2. 恢复 Qwen3 思考模式关闭（`ai_chat.cpp::render_conversation`）
- 历史：v3.2 曾加 `enable_thinking=false` 修复 Qwen3-4B 死循环，v3.3 为 Qwen2.5-Coder 删除。用户换回 4B 后该开关缺失，模型在 `<think>` 里烧光 token 预算（截图：1697 tokens 却只吐 2 行代码）。
- 修复：在 `common_chat_templates_inputs` 上双写——`inputs.enable_thinking = false`（struct 字段）+ `inputs.chat_template_kwargs["enable_thinking"] = "false"`（Qwen3 官方模板检查 `enable_thinking is defined and enable_thinking is false`，kwargs 值经 json::parse 故传布尔字面量）。
- 兼容性：Qwen2.5-Coder / MiniCPM 模板无 thinking 分支，该设置对它们零副作用；jinja 失败回退到 legacy 路径时该字段被忽略，不影响原行为。

### 验证与交付
- 静态检查：第3步模板无 start/stop 冲突、native 双写字段正确。
- `versionCode 62` / `versionName 5.0`
- 产物：`AI编程助手-v5.0-提示词对齐+思考关闭-arm64-release.apk`
- 覆盖安装即可，无需清数据。默认仍是 CPU 稳定配置。
- 建议：日常写代码继续用 Qwen2.5-Coder-1.5B（快、稳）；Qwen3-4B 现在能正常出码但 CPU 约 2.8 t/s，仅在对代码质量有更高要求且能接受慢速时使用。

---

## 第 50 章（v5.1）：三步模板加固——自带类型定义 / 禁止空壳 / 不碰 private

用户换用 Qwen2.5-Coder-3B（Q4_K_M / CPU）后，三步流程能跑通、生成代码量也够，但暴露三个"提示词层面"的顽疾，审查器虽检测到了（Point 未定义、moveSnake 空方法体、调用未定义方法）却都只是 warning，最终仍显示"审查通过"。本次只改三步模板，不动审查器。

### 1. 第1步被 few-shot 带偏
- 现象：第1步只要求生成 `data class Point`，模型却照抄 System Prompt 里的 GameView 范例，输出整坨 SurfaceView 代码，Point 始终没单独产出。
- 修复：第1步模板明确"本步只输出一个代码块、内容只有 data class Point"，并直接点明"System Prompt 中的 GameView 范例是后两步才用的参考，本步不要照抄"，正面压制范例干扰。

### 2. 第2步不自带 Point、方法留空壳
- 现象：GameView 里用了 `mutableListOf<Point>()` 却没定义 Point；`moveSnake` 只有一行 `// Implement logic...` 注释占位，审查器判 warning 放行。
- 修复：第2步模板强制"代码块开头原样带上 `data class Point(val x: Int, val y: Int)`，让本步单独可编译"；并给出正面实现要求——moveSnake 要真的 `snake.add(0, Point(nx, ny))` 再删尾节点、绘制函数必须真调 `canvas.drawXXX`，禁止只写注释/TODO。

### 3. 第3步画蛇添足访问 private
- 现象：MainActivity 生成 `GameView(this).apply { this.dataClassInstance = exampleData }`，但 `dataClassInstance` 是 GameView 的 private 字段，编译不过。
- 修复：第3步模板明确"onCreate 只做两件事：super.onCreate + setContentView(GameView(this))"，并点名禁止 `.apply { ... }` / 给 GameView 设属性 / 声明 dataClassInstance，说明访问 private 字段会编译失败。

### 验证与交付
- 静态检查：三步模板各自自包含、无 start/stop 冲突、第2步自带 Point、第3步不访问内部字段。
- `versionCode 63` / `versionName 5.1`
- 产物：`AI编程助手-v5.1-三步模板加固-arm64-release.apk`
- 覆盖安装即可，无需清数据。默认仍是 CPU 稳定配置，思考关闭、审查分级等前期修复全部保留。
- 范围说明：本次修的是"让模型更可能一次生成可编译代码"的提示词层面；3B/1.5B 对业务逻辑细节（如蛇的移动/碰撞算法）的能力上限仍受模型规模限制。

---

## 第 51 章（v5.2）：界面可读性三修——气泡配色 / 代码分段 / 标题版本号

用户截图反馈四个点：生成代码有问题、气泡字体太淡、内容挤在一起要分段、标题栏不知道装的哪版。

### 1. 字体颜色太淡（`MessageAdapter`）
- 根因：布局里助手气泡本来设了黑字，但 `onBindViewHolder` 把**所有非错误消息**无条件覆盖成 `R.color.white`——用户气泡蓝底白字没问题，助手气泡浅紫底 + 白字对比度极低，这就是"看不清"的直接原因。
- 修复：按气泡类型分色——用户气泡白字不变，助手气泡改深色 `#1A1A1A`，错误提示红字保留。

### 2. 需要分段 → 已实现代码块分段渲染
- 实现 `formatContent()`：``` 围栏行替换成带语言名的分隔线（如 `▾ 代码（kotlin） ──────────`），块与说明文字之间自动空行；代码块内容用等宽字体 + 淡灰背景 span。无代码块的普通文本零开销原样返回。
- 未闭合的代码块（模型截断）也照样加样式。

### 3. 标题栏加版本号
- `activity_main.xml` 标题 TextView 加 `id/title_tv`，`onCreate` 里拼 `app_name + " v" + versionName`（经 PackageManager 读取，不依赖 BuildConfig 开关）。

### 4. 截图代码审查结论（该稿为分步关闭下的单次生成，Qwen2.5-Coder-3B）
- 幻觉 import：`android.widget.RemoteControlCompat`（不存在，清洗器白名单外的捏造包暂不覆盖 android.widget.*）；
- `class SnakeGame : SurfaceView()`：构造没传 Context、没实现 Callback/Runnable、无渲染线程；
- `Point` 未定义、`directionLocker = object { ... }` 与 `init { setLayoutParams(LayoutParams()) } // placeholder` 空壳占位；
- 代码块后缀英文废话未被折叠（该稿围栏标记/清洗时机有缺口，待后续版本处理）；
- 结论：建议此类游戏需求保持**分步开关打开**走三步拆解，单次生成对 3B 仍是"出一个能编译的骨架"都难的场景。

### 验证与交付
- `versionCode 64` / `versionName 5.2`
- 产物：`AI编程助手-v5.2-界面可读性优化-arm64-release.apk`
- 覆盖安装即可，覆盖后标题栏显示"AI编程助手 v5.2"即可确认装对。

---

## 第 52 章（v5.3）：审查分级升级——编译错误级问题升回 blocker

v4.9.7 为防止 1.5B 反复改不好而把一批问题降为 warning；用户换 3B 模型后，warning 放行的"未定义类型/空方法体"多次把不可编译的代码当成"审查通过"交给用户。本次把**编译错误级**问题升回 blocker（打回重写，最多 3 稿，稿数用尽顶部标注「未通过」并照实展示，不会死循环）。

### 升级为 blocker 的 5 类问题
| 问题 | 典型实例 | 依据 |
|---|---|---|
| 未定义类型 | 用了 Point 却没有 data class Point | 编译不过 |
| 空方法体 | moveSnake() 只有一行注释占位 | 核心逻辑缺失（surfaceChanged 保留豁免） |
| 调用未定义方法 | 调了 newGame() 全文无定义 | 编译不过（白名单补全后误报可控） |
| Pair 传参（新增） | mutableListOf<Point>(1 to 10) | Point(val x, val y) 收不了 Pair，编译不过 |
| 未定义变量（新增） | when (eventACTION)，eventACTION 从未声明 | 编译不过 |

### 防误报配套（避免 v4.9.7 之前的冤枉打回回潮）
- 「调用未定义方法」白名单大幅扩充：Kotlin 标准库集合/字符串/数值方法、Canvas/Paint/View 常用 API 全部豁免；成员访问（xxx.yyy）与类构造（类型名调用）本来就不在此规则的射程内。
- 「未定义变量」为保守实现：先剥离字符串字面量与注释再扫描；声明收集覆盖 val/var、解构声明（含 for/lambda 解构）、函数与类构造/次构造参数、lambda 显式参数；成员访问、函数调用、类型标注位、隐式接收者属性（context/holder/intent 等）全部豁免；只查长度≥3 的小写开头标识符。宁可漏报，不可误报。
- 「Pair 传参」只在 data class 名字后紧跟的参数段里出现 ` to ` 才报，直接构造与泛型列表两种形态都覆盖。

### 验证与交付
- `versionCode 65` / `versionName 5.3`
- 产物：`AI编程助手-v5.3-编译错误拦截-arm64-release.apk`
- 覆盖安装即可。打回提示词（buildCritique）同步加了三条硬性要求：类型必须自带定义、data class 用标量参数、方法必须真实实现。
- 遗留：第 51 章提到的"代码块后缀英文废话未被折叠"的清洗时机缺口仍未处理，下一版再说。

---

## 第 53 章（v5.4）：审查误报修复 + 布局调整

### 1. v5.3 审查误报根因与修复（CodeReviewer.undefinedVariables）
- 现象：v5.3 首跑即"已用完 3 稿仍未通过审查"，理由是"未定义变量：使用了 class、val、import、object..."——把声明关键字当成了未定义变量，几乎每稿都被冤枉打回。
- 根因：`DECL_KEYWORDS`（val/var/fun/class/object/import/package 等）只用于豁免"紧跟在关键字后面的名字"，而关键字**自身**也是小写长词，没进 `NON_VAR_WORDS` 豁免表，被逐词扫描当成了变量。
- 修复：逐词扫描时同时对照 `DECL_KEYWORDS ∪ NON_VAR_WORDS`，关键字自身一律跳过。一行修复，其余保守检测逻辑不变。

### 2. 布局调整（activity_main.xml + MainActivity）
- GPU 层数按钮上移：从"加载/退出/层数"三键行拆出，单独一行紧跟功能开关栏，按钮文字去掉"（上限20）"字样（上限仍然锁死 20，只是不再显示）。
- 加载模型 / 退出模型下移：移到模型信息（gguf 状态卡）后面、对话区上方，先看模型信息再操作加载/退出，动线更顺。
- 按钮功能、id 全部不变，纯位置调整。

### 验证与交付
- `versionCode 66` / `versionName 5.4`
- 产物：`AI编程助手-v5.4-审查误报修复+布局调整-arm64-release.apk`
- 覆盖安装即可。装完标题显示 v5.4；分步生成三步流程应不再出现"未定义变量：class/val/import"式打回。

---

## 第 54 章（v5.5）：后端显示如实化 + 按钮/布局再调整 + 跨步审查上下文

### 1. 为什么"GPU层数 0(CPU)"时后端仍显示 GPU？
- 原因：`gpuBackendStatus()` 返回的是**计算后端库**的加载状态（OpenCL/CLBlast 库已编译进 so 且成功初始化），它不等于"矩阵运算在 GPU 上"。0 层卸载时所有权重矩阵都在 CPU，只是少量算子可能仍走 OpenCL，所以旧文案"后端：GPU (OpenCL)"有误导。
- 修复：显示按卸载层数如实标注——0 层显示"CPU（GPU卸载 0 层；OpenCL 库虽在，仅少量算子走 GPU）"，>0 层显示"GPU (OpenCL) · 卸载 N 层 · <后端状态>"。

### 2. 布局按用户标注调整
- GPU 层数按钮与分步/搜索开关放同一行，**固定在最右边**（用弹性 Space 推右）。
- 加载模型/退出模型**合并为一个按钮**：未装载显示"加载模型"（点击打开文件选择器），已装载显示"退出模型"（点击卸载并复位）；位置在模型名称信息框的**最右边**，与信息框同行。

### 3. 跨步审查上下文（修复第 3 步被误判打回）
- 现象隐患：分步第 3 步的 MainActivity 调用第 2 步生成的 `GameView(this)`，审查器只看本稿代码，会判"调用未定义方法 GameView"（blocker）→ 冤枉打回 3 稿。
- 修复：`CodeReviewer.review()` 新增 `priorCode` 参数；分步第 2/3 步把本任务前面已通过的助手输出传入，其类型/函数/val/var 声明全部视为已知（同包跨文件引用合法）。Point 检查同样参照 priorCode。

### 4. 截图代码解读（为什么第 1 步生成了 MainActivity）
- 第 1 步只被要求输出 `data class Point`，但 2.6B 模型不守规矩，附带生成了引用 `GameView` 的 MainActivity——GameView 在第 2 步才该出现，本稿内确实未定义，审查器拦截**是正确行为**（避免把缝合代码定稿），随后会带意见重写。模型听话程度受规模限制，属已知能力边界。

### 验证与交付
- `versionCode 67` / `versionName 5.5`
- 产物：`AI编程助手-v5.5-后端显示+按钮合一+跨步审查上下文-arm64-release.apk`
- 覆盖安装即可。标题显示 v5.5；加载模型后按钮变"退出模型"，卸载后复原"加载模型"。

---

## 第 55 章（v5.6）：关键字豁免表补全——消除 finally/until 误报

### 现象（v5.5 真机截图）
第 1/3 步第 2 稿被拦，理由出现"未定义变量：使用了 until、tailList、finally"——finally/until/downTo 是 Kotlin 关键字，根本不可能是变量，被逐词扫描误报了。

### 根因与修复（CodeReviewer）
- `NON_VAR_WORDS` 豁免表只收录了部分关键字，对照 Kotlin 完整关键字清单系统性补全：
  - 硬关键字补 break/continue/typeof（class/val/fun 等在 v5.4 已通过 DECL_KEYWORDS 联查覆盖，本版也并入豁免表双保险）；
  - 软关键字补 finally/where/constructor；
  - 修饰符关键字补 actual/expect/external/final/reified/crossinline/noinline/annotation/tailrec；
  - 区间关键字补 until/downTo/step（`0 until n`、`n downTo 0` 高频）；
  - 保留 enum（enum class 写法高频）。
- 刻意不豁免 file/param/property/receiver/delegate——它们同时也是常见变量名，真未声明时应当报错。
- 标准库顶层工厂/协程函数补进「调用未定义方法」白名单：mapOf/setOf/mutableSetOf/mutableMapOf/emptyList/emptySet/emptyMap/listOfNotNull/各基本类型 Array 工厂/hashSetOf/hashMapOf/linkedMapOf/runCatching/yield/ensureActive/check/measureTimeMillis 等。
- IMPLICIT_MEMBERS 补 surfaceHolder/isFocused/hasFocus/isAttachedToWindow/windowToken。

### 关于截图里的 tailList / 未定义类型 Point
- tailList：若该稿确实从未 val/var 声明过，属真实错误，拦截正确（关键字补全后它仍会被拦，这是本检测的价值所在）。
- 未定义类型 Point：该稿用了 Point 却没带 data class Point 定义（第 1 步要求自带定义），拦截正确，打回时批评意见会要求补上。

### 验证与交付
- `versionCode 68` / `versionName 5.6`
- 产物：`AI编程助手-v5.6-关键字豁免补全-arm64-release.apk`
- 覆盖安装即可。

---

## 第 56 章（v5.7）：分步第 1 步行数闸放宽——修复"越守规矩越被打回"

### 现象（v5.6 真机截图）
分步第 1/3 步连续 3 稿全被拦："敷衍生成已拦截：代码块只有 4 行代码（少于 5 行）"，步骤卡死在"第 1/3 步未通过审查"。速度还逐稿衰减（12.3 → 1.5 → 0.3 token/s）。

### 根因
自相矛盾：第 1 步模板要求"只输出一个代码块，内容就是 data class Point"（本该 1~2 行），而敷衍生成硬闸要求代码块 ≥5 行。模型守规矩输出短代码 → 被行数闸打回 → 批评意见又说"写完整"→ 模型更迷茫，越改越短。

### 修复
- `CodeQualityGate.check()` 新增 `minLines`（默认 5）与 `stepHint` 参数；
- 分步第 1 步（`stepOn && stepStage == 1`）传 `minLines = 1`，并附步骤说明："本步只输出这一小段代码，行数少是正常的，不要凑行数、不要添加本步之外的类或函数"；
- 其余场景行为不变。第 2/3 步仍按 ≥5 行把关。

### 验证与交付
- `versionCode 69` / `versionName 5.7`
- 产物：`AI编程助手-v5.7-分步第1步行数闸放宽-arm64-release.apk`
- 覆盖安装即可。重发"制作一款贪吃蛇游戏"，第 1 步应能以一行的 data class Point 通过并进入第 2 步。

---

## 第 57 章（v5.8）：暗黑模式配色 + 包根误报修复

### 1. 暗黑模式配色不协调（用户截图反馈）
- 根因：v5.2 起界面颜色大量写死浅色值——助手气泡 #E5E5EA、模型信息框 #F5F5F5、步骤条 #EEF3FF、状态绿 #2E7D32、代码块背景 10% 黑——主题本身是 Material3.DayNight 会跟随系统变深，但这些写死值在暗色背景上发白发刺眼，错误红字也过暗。
- 修复：全部颜色资源化，同名色在 values-night 提供深色变体，系统切深色模式时自动生效：
  - 气泡：助手气泡深灰 #2A2A2E、文字浅灰 #E3E2E6、代码块底 18% 白；
  - 模型信息框 #1F1F22 / 文字 #B8B8BC；步骤条 #232735 / 文字 #A9BCDD；
  - 状态绿改 #81C784，错误红改 #FF8A80（暗底可读）；用户蓝气泡与白字两种模式通用。
- 改动文件：colors.xml / values-night/colors.xml（新增）/ bg_assistant_message / bg_user_message / activity_main.xml / item_message_assistant.xml / MessageAdapter（常量改资源取色）。

### 2. "未定义变量 android"误报（v5.7 真机截图实证）
- 根因：`android.graphics.RectF(...)`、`java.util.X` 这类全限定名，逐词扫描把包根（android/java/kotlinx/com…）当成了变量名。
- 修复：NON_VAR_WORDS 补全包根 android/androidx/java/javax/kotlin/kotlinx/com/org/net/io/sun/cn/me/dev。

### 3. 截图流程解读
第 2/3 步两稿被拦（调用未定义方法 addFood / 未定义变量 foodPaint）均属实：该稿确实没定义就用了；批评意见回传后模型在下一稿补上了 fun addFood() 定义——审查→打回→改好→通过的闭环在正常工作。

### 验证与交付
- `versionCode 70` / `versionName 5.8`
- 产物：`AI编程助手-v5.8-暗黑模式配色+包根误报修复-arm64-release.apk`
- 覆盖安装即可。系统深色模式下界面应整体协调；浅色模式观感不变。

---

## 第 58 章（v5.9）：引擎状态卡死修复——"User prompt discarded due to: ProcessingUserPrompt"

### 现象（v5.8 真机截图）
分步第 2 步点「下一步」后报"生成出错：User prompt discarded due to: ProcessingUserPrompt"，且**清空对话后重发立即报同样错误**，整个会话废掉，只能重新加载模型。

### 根因（引擎状态机漏洞，两个叠加）
1. **状态卡死（主因）**：native `process_user_prompt` 失败返回非 0 时，Kotlin `sendUserPrompt` 直接 `return@flow`，**没有把状态拨回 ModelReady**——状态永远停在 ProcessingUserPrompt。之后每次 sendUserPrompt 的前置检查 `check(state is ModelReady)` 都抛 IllegalStateException；`reset`/清空对话不经过状态机，无法自愈，只有重载模型能解锁。这解释了"清空后重发还是同样的错"。
2. **停止标志不复位（连带）**：`_cancelGeneration` 只在 loadModel 时复位为 false。点过一次「停止」后它一直为 true，下一轮 `while(!_cancelGeneration)` 直接跳过 → 静默 0 token 结束。

### 修复
- `InferenceEngineImpl.sendUserPrompt`：
  - 进入时复位 `_cancelGeneration = false`（每轮生成前清上一轮停止标志）；
  - `processUserPrompt` 返回非 0 时，先 `_state.value = ModelReady` 再 return（失败自愈，不再卡死整个会话）。
- `MainActivity.runGeneration`：sendUserPrompt 抛 "discarded" 类 IllegalStateException 时，等待 400ms 重试一次——覆盖「上一条生成线的取消收尾（native 锁释放 + 状态复位）尚未跑完」的瞬时竞态；仍失败才向上展示。

### 验证与交付
- `versionCode 71` / `versionName 5.9`
- 产物：`AI编程助手-v5.9-引擎状态卡死修复-arm64-release.apk`
- 覆盖安装即可。验证：随便跑一轮分步生成，点一次停止后再发送，应正常出字；即使某步失败，后续步骤/重发也不应再出现 "discarded due to"。
- 暗黑模式配色（v5.8）经截图确认已生效，本轮未改动界面。

---

## 第 59 章（v6.0）：「继续」语义修复 + 无围栏 watchdog + until 误报修复

### 现象（v5.9 真机截图三轮）
- 第 2/3 步连续 3 稿"敷衍生成已拦截：输出中没有 Markdown 代码块"，点「继续」重发还是失败，最后"模型输出截断"；
- 顶栏一度显示"第 1/3 步未通过审查"，与已通过的第 1 步矛盾；
- 第 2 步第 1 稿（有代码）被拦理由出现"调用了 MoveSnake、until 等函数"——until 是关键字。

### 根因与修复
1. **「继续」被当成新任务（MainActivity.onSend）**：分步开关打开时，用户输入"继续"会走新需求路径——stepTask 被覆盖成"继续"、stepStage 重置 0→1，模型收到「继续+第一问（只生成 Point）」。而历史里 Point 已存在，模型自然只输出解释不输出代码 → 3 稿全被敷衍闸拦截、顶栏退回"第 1/3 步"、任务上下文丢失。修复：分步进行中（stepTask 非空）收到模糊追问（IntentRouter 新增 isVagueFollowUp，"继续/接着写/下一步"等）→ 沿用原 stepTask 重试**当前步**，不重置任何状态。
2. **纯解释稿烧光预算（MainActivity.runGeneration）**：敷衍闸要等整稿生成完才拦截，3 稿 × 数百 token 纯解释直接耗尽 1280 预算 →「模型输出截断」。修复：无围栏 watchdog——代码意图下已输出 120 tokens 仍无 ``` 时，takeWhile 立即取消本稿（复用 LanguageGuard 的取消机制，状态自动回 ModelReady），critique 马上回传重写，预算不再浪费。
3. **敷衍闸 critique 升级（CodeQualityGate）**：温和的"请给出代码"压不住 2.6B 的解释惯性。改为"拒绝式"措辞：点名上一条被系统拒绝、逐字指定输出格式（第一行必须直接是 ```kotlin，禁止任何前言，写完单独一行 ```）。
4. **until/downTo/step 误报（CodeReviewer）**：v5.6 只把这些区间关键字加进了变量豁免表；`调用了 until 等函数` 说明方法白名单也需要。已补 until/downTo/step/coerceIn/coerceAtLeast/coerceAtMost。MoveSnake 同稿被拦属真实错误（该稿确实没定义），打回正确。

### 保留的正确行为（截图确认）
- v5.9 引擎状态卡死修复生效：三轮均未再出现 "discarded due to"；
- 22:55 一轮第 2 步第 1 稿含真实错误（未定义 eventACTION）被审查打回、模型在下一稿补上——审查→打回→改好闭环正常。

### 验证与交付
- `versionCode 72` / `versionName 6.0`
- 产物：`AI编程助手-v6.0-继续语义修复+无围栏watchdog-arm64-release.apk`
- 覆盖安装即可。验证：①分步第 2 步失败后输入"继续"，应重试第 2 步（气泡显示"第 2/3 步"）而非退回第 1 步；②纯解释稿应在 ~120 tokens 处被快速截断重写，不再出现"模型输出截断"。

---

## 第 60 章（v6.1）：布局紧凑化 + watchdog 收紧 + 模糊词防呆

### 1. 布局按用户要求调整（activity_main.xml）
- **模型栏变一行**：原模型信息是占半屏的大块（ScrollView 多行 + 右侧按钮），改为单行 TextView + 右侧加载/退出合一按钮同行等高（按钮 insetTop/Bottom=0，高度与信息行一致）。
- **模型信息循环滚动**：单行放不下的模型信息（文件名 · 后端 · 量化 · 架构/参数）用跑马灯 ellipsize="marquee" + marqueeRepeatLimit="marquee_forever" 循环滚动。注意 android:selected 不是合法 XML 属性（AAPT 报错），改为代码 setSelected(true)（onCreate 初始化 + 每次 setText 后）。
- **信息文本改单行拼接**："文件名 · 后端 · 量化 · 架构参数"（原为 3 行），默认提示同样改单行。
- **分步进度条移到模型栏下面**：顺序变为 开关行 → 模型信息行 → 分步进度条 → 对话区。对话区收回模型区让出的空间。

### 2. watchdog 收紧（MainActivity.runGeneration）
- v6.0 的无围栏 watchdog 用 `buf.contains("```")` 判定，被"解释文字里夹 ```（伪围栏）"绕过——真机第 2 步仍出现 3 稿敷衍 + 899 tokens + 模型输出截断。
- 改为 `CodeBlockParser.parse(buf).isEmpty()`：120 tokens 时仍解析不出真实代码块才继续放行，伪围栏稿同样提前截断。

### 3. 模糊词防呆（MainActivity.onSend）
- 分步开启但还没有任务时（清空对话后），输入"继续/接着写"没有上下文可续，原逻辑会把 stepTask 设成"继续"当任务名浪费一轮。现在直接 Toast 提示"请先输入编程需求"。
- 「继续」重试当前步时同步刷新顶栏为"第 N/3 步"。

### 验证与交付
- `versionCode 73` / `versionName 6.1`
- 产物：`AI编程助手-v6.1-布局紧凑化+watchdog收紧-arm64-release.apk`
- 覆盖安装即可。验证：①模型栏一行高、信息循环滚动、加载/退出按钮同行等高；②分步条在模型栏下方；③第 2 步纯解释稿应在 ~120 tokens 被截断重写，不再出现"模型输出截断"。

---

## 第 61 章（v6.2）：重写轮历史瘦身——修复"第 3 稿刚写一半就被截断"

### 现象（v6.1 真机截图）
第 2/3 步 3 稿耗尽仍未通过。第 3 稿 GameView 代码结构其实正确（SurfaceView(context)+Callback+Runnable、Point 自带），却在 `Paint(ANTI_ALIAS_FLAG).apply` 处被截断；拦截理由"【输出截断】预算用尽""【无完整代码块】模型可能刚开头就停了"。速度仅 1.6 token/s。

### 根因（token 账算出来的）
- llama.cpp 会把 n_ctx 钳到模型训练值（MiniCPM5-2.6B = 4096），而代码按 8192 计算溢出，两者偏差导致感知不到空间紧张；
- 打回重写是"追加式"：system few-shot（Android 模式约 1500 tokens）+ 前几步对话 + 历次旧稿批评意见全部堆在历史里，第 2 步第 3 稿时历史已滚到约 3700 tokens；
- 于是**每稿只剩 ~360 tokens 生成空间**——第 3 稿的完整 GameView 需要 400+ tokens，刚写一半就撞墙，3 稿全废。360 tokens / ~225 秒也与实测 1.6 token/s 吻合。

### 修复（MainActivity.runGeneration）
- 重写轮（第 2/3 稿）先 `engine.resetConversation(wantedPrompt)` 清掉旧对话（native 会重注入 system prompt），历史从 ~3700 瘦身到 ~1600，生成空间恢复到 2700+ tokens；
- 清历史后模型看不到原始需求，因此 critique 拼接 `prompt0`（原始需求+步骤模板）做成**自包含 prompt**；三步模板本就要求自带 Point/类定义，自包含成立；
- reset 失败时回退为旧路径（沿用历史、只发 critique）。

### 代价说明
- 每次重写前多一次 system+critique 的 prefill（2.6B CPU 约 15~30 秒），换取"完整代码能写完"——远优于之前"空间枯竭 3 稿全废"。

### 验证与交付
- `versionCode 74` / `versionName 6.2`
- 产物：`AI编程助手-v6.2-重写历史瘦身-arm64-release.apk`
- 覆盖安装即可。验证：跑分步贪吃蛇，第 2 步即使打回重写，重写稿也应能完整写出 GameView 而不再中途截断。
- 遗留观察：1.6 token/s 偏慢（发烫降频或上下文长导致），若新机持续偏慢可考虑瘦身 Android 模式 few-shot。

---

## 第 62 章（v6.3）：聊天模式 + 上下文容量真因修复

### 1. 第 2 步"刚写一半就截断"的真因（native）

真机证据：第 2 步第 1 稿就报"输出截断 + 内部没有成对的 ``` 代码块 + 围栏出现 1 次（奇数）"，第 1 步却完全正常（30 tokens / 19.3 t/s）。

根因是两层叠加：

| 层 | 问题 |
|---|---|
| `init_context` | 模型训练上下文只有 4096（MiniCPM5-2.6B），代码却按 `DEFAULT_CONTEXT_SIZE=8192` 分配并判容量——注释写着"Enforcing"，实际只打了一行警告，`n_ctx` 仍是 8192。 |
| `process_user_prompt` | `stop_generation_position = current_position + n_predict`，完全无视 ctx 剩余容量。 |

于是第 2 步时历史已 ~2000+ tokens，预算又给 1280，stop_pos 直冲 3300+；一旦位置越过训练范围（或 KV 实际容量），模型立刻输出 EOS/乱码——表现就是"围栏只出现 1 次、没有完整代码块、刚开头就停"。第 1 步 prompt 短、只生成 30 tokens，所以侥幸正常。

修复：

- `init_context`：真正钳制 `n_ctx = min(8192, llama_model_n_ctx_train())`；
- 新增 `ctx_limit()`，容量判断全部改用 llama 真实分配的 `n_ctx`（原先 5 处硬编码 8192 的检查点全部替换）；
- 生成预算按剩余空间钳制：`effective = min(n_predict, cap - current_position)`，`stop_pos` 再夹到 `cap`；
- 日志新增 `[gen] n_predict=1280 -> effective=xxx (room=xxx, ctx=4096, pos=xxx, stop_pos=xxx)`，下次再有问题能一眼看出是"预算不够"还是"容量不够"。

### 2. App 侧配套：分步第 2/3 步每稿都从干净上下文重开

v6.2 只在"重写轮"清历史，但第 2 步**第 1 稿**同样背着第 1 步对话 + 长 system prompt。现在 `stepOn && 第2/3步（或任意重写稿）` 时先 `resetConversation(wantedPrompt)`，prompt 用 `原始需求 + 本步模板`（+ critique）自包含重建：

- 每稿生成空间从几百 tokens 恢复到 ~2200；
- 顺带减少 prefill 长度，第 3 步"卡很久"也一并缓解（system 1500 + 本步模板，而不是整段历史）。

三步模板每步都自带类型定义（第 2 步自带 `data class Point`，第 3 步只调 `GameView(this)`），所以清历史不影响可编译性。

### 3. 新增「聊天模式」（模式菜单第 4 项）

- `DevMode.CHAT`：通用中文对话提示词，不要求代码块、不注入工程结构、不加"文件：xxx.kt"格式。
- 该模式下强制 `Intent.CHAT`：不做代码意图识别，跳过代码质量闸与代码审查，走 `chatGuard`（出现代码块视为跑偏并纠正）。
- 模式菜单自动多出"聊天模式（通用对话）"，按钮显示"模式：聊天"；分步开关在该模式下置灰（分步只服务 Android 生成）。
- 切模式会清空对话并重置 `lastIntent`，不把上一模式的意图带过去。

### 验证与交付

- `versionCode 75` / `versionName 6.3`
- 产物：`AI编程助手-v6.3-聊天模式+上下文容量修复-arm64-release.apk`
- 验证：①模式菜单出现"聊天模式"，切过去随便聊两句能正常回复、不吐代码；②重跑分步贪吃蛇，第 2 步即使被截断，日志里 `room` 应 ≥1200，重写稿能完整写完 GameView。

---

## 63. v6.4：分步开关被绕过、截断稿审查漏检、聊天模式日期幻觉

两张真机截图暴露的问题，逐个定位到根因后修复。

### 1. 「分步：关」却仍显示「第 1/3 步未通过审查」

截图 65311 里开关是关的，顶栏却挂着分步条，用户只发了「制作一款贪吃蛇游戏」。

根因在 `handleUserInput`：`if (stepMode || macro)`。`isMacroRequest()` 命中「贪吃蛇/游戏/做一个」等关键词后，**完全不看分步开关**就强制走三步模板，并把 `stepBar` 设为 VISIBLE、`autoDecompose = true`。于是：

- 发给模型的是「第 1 步：只输出 `data class Point`」；
- 但 `runGeneration` 里 `stepOn = stepSwitch.isChecked` 为 false，审查按「一次性完整代码」标准（≥5 行、要关键结构）执行——模板与审查自相矛盾；
- `autoDecompose` 残留又让 `finally` 继续刷新已隐藏的分步条文案。

修复：

- `val macro = stepMode && isMacroRequest(userMsg)`，只有分步开启才自动拆解；
- `if (stepMode)` 才走三步，否则普通单轮发送并强制 `stepBar.visibility = GONE`；
- 新增 `syncStepBar()`，把分步开关、清空对话、切换模式、卸载模型四处的可见性统一按「开关 + Android 模式」复位；
- 关分步 / 切模式 / 清空对话时一并清 `autoDecompose`；
- `finally` 的分步条刷新条件收敛为 `stepSwitch.isChecked && devMode == ANDROID`；
- 分步关闭时输入大需求会弹一条温和提示，建议开启分步以获得更容易通过审查的代码（不阻断发送）。

### 2. 审查只报「围栏未闭合」，一屏烂代码却没人管

同一张截图里 `GameView.kt` 有 `import kotlinx.android.synthetic.main.game_view.*`、空方法体 `moveSnake() { }`、未定义的 `Direction` / `SurfaceHolder`、一堆没用上的 `import`，但警告框只有一句「``` 出现 3 次（奇数）」。

根因：`CodeReviewer.review()` 用 `CodeBlockParser.parse()` 取**成对**代码块。生成中途截断时围栏是奇数，`Data.kt` 闭合了、`GameView.kt` 没闭合，正则只吃到第一段干净代码，**残段整块被丢掉**，内容检查一条都没跑。3 稿重试都在纠结格式，永远修不到真正的问题。

修复：

- 新增 `extractUnclosedTail()`，把最后一个未闭合围栏之后的残段并入审查范围，`androidChecks` 现在能报出废弃 API、未定义类型、空方法体等真实问题，`buildCritique` 也因此能给出针对性重写指令；
- `code.isBlank()` 取代 `blocks.isEmpty()` 判定「无完整代码块」，避免残段有内容时重复报错；
- 「围栏未闭合」改名为「代码块未写完」，说明文字换成自然语言（原来那句 ` ``` 出现 3 次` 在气泡里渲染成一团符号，用户根本看不懂）；
- 稿数用尽且确为截断时，横幅追加「下面是未写完的残稿，仅供参考」。

### 3. 通配符 import 漏清洗，废弃 API 留在代码里

`PromptLeakSanitizer.cleanHallucinatedImports()` 的正则是 `([\w.]+)`，不认 `xxx.*` 通配写法，于是 `import kotlinx.android.synthetic.main.game_view.*` 整行 `matchEntire` 失败、原样保留。

修复：

- 正则改为 `([\w.]+(?:\.\*)?)`，并允许行尾分号；
- 黑名单加入 `kotlinx.android.synthetic`（项目铁律明令禁止，直接删行比打回重写有效——小模型 3 稿都改不掉）；
- 删除 `java.lang.Float` 等 Kotlin 自动映射的冗余 import；
- 保留的 import 行去掉 Java 风格的行尾分号。

### 4. 非分步重写轮历史滚雪球，3 稿共 438 tokens 全被截断

`freshCtx`（清历史重开）原先只在 `stepOn` 时生效。分步关闭时重写轮把 critique 追加进历史，system few-shot + 历次旧稿越堆越长，llama.cpp 的 4096 训练上下文里留给生成的位置越来越少，每稿刚写一半就撞墙。

修复：

- `freshCtx` 放宽到「代码意图 + （分步第 2/3 步 **或** 任意重写轮 **或** 上一稿已截断）」，统一 `prompt0 + critique` 自包含重建；
- 代码意图的 `predictLength` 统一给 1280 上限（原来非分步只有 `DEFAULT_PREDICT_LENGTH=1024`）。native v6.3 已按 ctx 剩余空间钳制 `effective predict`，上限给足不会溢出，只会按实际余量取小。

### 5. 聊天模式：日期幻觉与不合适的文案

截图 65310 里问「今天几号」，模型答「2025年7月27日」——训练数据里的固定日期。另外输入框一直提示「请输入编程需求」，状态行写着「审查通过（第 1 稿）」，但闲聊轮根本没跑审查。

修复：

- 新增 `systemPromptFor()`：聊天模式动态注入当天日期与星期，并明确「无联网能力，无法获取实时天气/新闻」，所有设置/重置系统提示词的地方统一走这个出口；
- 新增 `hint_ready_chat`（"模型就绪，请输入消息"）、`hint_thinking_chat`（"正在思考…"），按模式切换；
- 新增 `status_done_chat`，闲聊/聊天轮不再谎称「审查通过」（用 `reviewed` 标志区分是否真跑过审查）。

### 验证与交付

- `versionCode 76` / `versionName 6.4`，标题栏自动显示 `AI编程助手 v6.4`。
- 产物：`AI编程助手-v6.4-审查覆盖与分步开关修复-arm64-release.apk`、同名 `完整交付包.zip`。
- 验证：①分步关掉再发「制作一款贪吃蛇游戏」，分步条不出现、按单轮生成，且弹一次建议开分步的提示；②截断稿的警告框应同时列出「输出截断」「代码块未写完」，残段里的空方法体等内容问题也会一并进入审查（不再是孤零零一句看不懂的围栏计数），横幅还会标注「未写完的残稿」；③生成的代码里不再出现 `kotlinx.android.synthetic` 与 `java.lang.Float` 这类 import（清洗层直接删行），合法 import 保留且去掉行尾分号；④聊天模式问「今天几号」应回答当天真实日期，输入框提示变为「请输入消息」，状态行不再写「审查通过」。

---

## 64. v6.5：上下文瘦身、断点续写、分步模板细化

v6.4 真机截图（65316 / 65319）：聊天模式的日期、输入框提示、状态行全部正常；但 Android 模式仍有三处硬伤——顶栏「第 0/3 步」、第 3 稿断在 `@Volatile private var running = `、以及模型无视「本步只写 Point」直接写 GameView。逐一处理。

### 1. 根因不是 n_predict 太小，而是 system 把上下文吃满了

`MiniCPM5 2.6B` 的 `n_ctx_train` 只有约 2048。旧 ANDROID prompt 带两段完整范例（GameView 50 行 + MainActivity 12 行）约 1600 tokens，system 一注入就占掉 80%：

```text
room = ctx_limit() - current_position ≈ 2048 - 1600 - 100 ≈ 300
effective_predict = max(64, min(n_predict, room)) = 300
```

所以无论 Java 侧传 1280 还是 2048，native 都只能挤出三百来个 token，GameView 写十几行必然撞墙。**单纯把 n_predict 调大没有用，必须先把 prompt 压下来。**

修复：

- `DevMode.ANDROID.prompt` 瘦身到 ~600 tokens：删掉 MainActivity 范例，GameView 范例压到 20 行骨架，铁律合并成 6 条；
- 新增 `DevMode.briefPrompt`（~120 tokens，无范例），分步模式专用。`systemPromptFor(mode, stepMode)` 按是否分步选用；
- 分步时 system + 本步模板总共不到 400 tokens，2048 上下文里每步能拿到 1500+ 生成空间。

### 2. 生成长度提到 2048，并核对底层钳制

- Java 侧：代码意图（分步 / 非分步统一）`predictLength = 2048`；闲聊 384、聊天 640 不变。
- native 侧核对：`process_user_prompt` 里
  `effective_predict = max(64, min(n_predict, ctx_limit() - current_position - HEADROOM))`，
  `stop_generation_position` 再夹到 `cap`。上限给足不会越过 n_ctx，只会按实际余量取小。
- 新增日志 `[gen] n_predict=2048 -> effective=xxx (room=xxx, ctx=2048, pos=xxx)`，下次能一眼看出是「预算不够」还是「room 不够」。

### 3. 断点续写：截断后绝不原样重发

旧逻辑截断后把同一份 prompt 再发一遍，模型只会得到同样长度的半截代码，3 稿全废。现在改为：

- 每稿结束若 `truncated` 且还有稿数，用 `lastCodePayload()` 取出已生成代码（含未闭合尾段），存为 `continuationBase`；
- 下一稿 prompt 由 `buildContinuationPrompt()` 生成，形如：

  > 你正在写一个 Kotlin 文件，刚才写到下面这里被截断了：`<尾部 1000 字符>`。
  > 请紧接着最后一行「@Volatile private var running =」继续往下写，直到把整个类写完。
  > 只输出断点之后的剩余代码：不要重复 import、类声明和字段，不要重新输出整个类，也不要再写围栏。

- 生成结果由 `mergeContinuation()` 拼回 `continuationBase` 再审查；模型若无视指令从头重写（以 `import/package/class` 开头），则直接用新文件，避免重复声明。
- 尾部只截 1000 字符做锚点：2048 上下文里放整段历史反而把生成空间挤没。

### 4. 分步模板细化：第 1 步只写骨架

按真机反馈重写三步（不再让第 1 步直接写完整 GameView）：

| 步骤 | 内容 | 预计行数 |
|---|---|---|
| 第 1/3 步（类骨架） | import + `data class Point` + `class GameView` 类头 + 全部字段 + `init { holder.addCallback(this) }`，**不写任何方法** | ≤ 30 行 |
| 第 2/3 步（方法实现） | 保留上一步骨架，补全 surfaceCreated / surfaceDestroyed / run / onTouchEvent / moveSnake / draw | 60–90 行 |
| 第 3/3 步（界面层） | MainActivity，只 `super.onCreate` + `setContentView(GameView(this))` | ~12 行 |

第 1 步短到必然能一次写完，第 2 步在瘦身后的上下文里也有足够空间；即使第 2 步仍被截断，断点续写会接着补完。

### 5. 「第 0/3 步」修复

`runGeneration` 开头用 `withContext(Main)` 取「开关 + 当前步号」快照 `stageSnapshot = stepStage.coerceIn(1, 3)`，生成过程中所有步号显示（进度、下一步、未通过）一律用快照。即使生成期间用户切换开关、清空或切模式把 `stepStage` 归零，顶栏也只会显示「第 1/3 步」。

### 验证与交付

- `versionCode 77` / `versionName 6.5`，标题栏显示 `AI编程助手 v6.5`。
- 产物：`AI编程助手-v6.5-断点续写与上下文瘦身-arm64-release.apk`、同名 `完整交付包.zip`。
- 验证：①分步发「制作一款贪吃蛇游戏」，顶栏应显示「第 1/3 步」而不是 0/3；②第 1 步只输出 import + Point + 类头 + 字段（无方法），30 行以内；③若某稿仍截断，日志出现 `截断续写：累积 N 字符`，下一稿自动接着写，最终代码是完整类而不是半截；④日志 `[gen] ... room=` 应 ≥1200（瘦身前只有两三百）。

## 65. v6.6：看门狗误杀长代码块（每稿固定 120 token 截断）

真机 v6.5 截图（第 1/3 步）：3 稿共 360 tokens、平均 4.4 token/s，代码停在 `canvas.drawCircle(...)` 半行。每稿恰好 120 token，说明不是预算不够，而是被"无代码块 watchdog"提前掐断。

根因在 `runGeneration` 的看门狗：v6.1 起用 `CodeBlockParser.parse(buf).isEmpty()` 判定"整稿没有代码"，而 `parse` 只识别**成对闭合**的围栏。模型正常的写法是先 ` ```kotlin ` 再往下写，围栏要到最后一刻才闭合；于是在第 120 个 token 时 `parse` 必然为空 → 判定失败 → 取消本稿。代码块越长越必死，与 n_predict、上下文容量无关。

### 修复

- 判据改为「整稿连开围栏都没有」：`attemptTokens >= 200 && !buf.contains("```")`。围栏一旦打开就必须让它写完；纯解释稿（从头到尾没有 ```）仍会被 200 token 处掐断。
- 新增 `watchdogFired` 标记，截断原因如实显示为「整稿没有代码块（看门狗提前结束）」，不再一律写"预算用尽"；该分支也不进入断点续写（没有可用代码可续）。
- `CodeReviewer` 新增 blocker「回调名写错」：`override fun onSurfaceCreated/onSurfaceChanged/onSurfaceDestroyed` 是截图里的真实编译错误（SurfaceHolder.Callback 只有 `surfaceCreated/surfaceChanged/surfaceDestroyed`，Kotlin 报 overrides nothing）。第 2 步模板同步写明三个回调的精确签名。

### 验证与交付

- `versionCode 78` / `versionName 6.6`，标题栏显示 `AI编程助手 v6.6`。
- 产物：`AI编程助手-v6.6-看门狗误杀修复-arm64-release.apk`、同名 `完整交付包.zip`。
- 判据自测：同一段未闭合围栏代码，旧判据在 120/200/400 token 处均判"该掐"，新判据均放行；纯无围栏解释稿新旧都判"该掐"；`override fun onSurfaceCreated` 命中新检查，`surfaceCreated` 不误报。
- 真机预期：第 1 步可写满 30 行骨架（约 300~500 token）而不被截断；若仍截断，日志 `stopReason` 应为 2（预算/room），而不是看门狗。

## 66. v6.7：聊天联网、时间直答、审查补三类硬错误

### 聊天模式联网

- 触发条件：`searchSwitch` 打开 + 问题命中实时信息关键词（天气/新闻/股价/比分/最新/联网等），且不是纯时间问题。普通闲聊不会联网。
- 纯时间问题（几点/几号/星期几）直接用设备时钟回答：System Prompt 注入 `yyyy年M月d日 HH:mm（星期X）`，不再说"不知道具体时间"。
- 「请联网确认」这类没有检索词的指令会被 `searchableQuery()` 剥空，不再拿整句话去搜一堆无关网页；时间类问题直接按设备时间回答。
- 检索走 `cn.bing.com`，只取前 3 条标题+摘要（限 900 字符）。实测必应已把标题改成 `<h2>文本</h2>`，旧正则只认 `<h2><a>` 导致标题全空，本轮一并修正。
- 检索失败或无结果时注入「【联网搜索没有返回可用结果】」，要求模型如实说没查到，不编造链接和数据。

### 审查器补三类编译错误

真机 v6.6 截图里，第 2 步显示"审查通过"，但代码实际编译不过：

| 截图代码 | 真实错误 | 新增检查 |
|---|---|---|
| `data class Point(val x: Int, val y: Int)` 后写 `Point(100, 50, 150)` | too many arguments | 「参数个数不匹配」：解析 data class 参数个数，逐个比对调用点 |
| `private var direction: Direction = Direction.RIGHT`，全文没有 Direction 定义 | unresolved reference | 「未定义类型」：属性声明里的类型必须在本稿/前几步声明过、有 import，或在 SDK/标准库白名单 |
| GameView 里出现 `override fun onCreate(...)` | overrides nothing | 「生命周期放错类」：有 override onCreate 却没有 Activity 子类声明 |

### 验证与交付

- `versionCode 79` / `versionName 6.7`。
- 自测：截图坏例命中「参数 3≠2 / 未定义 Direction / onCreate 放错类」；正常骨架与第 3 步 Activity 均无误报；必应结果页可解析出标题与摘要。
- 产物：`AI编程助手-v6.7-审查升级与聊天联网-arm64-release.apk`、同名 `完整交付包.zip`。

## 67. v6.8：分步内容完整性 + 上下文衔接 + 后台暂停速度修正

真机截图（第 2 步）：只吐一个零方法的类骨架却显示"审查通过"，认真写方法的稿反而"未通过"；速度显示 0.2 token/s。诊断确认四类根因，本版逐项修复。

### 1. 审查器补「本步做没做完」检查（截图中最直接的问题）

此前审查只查"有没有语法错"，不查"本步任务完成没有"——空壳类没有语法错误，自然通过。`CodeReviewer.review()` 新增 `stepStage` 参数与 `stepCompletenessCheck()`：

- 第 1 步：必须有 `data class Point` + `class GameView` 类头；
- 第 2 步：`surfaceCreated / surfaceDestroyed / run / onTouchEvent / moveSnake / draw` 六个方法缺一即 blocker，并附带每个方法该做什么；
- 第 3 步：必须有 `Activity` 子类 + `onCreate` + `setContentView`。

空壳再也过不了审，与"认真写方法却因小瑕疵被判失败"的颠倒现象一并纠正。

### 2. 修复分步上下文衔接（字段漂移的根源）

- `startNextStep()` 新增 `priorStepCode()`：把上一步**已通过的真实代码**拼进下一步 prompt（第 2 步带完整骨架、第 3 步只带 GameView 类声明行），并明确要求"严格沿用类名/字段名/类型，不要改名"。
- `runGeneration` 去掉 `stepOn && stageSnapshot >= 2` 的强制清历史条件：第 2 步首稿不再清掉第 1 步的对话上下文。只有重写轮/截断续写才清，防止旧稿滚雪球。
- 效果：`direction` 不再在 String/Int/Enum 间漂移，`snake` 不再变成只读 List——模型看得到真实字段定义。

### 3. 语言隔离降级（避免误伤白吃稿）

`LanguageGuard.androidPatterns` 移除 `@override`：Kotlin 里 `@Override` 只是冗余注解、编译能通过，2.6B 高频混用 `@Volatile`/`@Override`，此前每命中就清空 KV 重来。同步从 `CodeReviewer.RE_JAVA_SYNTAX` 移出，改由 `applyMechanicalFixes()` 机械删除该注解行。

### 4. 清洗器补幻觉 import 与块内废话

- `PromptLeakSanitizer` 新增 `importCorrections`：`android.webkit.MotionEvent → android.view.MotionEvent` 等 10 条路径纠正（类名对、包名错，改成正确路径保留）；`irrelevantImportPrefixes`：constraintlayout/webview 等本任务用不到的重型依赖直接删行。
- `ProseTrimmer.trim()` 先删代码块内 `// Note: The above code is a placeholder...` 这类英文废话注释行，再做块外折叠；真正的代码注释保留。

### 5. 第 1 步模板去矛盾

明确写出 `enum class Direction { UP, DOWN, LEFT, RIGHT }`（此前只要求写"方向"字段却从不定义类型，审查器随即报"未定义类型 Direction"，三稿必败）；去掉 `init { holder.addCallback(this) }` 诱饵；字段全部用简单明确类型。

### 6. 速度口径 + 稿数上限

- 速度改用"活跃推理时间"：相邻 token 间隔 > 500ms 视为切后台冻结，从分母扣除；曾暂停时状态行标注"曾切后台暂停"。自检：模拟冻结 10 分钟，旧口径 0.44 token/s、新口径 4.02 token/s。
- 分步第 2 步 `attemptLimit` 提到 5 稿（要写 6 个方法，3 稿常被语言隔离/敷衍闸/审查各吃掉一稿），其余步骤仍 3 稿。

### 验证与交付

- `versionCode 80` / `versionName 6.8`，签名校验通过。
- 产物：`AI编程助手-v6.8-分步完整性与上下文衔接-arm64-release.apk`、同名 `完整交付包.zip`。
- 自检：空壳稿 6 方法全拦 / 完整稿放行；幻觉 import 纠正正确；块内废话删而代码注释留；速度口径还原真实值。

## 68. v6.9：格式残缺规范化（末尾缺围栏不再三稿全废）+ 省略占位拦截

真机 v6.8 截图（第 1/3 步）：骨架代码其实写全了（Point、Direction 枚举、全部字段、init、类体 `}` 都在），只因末尾少写一个 ``` 结束围栏，被审查器判「代码块未写完」blocker，三稿全废。同时 `import android.util.Paint`（应为 android.graphics.Paint）漏过纠正表。

### 1. 审查前机械规范化层（机制级修复，不再逐条堵漏）

`CodeReviewer.normalizeForReview()` 在 review 之前调用，把零语义风险的格式残缺一次修好：

- 围栏数为奇数、且尾段代码**花括号已配平**（类写完了）→ 自动补 ``` 结束标记。只差围栏的稿子直接进入审查，不再打回、不再触发断点续写。
- `isCodeStructurallyComplete()` 忽略字符串/注释里的花括号，只数真实结构，避免误判。
- 结构未配平（真写一半断了，如停在 `running =`）→ 不补、仍走打回/续写，两条路径严格分开。

### 2. 截断判定精细化

- 「代码块未写完」「输出截断」两条 blocker：若代码结构已配平，降级为 warning 并提示"已自动补齐/可直接使用"，不再浪费稿数。
- 续写分支加 `!codeStructurallyDone`：结构完整的稿不再续写，避免模型在类后又追加一个 GameView/Activity 造成重复声明。

### 3. 幻觉 import 纠正补全

`importCorrections` 补 android.util.Paint/Color/Canvas/Path/Rect/Typeface → android.graphics.*（截图真机：2.6B 高频把绘图类写成 android.util.*，该包下只有 Log/SparseArray，没有 Paint）。

### 4. 采纳用户补充规则中"能用"的两条

- 规则2 省略占位拦截：审查器新增 `// ...`、`…`、`此处省略`、`其他代码保持不变`、`同上`、英文 `etc...` 等占位符检测，命中即 blocker。自检确认不误伤正常中文注释。
- 规则1/3（完整闭合、Markdown 代码块）已由系统提示词与规范化层覆盖，无需重复加。
- 规则4 显式标记【未完，请继续】：已写入系统提示词第 8 条；非分步"继续"路由未深挖（自动续写已覆盖核心场景，避免扩大改动面引入状态机 bug）。
- 分模块拆分 / 继承接口强制补全：三步模板与第 2 步六方法签名已覆盖。

### 验证与交付

- `versionCode 81` / `versionName 6.9`，签名校验通过。
- 自检：截图第 1 步（缺围栏）规范化后围栏闭合、放行；真截断样本不补围栏、保持打回；正常稿不受影响；占位符检查命中 6 类、正常注释零误伤。
- 产物：`AI编程助手-v6.9-格式残缺规范化修复-arm64-release.apk`、同名 `完整交付包.zip`。

## 69. v7.0：细粒度分步（3/8/20 步可选）+ 每步合成保存 + 误报修复

真机 v6.9 截图：第 1 步骨架已审查通过（v6.9 规范化生效、速度 15.9 token/s 正常），但第 2 步一次要写 6 个方法，2.6B 开始胡言乱语（@Throws、new、destiny、pointWidth、currentTailX 乱入）。用户要求：不要只分 3 步，按项目分 6/7/8/20 步，写好一步保存一步。

### 1. 步数档位可选（分步条新增切换按钮）

- 分步条新增「8步 / 3步 / 20步」循环切换按钮，默认 **8 步（推荐）**。
- **8 步**：骨架→初始化→surfaceCreated→surfaceChanged→surfaceDestroyed→run→绘制→触摸+移动→Activity。每步只写 1 个方法。
- **3 步**：骨架→全部方法→Activity（保留原快速模式）。
- **20 步**：极细，把 import/数据类/类头字段/每个方法/碰撞/Activity 都拆成独立一步，适合 2.6B 极限场景。
- 生成中禁止切步数（避免步号与模板错位）。

### 2. 每步合成回骨架 + 保存（"写好一步保存一步"）

- 模型每步只输出方法片段（负担小、不易乱），App 端 `mergeIncrementalStep()` 用括号配平定位 GameView 类体闭合 `}`，把方法插进去，按方法名去重。
- 审查与展示的都是**合成后的完整 GameView.kt**（否则审查器看到"没类声明"必然打回）。
- 每步通过审查后写入 `stepCodeLedger` 账本：增量步把完整文件覆盖到账本第 1 步作为新骨架，随时可保存当前进度；从新任务第 1 步开始自动清空账本。
- 跨步 prompt 只带"契约"（类头 + 字段签名 + 已完成方法签名清单），不滚雪球式重复整段历史，避免 20 步时上下文爆炸。

### 3. 审查器自适应可变步数

- `review()` 新增 `requiredSymbols` 参数；`stepCompletenessCheck()` 优先按本步声明的必须符号检查（如 run 步必须出现 while/lockCanvas/unlockCanvasAndPost），不再写死 1/2/3。
- 增量步骤 watchdog 阈值 200→600 token（增量输出本就短、常无围栏，避免误杀）。

### 4. 修复确凿误报

- `undefinedVariables()` 豁免集合补 standard 库高阶函数（post/run/apply/let 等）与尾随 lambda（`post { }`、`run { }` 后跟 `{` 也算调用）。修复截图里 post/run 同时出现在"未定义方法"和"未定义变量"两个清单的自相矛盾。

### 验证与交付

- `versionCode 82` / `versionName 7.0`，签名校验通过。
- 自检：方法片段合成入骨架、跨步累积、重复步去重、括号配平全部通过。
- 产物：`AI编程助手-v7.0-细粒度分步-arm64-release.apk`、同名 `完整交付包.zip`。
- 真机建议：默认 8 步跑"制作贪吃蛇"，观察每步是否只写一个方法、状态行步数分母是否为 8；若某步仍胡言乱语，切 20 步再试。

---

## 第 70 章（v7.1）：审查不通过治理——跑偏硬闸 + 骨架锁定 + 污染度管理

真机长截图证据：8 步档跑到第 7 步（绘制），模型把前 6 步建立的 `GameView : SurfaceView`
整个换成 `class SnakeView : View`，写出 `while(true)` 主线程死循环 + 未定义方法
`updateGameState/getSnakePoints`，3 稿耗尽仍审查不通过。**根因不是审查太严，而是
"分步契约泄漏 + 审查抓错重点"**：合成回骨架时，换类名/换父类的证据被洗掉了，
审查器只看合成后的完整类，抓不到真正的跑偏。本版按 A~F 六项方案全部落地：

### A. 骨架锁定（增量步骤）
- `priorStepCode()` 新增 `fullSkeleton()`：增量步骤改为把账本里**完整骨架**（类名/父类/
  字段/已有方法）作为只读底座注入 prompt，不再只给"方法签名契约"。
- prompt 硬指令：严禁输出 class/package/import、严禁改类名或父类、只输出一个
  `override fun`/`private fun` 方法片段，App 自动并入骨架。

### B. 跑偏硬闸（新的 blocker）
- `CodeReviewer.driftCheck()` 审**合成前的原始片段**（关键：合成会洗掉跑偏证据）：
  - 擅自新建/改名类（如 SnakeView）→ blocker
  - 把 GameView 父类换成普通 View（无 SurfaceView）→ blocker
  - 方法片段里冒出 package 声明 → blocker
  - "占位/框架结构/此处省略/代码示例"等托词 → blocker
  - ≥2 行英文注释（语言串台）→ blocker
- `review()` 新增 `rawSnippet` / `expectedClass` 参数；MainActivity 在合成前留存原始输出并传入。

### C. 契约违背纳入符号检查
- 每步 `requiredSymbols` 保留继承契约（如 class GameView / SurfaceView 由 A+B 双重保证），
  缺失符号按"第 X 步内容缺失"打回。

### D. 污染度管理
- `ReviewResult.escalateStructural()`：结构性 warning（主线程阻塞 / Activity 与 View 混淆 /
  非 View 类用 View API / 缺少 onCreate / View 未挂载）在**增量步骤**里升级为 blocker。
- 原因：增量步骤会写进账本骨架，带病通过会污染后续所有步骤，必须打回而非放过。

### E. critique 结构指令化
- `buildCritique()` 新增 `skeleton` / `stepInstruction` 参数。
- 命中跑偏类违规时，把骨架逐字贴回给模型，并明确"绝对不要输出 class/package/import、
  只写一个方法"——泛泛的"请重写完整代码"对 2.6B 无效。

### F. 解前向引用占位符
- **调整步骤顺序**：绘制方法提前到渲染循环之前（8 步档 draw→run；20 步档三个绘制步→run），
  run() 生成时 draw() 已在骨架里，能直接调用 `draw(canvas, 40f)`。
- specRun 指令改为明确"骨架已有 draw，直接调用，禁止写 '…绘制…' 占位"，required 增加 `draw(`。
- 这是截图第 6 步"// 绘制逻辑占位"的根治方案。

### 验证与交付
- `versionCode 83` / `versionName 7.1`，release 签名校验通过。
- 三批改动逐批 `compileDebugKotlin` 通过，release `assembleRelease` 通过。
- 产物：`AI编程助手-v7.1-审查跑偏治理-arm64-release.apk`、同名 `完整交付包.zip`。
- 真机建议：清空对话→8 步跑"制作贪吃蛇"，重点观察第 6/7 步：run 步应直接写
  `draw(canvas, 40f)` 不再占位；绘制步若又写整份 SnakeView 类，会被 B 硬闸当场打回并
  带骨架重写，不会再 3 稿耗尽拿到坏代码。

---

## 第 71 章（v7.2）：准确性清洗——垃圾行 / 骨架 init / 禁止项

真机截图（v7.1，8 步档）证据：第 1 步骨架"审查通过（第 1 稿）"，但代码块顶部
赫然一行裸 `null`，且模型违规写了 `init { paint=... }`（specSkeleton 明令禁止），
第 2 步又来一个 init。根因：清洗管线没有清理"独占一行的孤立字面量"，审查器
`stepCompletenessCheck` 只做"必须符号存在"的正向检查、不查"禁止出现的内容"。
本版三项全落地：

### 方案1：垃圾行过滤（ProseTrimmer.dropJunkLines）
- 删除代码块内"整行完全匹配"的孤立字面量：`null` / `true` / `false` / 纯数字 / 裸字符串。
- 精确匹配：含 `=`/函数调用/关键字的行一律保留，绝不误删合法赋值。
- 接入位置：审查前规范化之后、合成之前，对所有步骤生效。

### 方案2：骨架步剥离多余 init（ProseTrimmer.stripSkeletonInit）
- 第 1 步若输出了行首 `init {`，按花括号配平整段剥离。
- specInit 本就负责写 init（含 paint 初始化），剥掉不丢逻辑。
- 仅对 stepStage==1 生效，多步合成后的 init 不受影响。

### 方案3：骨架步禁止项检查（CodeReviewer）
- `stepCompletenessCheck` 开头（requiredSymbols 提前 return 之前）加检查：
  骨架步出现 `init {` 或 `fun xxx(` → warning 提示，不再"无声通过"。
- 用 warning 而非 blocker：方案2已机械剥离，这里兜底提示，不额外占用稿数。

### 验证与交付
- `versionCode 84` / `versionName 7.2`，release 签名校验通过。
- 三批改动逐次 `compileDebugKotlin` 通过。
- 产物：`AI编程助手-v7.2-准确性清洗-arm64-release.apk`、同名 `完整交付包.zip`。
- 真机建议：清空对话→8 步跑"制作贪吃蛇"，观察第 1 步骨架：顶部不应再有裸 `null`，
  init 块应被剥离（由第 2 步统一写入），日志可见"清洗：删掉...垃圾行 / 骨架步剥离..."。

---

## 第 72 章（v7.3）：绘制步未定义变量治理——动作级指令

真机截图（v7.2，8 步档）证据：第 6 步（绘制）"已用完 3 稿仍未通过审查"，
失败原因为【未定义变量】使用了 `textPaint`、`textX`、`textY`——模型按 specDraw
"用 canvas.drawText 画 score"的指令，自造了 Paint 和坐标变量，但骨架里根本没有
这三个变量。审查器拦截正确（是编译错误），但 critique 只说"请重写完整代码，
逐条修正"，2.6B 看不懂、3 稿原地打转。本版两项落地：

### 方案A：补齐 specDraw 指令（治本）
- 明确"画 score 只能复用骨架已有的 paint，不要新建 textPaint/paintText"。
- 坐标直接用数字字面量：`canvas.drawText(score.toString(), 20f, 60f, paint)`。
- 追加"禁止使用任何没有 val/var 声明过的变量"。
- 从源头杜绝模型被逼着造变量。

### 方案C：critique 动作级指令（兜底）
- `buildCritique` 新增 `undefVar` 分支：命中"未定义变量"rule 时不再走泛泛兜底，
  给出 4 条具体动作：①删除自造的 textPaint/paintText/textX/textY；②画字复用骨架
  paint；③坐标用字面量；④需要局部变量必须 val/var 声明。
- 同时贴回骨架（含可用字段如 paint），并附本步任务说明。
- 机制与 v7.1 E 的"跑偏结构指令化"对齐，只是覆盖到未定义变量这类问题。

### 验证与交付
- `versionCode 85` / `versionName 7.3`，release 签名校验通过。
- 两项改动 `compileDebugKotlin` 通过。
- 产物：`AI编程助手-v7.3-绘制指令修正-arm64-release.apk`、同名 `完整交付包.zip`。
- 真机建议：清空对话→8 步跑"制作贪吃蛇"，重点看第 6 步绘制：draw 里画分数应直接用
  `canvas.drawText(score.toString(), 20f, 60f, paint)`，不再冒出 textPaint/textX/textY；
  即便偶发造变量，打回指令也会明确告诉它删掉改用 paint，而非空泛"请修正"。

---

## 第 73 章（v7.4）：4 步黄金切分 + 标准模板前置注入 + 重写锚点

真机截图（v7.3，8 步档）证据：切到 9 步太碎，模型第 3 步就忘了第 1/2 步上下文，
把 `holder.addCallback(this)` 写进 surfaceCreated，又发明 `paint?.init(null, Color.BLACK.toInt())`
这类不存在的 API，3 稿耗尽。用户要求三项改造，全部落地：

### 1. 4 步黄金切分（设为默认档）
- 档位循环：`4（默认）→3→8→20`。
- 第 1 步「基础数据类」：只写 data class Point + enum class Direction。
- 第 2 步「View 骨架与生命周期」：import + 类声明 + 全部字段 + init 块 +
  surfaceCreated + surfaceDestroyed（骨架步，非增量）。
- 第 3 步「核心循环与绘制」：run()（while + lockCanvas/unlockCanvasAndPost）+
  draw()（drawRect/drawCircle/drawText 画字复用 paint）——单个增量步。
- 第 4 步「Activity 组装」：MainActivity + setContentView(GameView(this))。
- 骨架步号随档位：4 步档骨架在第 2 步、其余档在第 1 步（新增 skeletonStage）。
- 骨架合成时把第 1 步数据类前置拼入（fullSkeleton），保证审查看得到 Point 定义。
- 账本升级目标改为骨架步（增量通过后写回 skeletonStage）。
- 第 1 步行数闸放宽到 1，stepHint 按档位给正确提示（4 步档=只写数据类）。

### 2. SurfaceView 标准模板前置注入（Few-Shot）
- 新增 surfaceViewTemplate（约 10 行完美骨架：holder/surfaceHolder、running、
  renderThread、paint、init addCallback、三个 surface 回调）。
- 第 2 步发 Prompt 时把模板贴进 user prompt，明确"严格模仿、禁止发明
  colorToColor/toInt 之类不存在的 API"。
- 从源头抑制幻觉 API，而非事后审查拦截。

### 3. 重写锚点（重试逻辑优化）
- buildCritique 新增 priorFullCode 参数：带上一步已通过代码作修改基准。
- 统一强调"只修复指出错误，其他未报错代码绝对原样保留，不重写/不改名/不调顺序"。
- 调用处优先取账本上一稿，取不到回退 fullSkeleton（4 步档含数据类）。

### 验证与交付
- `versionCode 86` / `versionName 7.4`，release 签名校验通过。
- `compileDebugKotlin` 通过。
- 产物：`AI编程助手-v7.4-四步黄金切分-arm64-release.apk`、同名 `完整交付包.zip`。
- 真机建议：清空对话（默认已是 4 步），跑"制作贪吃蛇"：第 2 步应先看到标准模板
  注入再生成骨架，第 3 步 run/draw 应一次写对，被打回时 critique 会带上一步代码
  并要求"其余绝对不变"。

---

## 第 74 章（v7.5）：非分步审查补强 + Canvas API 签名校验

真机对照截图（v7.4）暴露两个审查漏洞：
- 图65636（分步关）：一份只有残缺 move/indexOf/onTouch、缺类声明/生命周期/渲染循环/
  数据类的代码，竞"审查通过（第1稿）"——非分步模式没有 stepCompletenessCheck 把关。
- 图65637（分步开，4步档）：4 步全部一次过审、代码质量高（v7.4 三项改造确认收敛），
  但第 3 步 draw() 里 `drawCircle(cx,cy,r)` 少第 4 个 paint、`drawRect(PointF,rectWidth,height)`
  用不存在的命名参数重载——两处编译错误都被"审查通过"放行。
本版三项落地（A1+A2 → B1）：

### A1：跑偏硬闸扩展到非分步
- driftCheck 调用条件从 `stepStage > 0` 放宽到所有 Android 模式。
- MainActivity 非分步时把完整输出作为 rawSnippet 传入；expectedClass 传空=全文件模式。
- 全文件模式跳过"新建/改名类""多余 package"（非分步允许 GameView+MainActivity 多个类、
  允许 package 声明），只保留占位托词/英文注释等通用跑偏检查。

### A2：非分步结构完整性硬闸（fullFileStructureCheck）
- 新增：当代码有游戏意图（出现 SurfaceView/lockCanvas/drawRect/Canvas）时，
  要求核心结构齐全：SurfaceView 子类声明 + init addCallback + surfaceCreated +
  surfaceDestroyed + run/while/onDraw 循环 + draw 实际绘制，缺一即 blocker。
- 纯工具/算法/纯 Activity 需求不触发（gameIntent=false 直接放行），避免误伤。
- 直击图65636：那种残缺代码现在当场打回。

### B1：Android SDK API 参数校验（sdkApiArityCheck）
- 新增：按括号深度提取参数串（extractCallArgs，支持 RectF(...) 嵌套括号，
  避免 [^)]* 在第一个 ) 截断导致误报）。
- 校验 drawCircle(4)/drawOval(4~5)/drawLine(5)/drawText(3~5)/drawRect(2/4/5)/
  drawColor(1~2)/lockCanvas(0)/unlockCanvasAndPost(1) 的参数个数，不符即 blocker。
- 命名参数幻觉拦截：drawRect/drawCircle 等出现 rectWidth=/height= 这种 Kotlin 命名参数
  （SDK Java 方法只接受按位置传参）→ blocker。
- 直击图65637 第 3 步两处编译错误：drawCircle 少 paint、drawRect 幻觉重载。

### 验证与交付
- `versionCode 87` / `versionName 7.5`，release 签名校验通过。
- 三批改动逐次 `compileDebugKotlin` 通过。
- 产物：`AI编程助手-v7.5-非分步审查与API校验-arm64-release.apk`、同名 `完整交付包.zip`。
- 真机建议：① 分步关跑贪吃蛇，残缺代码应被"游戏骨架不完整"打回；② 分步开 4 步档再跑，
  第 3 步若 drawCircle 少 paint / drawRect 用命名参数，会被"SDK 参数个数错/幻觉重载"打回重写。
- 取舍说明：B1 会比以前更严，可能多消耗 1 稿，但拿到的是能编译的代码——符合"先看准确性"。

---

## 第 75 章（v7.6）：底部状态固定 + 第 3 步动作级指令

真机截图（v7.5，4 步档）两个问题：
1. 底部绿色状态字"第 3 稿重写中… 359 tokens · 6.9 token/s"渲染在**消息气泡内**，
   代码流式增长时状态字跟着往下推，肉眼看着一直上下跳动。
2. 第 3/4 步 3 稿全挂：Point(-1) 参数不匹配、drawCircle 3 参、幻觉方法
   toIntPointXOfY/yOfPoint/intToDouble、占位字样——审查拦对了，但 critique 对这些
   只说"请重写完整代码"，2.6B 看不懂、原地打转。本版两项落地：

### 1. 底部实时状态栏固定位置（UI）
- 布局新增 `live_status` TextView，位于对话区与输入区之间（MaterialDivider 之后），
  默认 gone、单行省略。
- 生成中实时状态（token 数/速度/第几稿）写这个固定栏，**不再写消息气泡 status**——
  气泡内 status 会随代码增长不断下移造成跳动。
- 生成结束由 `setGeneratingUi(false)` 统一隐藏；完成后的终态仍写气泡 status 作历史记录。
- 效果：状态字固定在输入区上方，代码怎么滚它都不动。

### 2. 第 3 步治理（治本 + 兜底）
- **治本 — specCoreLoop 补齐 draw 完整正确示例**（Few-Shot）：
  明确"draw 只负责画、不做移动计算"，给出可直接照抄的 draw 方法：
  drawRect 坐标直接 `p.x * pointSize`、drawCircle 4 参带 paint、drawText 用 paint；
  明说 Point 只有 x/y 两坐标不能当方向用、direction 枚举本步用不到、
  禁止发明 toIntPointXOfY/yOfPoint/intToDouble 等辅助函数。
- **兜底 — buildCritique 动作级指令扩展**：此前只对"跑偏类/未定义变量"给具体动作，
  这次命中的"调用未定义方法/参数个数不匹配/SDK 参数错/占位"全落空泛兜底。
  新增 actionable 分支：命中这些 rule 时给出"删掉什么、改成什么写法"的具体动作 +
  可直接照抄的 draw 正确示例 + 可用骨架字段，不再是"请修正/请重写"。

### 验证与交付
- `versionCode 88` / `versionName 7.6`，release 签名校验通过。
- 两批改动逐次 `compileDebugKotlin` 通过。
- 产物：`AI编程助手-v7.6-状态固定与第3步治理-arm64-release.apk`、同名 `完整交付包.zip`。
- 真机建议：清空对话→4 步跑贪吃蛇：① 生成中绿色状态字固定在输入区上方不再跳；
  ② 第 3 步 draw 应直接写 `p.x * pointSize` 的 drawRect、无辅助函数；若被打回，
  critique 会给出"删掉幻觉函数、drawRect 5 参、drawCircle 4 参"的动作级指令。

---

## 第 76 章（v11.0）：html2apk、iappyxOS 桥接、手机 IDE 联动、删除小程序模式

### 需求
把 AI 生成的 HTML / Kotlin 代码在**手机上直接编译成 APK**，并集成 iappyxOS 能力，同时删除小程序页面。

### 关键决策（为什么不做端侧自己签名）
CodeAssist / PocketCode / AIDE / Kotlin Compiler 离线 IDE 都是**独立 App**，无法作为 SDK 嵌入本应用；
端侧 AXML 包名 patch + APK v2 签名 + PackageInstaller 这条链在真机上坑极多且沙箱无法验证。
最终方案：**本应用负责「AI 生成代码 → 导出标准项目 ZIP」，交给手机 IDE / Termux 的成熟编译链出 APK**。

### 落地内容
1. **删除小程序模式**：DevMode 枚举移除 MINI；LanguageGuard / CodeQualityGate / CodeReviewer /
   PromptLeakSanitizer / IntentRouter / ProjectExporter / ChatScreen / strings.xml 全部清理干净，
   UI 用 DevMode.values() 动态渲染自动少一项。compileDebugKotlin 通过。
2. **iappyxOS 桥接规范接入 Web 模式**：新增 IappyxSpec.kt 精简规范（~600 tokens，含 20 个常用 API），
   内联进 DevMode.WEB 提示词；新增 IappyxJsBridge.kt（window.iappyx 同构 JS 桥接）；
   新增 HtmlPreviewActivity（App 内 WebView 预览，注入桥接 + 控制台日志），设置抽屉 Web 模式显示「预览 HTML」入口。
3. **html2apk 套壳项目**：新增 Html2ApkExporter.kt，把生成的 HTML 注入 WebView 套壳 Android 项目
   （含 IappyxBridge 原生实现 + BRIDGE_SHIM），导出可编译 ZIP。
   **沙箱实测：该套壳项目用 Gradle 编译出 803K APK，v2 签名校验通过，index.html 正确打包。**
4. **手机 IDE 联动**：新增 PhoneIdeLauncher.kt，检测已安装 IDE（AIDE com.aide.ui / Termux com.termux /
   CodeAssist / PocketCode），导出后弹窗选择；精确 Intent + ACTION_SEND 通用分享 + Termux RUN_COMMAND
   三种方式；Termux 附 build.sh 一键编译脚本；SAF content Uri 解析绝对路径失败时自动走分享兜底。
5. **导出体验统一**：Android 模式导出可编译项目 ZIP、Web 模式导出 html2apk 套壳 ZIP，
   保存成功后统一弹「用手机 IDE 打开编译」对话框；SaveDialog 文案相应更新。

### 验证与交付
- versionCode 94 / versionName 11.0。
- 每步改动 compileDebugKotlin 通过；html2apk 套壳项目实编译出已签名 APK。
- 清理：删除 shellapk 半成品模块与 apksig 依赖（端侧签名路线放弃，避免无法验证的代码）。
- 产物：`AI编程助手-v11.0-html2apk与手机IDE联动-arm64-release.apk`、同名完整交付包 ZIP。
- 真机建议：Web 模式生成 HTML → 设置抽屉「预览 HTML」验证桥接 → 保存导出 → 选 CodeAssist/AIDE 打开编译；
  或先把导出的 ZIP 放到手机，打开 CodeAssist「导入项目」直接编译出 APK。

---

## 第 77 章（v11.1）：5 项 UI 细节修复（真机截图驱动）

按用户真机截图逐项修复：
1. **右上角图标被挡**：TopBar 模型胶囊过长把删除/设置图标挤出屏幕 →
   标题与胶囊均加 Ellipsis，胶囊改 `weight(1f)` 占满中间并截断长 gguf 文件名，图标固定永不被挤掉。
2. **键盘上输入框飘在中间**：enableEdgeToEdge + 默认 adjustPan 把整个窗口顶上去
   （TopBar 消失、输入框跑到屏幕中上部）→ Manifest 加 `android:windowSoftInputMode="adjustResize"`，
   键盘弹出时消息区自动压缩、输入框贴合键盘上方。
3. **设置改弹出式居中**：SettingsDrawer 从「贴右占满全高」的侧边抽屉改为居中 Card 对话框
   （contentAlignment=Center + fillMaxWidth(0.86f)），与模式/保存弹窗风格统一。
4. **AI 消息去掉最外层框**：MessageBubble 对 AI 消息不再用 Card 包裹，内容直接铺在背景上，
   仅代码块保留自身内框；用户消息仍保留气泡。
5. **用户短消息右对齐**：≤30 字的纯文本用户消息气泡宽度随内容收缩（上限 360dp），文字右对齐；
   长消息/含代码消息仍用 94% 宽气泡左对齐。

### 验证与交付
- versionCode 95 / versionName 11.1，compileDebugKotlin 通过，release 签名校验有效。
- 产物：`AI编程助手-v11.1-UI细节修复-arm64-release.apk`。

---

## 第 78 章（v11.2）：代码块行号修复 + 生成速度优化 + 根治 34GB 存储膨胀

### 1. 代码块行号错位（真机录屏发现）
现象：长代码行发生折行，行号只到 12、后面代码没行号；`content="width=device-width"` 被拆成多行各编一个行号。
根因：CodeBlock.kt 里行号栏和代码正文是两个独立 Text，`softWrap` 默认开启导致长行折行，
视觉行数 ≠ 逻辑行数，`horizontalScroll` 因 `width(IntrinsicSize.Min)` 形同虚设。
修复：两个 Text 都设 `softWrap=false`、去掉 `width(IntrinsicSize.Min)`，长行改为横向滚动、行号逐行 1:1 对齐。

### 2. 生成速度优化
录屏 token/s 从 4.8 降到 3.8。分析后确认这是 4B 模型 CPU 推理的硬件限制，UI 层不改推理引擎。
但发现一处纯浪费：旧实现每个 token 都 `lifecycleScope.launch(Dispatchers.Main)` 切主线程更新状态胶囊
（3~4 次/秒的协程调度 + 重组）。改为 `ChatViewModel.updateStreamAndLive()` 合并节流，
同一 80ms 窗口内一次 StateFlow 赋值同时发布代码正文和状态胶囊，去掉全部协程开销。

### 3. 根治 34.64GB 存储膨胀（用户截图驱动）
现象：应用信息显示存储占用 34.64GB，但 APK 仅 9.1M。
根因：`ensureModelFile()` 每次加载模型都把 GGUF 从 SAF 复制一份到 `filesDir/models`，
但从不删除历史副本——用户试过 3B/4B/MiniCPM 等多个模型（每个 2~4GB），累加就到 34GB。
修复：
- 加载新模型成功后调用 `pruneOldModelCopies(keepName)`，只保留当前这一份，删除所有其他历史 .gguf 副本。
- 设置抽屉新增「清理本地模型副本（占用 X MB）」入口：显示当前占用，点击先卸载模型、再删全部副本、清 prefs，下次需重新选模型。
- 启动自动装载路径不受影响（prefs 已清则不会误触发）。

### 验证与交付
- versionCode 96 / versionName 11.2，compileDebugKotlin 通过。
- 产物：`AI编程助手-v11.2-行号修复与存储瘦身-arm64-release.apk`。
- 用户提示：升级后首次加载任意模型会自动清掉旧副本，34GB 应回落到「当前模型大小 + 少量缓存」；
  也可随时在设置里手动清理。注意卸载/清理后下次启动需重新选择 .gguf 文件。

---

## 第 79 章（v11.3）：重写 prompt 膨胀瘦身 + 超长熔断（真机日志驱动）

### 现象（真机日志）
用户 3B 纯 CPU（gpu=0）生成日志：首稿 prompt len=197，重写稿 len 一路涨到 5134，
一稿生成耗时 249 秒；最后在 len=954 的长 prompt 生成中途进程被杀（无 native 崩溃栈，
availMB 从 5259 一路降到 1778、low=false）。v11.2 的 KT_PRUNE_OLD_MODEL 已验证生效（删掉 2381MB 旧副本）。

### 根因
1. basePrompt 重复拼接：CodeReviewer.buildCritique() 里 append("原始需求：").append(task)，
   外层 freshCtx 分支又拼 prompt0（含 basePrompt）→ 原始需求出现两遍。
2. 代码锚点 priorFullCode 把上一稿整份代码贴回 critique，长代码直接让 prompt 翻倍。
3. 长 prompt（5000+ 字）的 prefill 瞬间申请大块 KV，可能触发系统回收 → 进程被杀。

### 修复（保留准确性，不降稿数）
- buildCritique 的 task 参数由调用方决定：freshCtx 轮传空串（外层已带 prompt0），
  非 freshCtx 轮（沿用历史、无 prompt0）仍传 basePrompt。两种路径都不重复。
- 代码锚点截断到 3000 字符（首 1500 + 尾 1500，中间省略标记），保留报错附近结构。
- 超长熔断：下一稿拼出的 prompt > 4800 字符时，不再发起注定被杀的长 prefill，
  直接用当前稿照实兜底（带"未通过/残稿"标注）并 break。
- 未降低 maxAttempts，保持原有审查准确性。

### 验证与交付
- versionCode 97 / versionName 11.3，compileDebugKotlin 通过。
- 产物：`AI编程助手-v11.3-重写瘦身与熔断-arm64-release.apk`。
- 说明：3B 纯 CPU 约 2~3 token/s 是硬件限制，本版不碰推理引擎；
  提速来自消除重写循环里 3~4 倍的无效耗时与防止被杀。

---

## 第 81 章（v11.4）：修复空闲态顶部蓝色进度条常驻滚动

用户反馈：真机录屏中，未发送消息、界面"已就绪"的空闲状态下，标题栏下方
一条蓝色细线一直在来回滚动。

### 根因
顶部进度条显示条件为 `if (step.visible || isGenerating)`。当用户在设置里开启
「分步」模式后，`step.visible=true` 常驻；而空闲时 `stepStage=0`，
`step.progress = 0 / N = 0`，不满足 `> 0f`，于是回退取 `live.progress`，
其默认值为 `-1f`（约定"-1=不确定/转圈"）。`-1 < 0` 走到不带 progress 参数的
`LinearProgressIndicator`，即 Material3 的**不确定进度条**——一段滑块在轨道上
无限循环滚动。由于 `step.visible` 始终为 true，空闲态也一直显示并滚动。

### 修复（ui/ChatScreen.kt）
显示条件收紧为 `if (isGenerating)`：只在真正生成中渲染进度条；空闲态渲染
2dp `Spacer` 占位，不显示任何进度条。生成中若 `progress>=0` 用确定进度条，
否则才用不确定进度条（此时转圈是合理的，表示正在工作）。

### 验证与交付
- `versionCode 98` / `versionName 11.4`，release 签名校验通过。
- 产物：`AI编程助手-v11.4-进度条常驻修复-arm64-release.apk` 及完整交付包 ZIP。
- 真机建议：开/关分步模式下空闲态顶部均无蓝色条；发送消息生成时进度条正常出现。

---

## 第 82 章（v11.5）：默认联网 / 分步默认值 / 状态胶囊单行

用户要求三点：①所有模式下默认联网（开关保留）；②安卓模式默认开分步、其余默认关；
③底部「生成中」胶囊的 token 信息有时折成两行，优化为单行。

### ① 默认联网（开关仍在）
- `ChatViewModel._searchOn` 默认值 `false → true`；`syncAllUiFromState()` 启动时
  同步 `vm.syncSearchOn(true)`。设置抽屉里的「联网搜索」开关原样保留，用户可随时手动关闭。
- 联网仍是「开关 + 触发词判断」双条件：`SearchHelper.shouldSearch/shouldSearchChat`
  决定了纯时间/常识类问题不实际联网，避免每条都检索。

### ② 分步默认值随模式
- 启动：`syncAllUiFromState()` 改为 `vm.syncStepOn(devMode == DevMode.ANDROID)`。
- 切模式：`switchMode()` 原来只在「离开安卓」时关分步；现补齐「进入安卓」自动开
  （`if mode==ANDROID && !stepOn → setStepEnabled(true)`），离开 Web/聊天仍自动关并提示。

### ③ 状态胶囊单行化
- 根因：`StatusPill` 左侧 label 的 `Text` 没有 `maxLines`，空间不足时
  「生成中… 108 tokens · 5.9 token/s」的 `token/s` 掉到第二行。
- 修复：label 加 `maxLines=1 + Ellipsis`；状态文案精简（去掉省略号、`token/s→tok/s`、
  「第 N 稿重写中…」→「第N稿重写」）；两侧文本间补 8dp 间距，stepText 同样限单行省略。

### 验证与交付
- `versionCode 99` / `versionName 11.5`，release 签名校验通过。
- 产物：`AI编程助手-v11.5-默认联网与分步优化-arm64-release.apk` 及完整交付包 ZIP。
- 真机建议：三模式默认联网开关均开、可手动关；进安卓分步自动开、切 Web/聊天自动关；
  生成中胶囊 token 始终单行显示。

---

## 第 83 章（v11.6）：顶部栏两行布局 + 分步移到模型名右侧 + token 完整名称

用户要求：①模型名称移到「AI 编程助手」标题下面；②分步进度移到模型名称最右边；
③底部生成中胶囊的 token 不要精简名称（保留完整 `token/s`）；④去掉顶部蓝色进度条。

### ① 顶部栏改两行（ui/ChatScreen.kt）
- `TopBar` 由单行 `Row(56dp)` 改为 `Column`：
  - 第一行：标题 + 清空 + 设置图标（46dp）。
  - 第二行：模型状态胶囊（weight 1f，左）+ 分步进度文字（最右，仅生成中显示）。
- 调用处传 `stepText = if (isGenerating) step.text else ""`。

### ② 分步进度位置
- 原「分步生成：第 X/Y 步进行中…」在底部悬浮胶囊右侧，现移到顶部第二行最右端。
- 底部胶囊 `StatusPill` 移除 `stepText` 参数，只显示 token 信息。

### ③ token 完整名称
- 撤销 v11.5 的 `tok/s` 精简，恢复 `token/s` 与「生成中… / 第 N 稿重写中…」原措辞。
- 单行防换行仍保留 `maxLines=1 + Ellipsis`，不再靠缩短文案避免折行。

### ④ 去掉顶部蓝色进度条
- 删除 ChatScreen 中 `if (isGenerating) LinearProgressIndicator(...)` 整段，改为 2dp `Spacer` 占位。
- 生成进度改由「标题右侧分步文字」+「底部 token 胶囊」呈现，不再有顶部蓝线。
- 同步移除不再使用的 `LinearProgressIndicator` / `CircularProgressIndicator` import。

### 验证与交付
- `versionCode 100` / `versionName 11.6`，release 签名校验通过。
- 产物：`AI编程助手-v11.6-顶栏布局与完整token-arm64-release.apk` 及完整交付包 ZIP。
- 真机建议：顶部标题下方显示模型胶囊、其右侧显示分步进度，无蓝色进度条；底部胶囊 token 为完整 `token/s` 且单行。

---

## 第 84 章（v11.7）：模型显示名结构化为「前缀-参数 量化」

用户反馈：顶部模型胶囊显示 `qwen3-1796113934494.gguf · CP…` 这种带时间戳的原始文件名，
要求改为「大模型前缀-参数-量化」格式，如 `Qwen3-4B Q4_K_M`。

### 实现（MainActivity.kt）
- 新增 `formatModelLabel(familyRaw, sizeLabel, quantRaw, fileFallback)`：
  - **前缀**：从 `general.name`/文件名提取模型族，按 `-` 与空白切分，丢弃纯数字时间戳段、
    量化代号（q4_k_m 等）、参数段（4B/2.6B），再经 `normalizeModelFamily` 规范化大小写
    （qwen3→Qwen3、minicpm5→MiniCPM5、deepseek-r1→DeepSeek-R1 等）。
  - **参数**：优先 `general.size_label`（如 4B），不合规时回退文件名里的参数段。
  - **量化**：`quantName(fileType)` 的结果，去掉「（推荐）」中文括号后缀，只留 Q4_K_M 代号。
- 量化代号整体保留：切分时只按 `-` 和空白，不用 `_`，避免 `Q4_K_M` 被拆成 Q4/K/M。
- 删除不再使用的 `shortLabel`。
- 详情三行（`modelInfoText`）保持不变，只改胶囊显示名。

### 多场景验证（Python 等价逻辑）
| 原始文件名 | 显示名 |
|---|---|
| qwen3-1796113934494.gguf | Qwen3-4B Q4_K_M |
| MiniCPM5-2.6B.gguf | MiniCPM5-2.6B Q4_K_M |
| deepseek-r1-7B-Q5_K_M.gguf | DeepSeek-R1-7B Q5_K_M |
| llama3-8B-Q4_K_M.gguf | Llama3-8B Q4_K_M |

### 验证与交付
- `versionCode 101` / `versionName 11.7`，release 签名校验通过。
- 产物：`AI编程助手-v11.7-模型名结构化-arm64-release.apk` 及完整交付包 ZIP。
- 真机建议：加载模型后顶部胶囊显示 `Qwen3-4B Q4_K_M` 这类结构名，不再是一长串时间戳文件名。

---

## 第 85 章（v11.8）：修复 Web 模式照抄示例、只输出 Hello World 占位方块

用户反馈：在 Web 模式让助手生成页面/游戏，生成的 HTML 却是一个「Hello World」标题 +
canvas 里一个静止方块（注释还写着 green square、颜色却是 `#4FC3F7`），几乎是把 prompt 里
的「参考结构」示例原样照抄，没有任何真实功能。

### 根因
`DevMode.WEB` 的 prompt 里给了一段**完整可运行的示例 HTML**（标题写死"示例"、
画一个 20×20 方块），对 1.5B 小模型而言这段太像标准答案，会直接照抄并只改标题/配色，
而不是按用户真实需求实现功能。

### 修复
1. **prompt（DevMode.kt）**
   - 删掉可照抄的完整示例，改成只说明标签组织方式的**空骨架**（标题/样式/脚本处写
     「按用户需求填写」，不给具体方块和颜色）。
   - 新增第 6、7 条强约束：必须真正实现用户要求的功能，禁止照抄示例里的方块/Hello World/
     示例文字；要游戏就必须写完整交互逻辑（输入、状态、更新、渲染、结束判定）。
   - 消除矛盾：原文「可用 CDN 引入 Vue」与 iappyxOS「不依赖 CDN」冲突，统一为
     「必须用原生 JavaScript、不依赖任何 CDN」。
2. **质量闸门（CodeQualityGate.kt）**
   - Web 模式新增兜底检测：同时满足「出现 Hello World」且「无任何交互事件
     （addEventListener/onclick/oninput/键盘/触摸/指针）」→ 判为占位 demo，触发重写。
   - 判定刻意保守，正常功能页几乎都有交互，不会被误伤。

### 验证与交付
- `versionCode 102` / `versionName 11.8`，release 签名校验通过。
- 产物：`AI编程助手-v11.8-Web反照抄修复-arm64-release.apk` 及完整交付包 ZIP。
- 真机建议：Web 模式要求做某页面/游戏，输出应是完整可运行、有真实交互的 HTML，
  不再是一段 Hello World 静止方块。

---

## 第 86 章（v11.9）：端侧「一键出包」——HTML 直接打包签名成可安装 APK

用户要求参考 Yamini/PocketCode 那类「手机上直接把自然语言生成的应用打包签名成 APK，
无需 PC / Java / Termux」。先在 Web 模式落地最稳的一条路径：HTML → 套壳 APK。

### 技术路线（先做 B，再择机做 A）
完整通用 Kotlin 端侧编译（A 方案）有硬约束：aapt2 官方只有 x86_64 无 arm64、
Android 10+ 禁 execve 私有目录二进制（W^X）、工具链 ~119MB 与瘦身冲突。
因此先做 B：**把重工具链的编译移到构建期（PC 沙箱），端侧只做轻量组装 + 签名**。

- 沙箱预编译的壳组件（内置 assets/shell/，共 2.3MB，一次性）：
  - `classes.dex`：WebView Activity + iappyx 桥接 + kotlin-stdlib（自包含）
  - `shell-res.apk`：aapt2 编译好的二进制 AndroidManifest + resources.arsc
  - `signing.jks`：固定签名密钥（保证覆盖安装签名一致）
- 端侧运行时（OnDeviceApkBuilder.kt）：
  1. 读壳组件 + AI 生成的 HTML；
  2. ZipOutputStream 组装未签名 APK（dex 用 STORED、html 用 DEFLATED）；
  3. **apksig 纯 Java 库**（485KB，无 native 依赖、无 java.nio.file/sun.*）签名 v1+v2+v3；
  4. FileProvider + ACTION_VIEW 拉起系统安装器。

### 沙箱验证结论（全部实测通过）
- Kotlin→class→d8 dex→aapt2 资源→打包→apksigner verify：v2/v3 通过。
- apksig 库端侧签名产出的 APK：apksigner verify 通过（v2/v3）。
- 不 zipalign 也能签名安装（zipalign 只影响性能，非安装必需）。
- apksig 字节码依赖检查：无 java.nio.file、无 sun.*，Android 可安全运行。
- 最终壳 APK 实测 701KB，含桥接 + 用户 HTML，badging 正常。

### UI
Web 模式设置抽屉新增「一键生成 APK（端侧打包安装）」，与「预览 HTML」并列。
Manifest 新增 REQUEST_INSTALL_PACKAGES 权限 + FileProvider（file_paths.xml）。

### 已知限制
- 包名固定 com.example.webapp：同一手机只能装一个「一键出包」应用，再装会覆盖旧的。
- 摄像头/定位/HTTP 在套壳里是占位实现；存储/剪贴板/通知/震动可用。
- 真机安装需用户允许「未知来源」；签名密钥内置，所有用户共用同一 debug key。
- R8 会混淆 apksig 类名（正常安全），已加 -keep 规则防未来误删。

### 验证与交付
- `versionCode 103` / `versionName 11.9`，release 签名校验通过。
- 产物：`AI编程助手-v11.9-端侧一键出包-arm64-release.apk` 及完整交付包 ZIP。
- 真机建议：Web 模式生成 HTML → 设置里「一键生成 APK」→ 等待打包 → 系统安装器拉起 →
  安装后打开验证交互；首次需允许未知来源安装。

---

## 第 87 章（v12.0）：A 方案落地——安卓模式用 CodeAssist 完成端侧 Kotlin 编译 / D8 / 打包 / 签名

用户拍板 A 方案技术路线：**不自己内嵌编译工具链**，而是复用手机上已安装的 CodeAssist，
把 Kotlin 编译器 + Java 编译器 + D8 dexing + 打包 + APK 签名这条链**全部留在手机**完成。

### 为什么这次能做 A（而 v11.9 时暂缓）
- v11.9 暂缓原因：aapt2 官方只有 x86_64 无 arm64、Android 10+ 禁 execve 私有目录二进制（W^X）、
  完整工具链 ~119MB 与 App 瘦身冲突，沙箱也无法验证真机 ART。
- v12.0 解法：CodeAssist（Google Play id `com.tyron.code`，开源 tyron12233/CodeAssist）
  已把上述工具链做成**端侧 App**，并在其 Manifest 里公开导入入口：
  `ACTION_VIEW + mimeType application/zip` 的 intent-filter，注释原文
  "Import a project from a .zip (a downloaded repository, a wizard's output)"。
  本应用只负责「AI 生成 Kotlin → 导出标准 Gradle 项目 ZIP → 精确交给 CodeAssist」，
  零工具链体积、零 W^X 风险、全在手机。

### 关键修正（不透传旧 bug）
1. **包名纠错**：旧值 `com.coding.codeassistant` 是错的，永远检测不到安装；改为官方 `com.tyron.code`。
2. **跳转方式纠错**：旧代码用 `ACTION_SEND` 分享 zip，但 CodeAssist 的 SEND filter 只收
   text / json / xml，zip 根本不会出现在分享面板；改为 `ACTION_VIEW` + `application/zip` + `setPackage`。
3. **包可见性**：Manifest 新增 `<queries>` 声明 com.tyron.code / com.aide.ui / com.termux，
   否则 Android 11+ 下 getPackageInfo / startActivity 被 PackageManager 拦截。

### 落地内容
- `PhoneIdeLauncher.kt`：新增 `PACKAGE_CODEASSIST`、`isCodeAssistInstalled()`、
  `openZipInCodeAssist()`（精确 VIEW + zip）；修正 KNOWN_IDES 里的包名与描述。
- `MainActivity.kt`：新增 `buildAndroidApkWithCodeAssist()`——检测安装 → 未装弹商店引导 →
  已装则 `ProjectExporter.export(messages, isAndroid=true)` 生成标准 Gradle 项目 →
  写 cacheDir/codeassist/GeneratedApp.apk.zip → FileProvider content Uri → 精确拉起 CodeAssist；
  失败自动退回通用分享。导出后 IDE 选择对话框里 CodeAssist 项也走精确 VIEW。
- `ChatScreen.kt`：Android 模式设置抽屉新增「用 CodeAssist 编译 APK（端侧 / 全在手机）」入口。
- `AndroidManifest.xml`：新增 queries；`file_paths.xml` 新增 cache-path codeassist/。
- 版本号：versionCode 104 / versionName 12.0。

### 验证与交付
- `compileDebugKotlin` 通过。
- 产物：`AI编程助手-v12.0-CodeAssist端侧编译-arm64-release.apk` 及完整交付包 ZIP。
- 真机使用：Android 模式生成 Kotlin → 设置抽屉「用 CodeAssist 编译 APK」→
  项目 ZIP 导入 CodeAssist → 点其运行按钮即端侧编译 / 签名 / 安装（全程离线，无需 PC）。
- 与 B 方案并存：Web 模式「一键生成 APK」仍走内置 apksig 端侧打包；
  Android 模式的通用 Kotlin 编译走 CodeAssist。两条路径互补。

---

## 第 88 章（v12.1）：修复「代码不追随」——生成时屏幕停在代码块开头

真机录屏反馈：Web 模式生成 index.html 时，底部 token 从 356 涨到 378，但屏幕始终停在
代码块第 1~30 行，看不到最新生成的内容。

### 根因
自动滚动调用 `animateScrollToItem(messages.lastIndex)`，它默认把目标 item 的**顶部**
对齐视口顶部。而流式生成的代码是「同一条超长消息 item 内部不断往下增长」——
滚到该 item 顶部 = 永远停在代码开头，最新行在视口下方看不见。

伴生问题：`atBottom` 旧判断只看「最后可见 item 的 index」，超长代码块无论是滚到开头
还是末尾，它都是「最后一个可见 item」，导致判断恒为 true，无法正确识别用户在代码
中间上滑查看的状态（不过本章修复主要解决「不追随」，用户上滑暂停逻辑保持宽松容差
以避免增长瞬间误判）。

### 修复（ui/ChatScreen.kt）
1. **末尾 1dp 锚点**：LazyColumn 在消息列表后加一个 `item(key="bottom_anchor"){ Spacer(1.dp) }`。
2. **滚动目标改为锚点**：`scrollToBottom()` 由 `animateScrollToItem(lastIndex)` 改为
   `animateScrollToItem(messages.size)`（锚点 index）。锚点是最后一项，滚到它会被 clamp
   到列表最大滚动位置 = 绝对底部，最新生成行始终可见。回到底部按钮同样复用此逻辑。
3. 保留 60ms 防抖合并连续快照。

### 验证与交付
- `compileDebugKotlin` 通过。
- 版本号 versionCode 105 / versionName 12.1。
- 产物：`AI编程助手-v12.1-代码追随修复-arm64-release.apk` 及完整交付包 ZIP。
- 真机建议：Web / Android 模式生成代码，确认代码块随生成持续向下滚动、最新行可见；
  手动上滑查看历史代码时应暂停追随并出现「回到底部」箭头，点箭头回到最新行。

---

## 第 89 章（v12.2）：修复 Web 打包失败（JKS not found）+ 模型名偶变原始文件名

真机反馈两问题：
1. Web 模式「一键生成 APK」报 `打包失败: KeyStoreException: JKS not found`；
2. 左上角模型胶囊偶尔显示 `qwen3-1796124019706.g...`（原始文件名）而非结构化名。

### 问题 1 根因与修复
- 根因：`OnDeviceApkBuilder.loadSigningConfig()` 用 `KeyStore.getInstance("JKS")` 读
  `signing.jks`。但该 jks 实际是 **PKCS12** 格式（keytool 显示 type=PKCS12）；沙箱 JVM
  同时兼容 JKS/PKCS12 所以验证通过，真机 Android 无 JKS provider，必然抛异常。
  即便改成 PKCS12，Android 各版本 provider 的别名/密码处理仍有差异。
- 修复：彻底绕开 KeyStore —— 把同一把密钥预先导出成 PKCS8 私钥 + X509 证书 DER
  （`assets/shell/signing-key.p8` + `signing-cert.der`，791B/1.2KB），
  端侧用纯 `java.security`（KeyFactory + CertificateFactory）加载。
  Android 全版本支持，且与原 JKS 同一密钥 → 覆盖安装签名一致。
- 沙箱验证：DER 私钥与证书公钥匹配（SHA256withRSA verify=true）；
  apksig 8.5.2 用该 DER 成功构建 SignerConfig。

### 问题 2 根因与修复
- 根因：`ChatViewModel.syncModelText(text)` 把 text 同时写进 `label` 和 `detail`。
  联网搜索结束时 `setModelText(modelInfoText)`，而 modelInfoText 以 `modelFile.name`
  （原始文件名带时间戳）开头 → 胶囊 label 被覆盖成 `qwen3-<时间戳>.g...`。
  因为只在触发联网搜索时发生，表现为「有时」。
- 修复：`syncModelText` 只更新 `detail`，不再动 `label`。胶囊短名只在
  `syncModelInfo()` 时由 `formatModelLabel()` 结构化生成，加载/搜索进度只进详情区。

### 验证与交付
- `compileDebugKotlin` 通过；DER 密钥/apksig 构建沙箱验证通过。
- versionCode 106 / versionName 12.2。
- 产物：`AI编程助手-v12.2-打包与模型名修复-arm64-release.apk` 及完整交付包 ZIP。
- 真机建议：Web 模式生成 HTML → 一键生成 APK，确认能打包安装；
  触发联网搜索后确认左上角模型名仍是结构化短名（如 Qwen3-4B Q4_K_M）。

---

## 第 90 章（v12.3）：修复「要写软件却弹游戏提示」+ 确认 CodeAssist 集成

真机反馈：Android 模式输入「制作一个记事本软件」，审查却弹出
「【游戏骨架不完整】这份代码看起来是自定义 SurfaceView 游戏……建议打开分步开关」，
用户被强塞游戏提示。

### 两层根因
1. **System Prompt 把 Android 模式绑死在游戏**：`DevMode.ANDROID.prompt` 通篇
   「游戏/动画铁律」+ 完整 GameView 范例，小模型照抄，记事本也被写成 SurfaceView 游戏。
2. **审查器误判**：`CodeReviewer.fullFileStructureCheck()` 只要代码里出现 `Canvas`
   就判为游戏意图，强套 GameView 骨架检查，缺一就报「游戏骨架不完整」。
   审查器完全不看用户原始需求，且 `Canvas` 在记事本自绘 UI 里极常见。

### 修复
- `DevMode.kt`：ANDROID prompt 顶部新增【最重要·按真实需求实现】——常规应用
  （记事本/计算器/列表/表单/设置页）用 EditText/TextView/Button/RecyclerView 等常规 View，
  在 onCreate 里 setContentView，**禁止**写 SurfaceView/GameView/lockCanvas；
  只有明确要游戏/动画/自定义画布时才用游戏骨架。原「游戏铁律」降为通用铁律，
  GameView 范例标注「仅明确要游戏时参考」。
- `IntentRouter.isGameRequest()`：共享的游戏需求判定（保守策略，只认明确游戏词）。
- `CodeReviewer.review()` 新增 `userRequest` 参数并透传给 `fullFileStructureCheck()`；
  后者改为：用户明确不是游戏 → 直接跳过游戏骨架检查；`userRequest` 为空的旧调用
  退回到「SurfaceView 类声明 + 渲染循环」强特征判断，不再单凭一个 Canvas 误伤。
- `MainActivity.runGeneration()` 审查调用传入 `basePrompt`（用户原始需求）。

### CodeAssist 集成状态（用户问询）
**已集成（v12.0 起）**。设置抽屉「用 CodeAssist 编译 APK（端侧 / 全在手机）」即入口：
- 官方包名 `com.tyron.code`；精确 `ACTION_VIEW + application/zip` 导入标准 Gradle 项目；
- Android Manifest 已声明 `<queries>` 包可见性；未安装时引导去应用商店。
- 复用 CodeAssist 端侧工具链（Kotlin 编译器 + D8 dexing + 打包 + APK 签名，全在手机，A 方案）。
- 与 Web 模式内置 apksig 打包（B 方案）并存，两条路径互补。
- 使用前提：需先在手机安装 CodeAssist，首次导入项目时允许其访问。

### 验证与交付
- `compileDebugKotlin` 通过；versionCode 107 / versionName 12.3。
- 产物：`AI编程助手-v12.3-按真实需求生成-arm64-release.apk` 及完整交付包 ZIP。
- 真机建议：Android 模式输入「制作一个记事本软件」，确认不再弹游戏提示、
  生成常规 View 实现的记事本；输入「做个贪吃蛇游戏」仍走 SurfaceView 游戏骨架。

---

## 第 91 章（v12.4）：借鉴 CodeAssist 端侧工具链——Java 模式真编译 APK（测试版）

用户要求把 CodeAssist 的端侧编译能力「借鉴」进本地 AI 助手，实现 AI 写完软件后在 App 内直接出可安装 APK，零外部依赖、不弹窗。

### 可行性调研结论（实测）
- CodeAssist 的端侧链 = ecj（Java 编译器）+ D8（dexer）+ apksig（签名），均为纯 Java，可在 ART 进程内跑。
- Kotlin 编译器 dex 化后 80MB+，且 CodeAssist 靠十几条 ASM 字节码 patch（ArtPatchPass.kt：
  sun.misc.Unsafe / ClassValue / VarHandle / java.beans.Introspector / API33-34 方法缺失 / Android12 SIGSEGV 等）
  才跑通——这些靠真机 logcat 逐条试出，沙箱无法复刻。故端侧真编译**只支持 Java**。
- 沙箱全链路验证通过：ecj batch 编译 Java→class（不依赖 javax.tools）→ D8 转 dex（dexdump 有效）
  → 套壳 + apksig 签名 → 12KB APK，v2/v3 签名校验通过、badging 确认 com.example.webapp.MainActivity 可启动。

### 实现
- 新增 `DevMode.JAVA` 模式：prompt 强制 `package com.example.webapp` + `class MainActivity extends Activity`
  + 纯标准 API + 纯代码 UI，对齐预编译壳 Manifest，从而**完全绕开 aapt2**（无资源编译）。
- 新增 `OnDeviceJavaCompiler.kt`：assets/compiler 内置 ecj.dex(3MB) + d8.dex(8MB) + android-stub.jar(26MB)
  + facade.dex(4.6KB)；端侧解压 → DexClassLoader 加载 → 反射调用 CompilerFacade.compileToDex（不 System.exit）。
- 新增 `OnDeviceApkBuilder.buildFromDex()`：编译产出的 dex + shell-res.apk → apksig 签名 APK。
- CodeReviewer / LanguageGuard / CodeQualityGate 补齐 JAVA 分支（Java 语法由 ecj 兜底，静态审查只查固定包名/主类契约）。
- 设置抽屉 Java 模式新增「端侧真编译 APK（Java · 测试版）」入口。

### 使用前提与风险（务必知悉）
- 需先在「选择对话模式」切到 Java 模式，生成代码后点设置抽屉的端侧真编译入口。
- ⚠️ **真机 ART 兼容性未完全验证**：CodeAssist 为这套工具做了十几条 patch，本测试版未包含。
  部分机型/API 可能出现 NoSuchMethodError / VerifyError / 编译失败。出问题请用 logcat 标签
  `OnDeviceJavaCompiler` 抓日志反馈，以便逐条补 patch。
- 体积：App 12MB → 约 50MB（内置编译器组件，首次解压到 filesDir/compiler）。

### 验证与交付
- `compileDebugKotlin` 通过；沙箱端到端（编译→dex→签名→badging）全通过。
- versionCode 108 / versionName 12.4。
- 产物：`AI编程助手-v12.4-端侧真编译Java-arm64-release.apk` 及完整交付包 ZIP。

---

## 第 92 章（v12.5）：修复「记事本吐贪吃蛇」与「Java 模式审查错误」

真机反馈两个复现问题：① Android 模式输入「制作一款记事本软件」，模型仍输出贪吃蛇（Snake/Food/Ground）；
② Java 模式输入同样需求，正确 Java 代码被判「输出错误语言（package com.example.webapp）」，连续 3 稿打回后停止重试。

### 根因与修复

**问题 ② Java 模式误判（LanguageGuard）**
- 根因：`LanguageGuard.forMode(DevMode.JAVA)` 把**正确 Java 代码的特征**
  （`package com.example.webapp` / `public class MainActivity` / `import android.app.Activity`）配成了违规特征。
  Guard 的语义是「命中 pattern = 错误语言」，于是模型一写出正确 Java 就被判外语、清 KV 重写，3 稿全废。
  同理 `CodeQualityGate` 调用不带 mode，拿 Android 禁止的 `extends / public void` 去审合法 Java。
- 修复：新增 `forbiddenPatterns(mode)` 集中定义各模式**禁止**的语言特征（Java 模式禁 Python/C/HTML/Kotlin，
  不再包含任何 Java 自身特征），Guard 与质量闸共用；`findForeignLanguage(text, mode)` 必须传模式。
  另把质量闸里硬编码的 ` ```kotlin ` 打回指令改为按模式输出正确围栏。

**问题 ① 记事本吐贪吃蛇（三重根因）**
- 根因 1：安卓模式**默认开分步**，而 `MainActivity` 的分步模板（`specSkeleton` / `fourStepSpecs` /
  `twentyStepSpecs` 等）**全部是贪吃蛇专用**（`data class Point` / `enum Direction` / `snake` / `food` /
  `moveSnake`），模型被强引导写游戏——这是此前只在提示词层面「去游戏化」无效的根本原因。
- 根因 2：`DevMode.ANDROID` 主提示词仍保留 20 行 `SurfaceView/GameView` 游戏骨架范例，2.6B 强照抄。
- 根因 3：审查器只有「游戏需求→检查游戏骨架」的正向闸，v12.3 修复后非游戏需求直接跳过全部游戏检查，
  真正的贪吃蛇代码反而畅通无阻。
- 修复：
  1. 分步模板按需求分流：`IntentRouter.isGameRequest(stepTask)` 为真才用游戏模板，
     否则用新增的 `fourAppSpecs`（数据模型→本地存储→界面交互→Activity 挂载，常规 View + SharedPreferences）。
     非游戏分步注入专用 `nonGameStepPrompt`（刻意不含任何游戏词）。
  2. 移除 ANDROID 主提示词的游戏骨架范例，强化「按真实需求实现、记事本绝不能写成贪吃蛇」。
  3. `CodeReviewer` 新增反向闸 `nonGameButGameCodeCheck`：非游戏需求若同时命中「游戏类声明 /
     SurfaceView+lockCanvas / SurfaceHolder 回调」三类强特征中的两类，判 blocker 整稿打回。
     只认 `class` 声明，避免模型在注释里复述禁令被误伤；明确游戏需求不触发。

### 验证与交付
- 沙箱逻辑回归 8 项全通过：Java 正确代码不再被判外语；Java 中 Python/Kotlin 仍被拦；
  Android 仍拦 Java；Web 仍拦 Android；记事本需求+贪吃蛇代码被反向拦截；记事本需求+正常代码不误伤；
  明确游戏需求+贪吃蛇代码放行。
- versionCode 109 / versionName 12.5。
- 产物：`AI编程助手-v12.5-意图修复-arm64-release.apk` 及完整交付包 ZIP。

---

## 第 93 章（v12.6）：普通软件按需关分步，游戏保留分步

### 背景
用户反馈：「普通软件需要分步吗？」——v12.5 为了兼容「安卓模式默认开分步」，给普通软件加了一套
4 步通用应用模板（数据模型→存储→界面→Activity）。但这套模板对记事本这类常规软件是多余负担：
要连点 4 次「下一步」、代码被拆成多个文件需自己拼、反而容易出现跨文件类型不一致。

### 结论与实现
分步模板本就是为 2.6B 写**游戏**设计的权宜之计（Point→GameView→Activity 的多方法拆解），
普通软件一次性生成更连贯。故改为**按需求自动决定**：
- `onSend()` 入口用 `IntentRouter.isGameRequest(userMsg)` 判定：非游戏需求且分步开着时，
  自动 `setStepEnabled(false)` 并 Toast 说明「普通软件已自动关闭分步，将一次性生成完整代码；
  游戏需求会保留分步」。游戏/动画需求不受影响，仍走原游戏分步模板。
- 删除 v12.5 的 `nonGameStepPrompt` / `appSpecXxx` / `fourAppSpecs` / `activeSpecs` 分流代码，
  `stepTemplates` 等恢复为固定游戏模板，代码更简单。
- 「建议开分步」Toast 只在游戏需求时弹出，不再误导普通软件用户。
- v12.5 的核心修复全部保留：Java 语言守卫误判修复、ANDROID 主提示词去游戏范例、
  `nonGameButGameCodeCheck` 反向闸（记事本吐贪吃蛇时整稿打回）。

### 验证与交付
- `assembleRelease` 通过；versionCode 110 / versionName 12.6。
- 产物：`AI编程助手-v12.6-按需分步-arm64-release.apk` 及完整交付包 ZIP。

---

## 第 94 章（v12.7）：修复真机端侧编译「Writable dex file」失败（全面审查）

真机反馈：Java 模式端侧编译记事本时报错 `端侧编译失败：Writable dex file '/data/user/0/com.example....'`。

### 根因（真机专属，沙箱验证没暴露）
- 这是 **Android 10+/14 的 ART 安全限制**：系统禁止加载「可写的」dex 文件，违反即抛
  `java.lang.SecurityException: Writable dex file ... is not allowed`。App 的 minSdk=33/targetSdk=34 均受影响。
- `OnDeviceJavaCompiler.ensureComponents()` 把编译器 dex（ecj.dex/d8.dex/d8_2.dex/facade.dex）
  从 assets 解压到 `filesDir/compiler/`，解压出来的文件默认**可写**；
  `DexClassLoader` 加载这些可写 dex 时立刻被 ART 拒绝——**还没开始编译用户代码就失败**。
- 沙箱用 PC JVM + jar 反射验证，不走 ART 的 DexClassLoader，所以 v12.4 的端到端验证全通过，
  真机却必然失败。这是「测试版需真机反馈」的典型案例。

### 修复（`OnDeviceJavaCompiler.kt`）
1. `ensureComponents()` 对每个解压出的 `.dex` 调用 `setReadOnly()`，并每次进入都确保只读
   （覆盖旧版本遗留的可写文件，兼容升级场景）。
2. 显式创建 `dexOptDir`（DexClassLoader 的 optimizedDirectory，即 odex 输出目录）并检查其存在，
   避免目录缺失导致的同类写入失败。
3. 把 `DexClassLoader` 构造纳入 `try` 块，异常统一包装为 `CompileException`，不再裸异常冒泡到 toast。

### 全面审查结论（其余项均无问题）
- 沙箱重跑 ecj→D8 完整链路：Java 源码→class→classes.dex 成功（D8 34.0.0，`--min-api 24`）。
- `android-stub.jar` 5720 个类，Activity/EditText/Button/TextView/LinearLayout/ListView/
  ArrayAdapter/SharedPreferences/Bundle/Context/View 等关键类齐全，不会因缺类编译失败。
- 截图中的记事本代码（setOnClickListener/StringBuilder 等）是标准 Java，ecj `-source 17` 可编译。
- APK 构建器（apksig v1+v2+v3 签名）、DER 签名密钥、FileProvider 安装链路均无同类隐患。
- Java 审查契约（固定包名 + MainActivity）保持不变。

### 验证与交付
- `assembleRelease` 通过；versionCode 111 / versionName 12.7。
- 产物：`AI编程助手-v12.7-真机编译修复-arm64-release.apk` 及完整交付包 ZIP。
- ⚠️ 剩余真机风险：D8/ecj 在 ART 上可能仍需 CodeAssist 的个别字节码 patch（如 java.nio.file）；
  若本次修复后仍有报错，请用 logcat 标签 `OnDeviceJavaCompiler` 反馈具体堆栈。

---

## 92. v12.8 —— Few-Shot 动态注入（小模型生成准确度优化）

### 需求与实现
用户提供 Few-Shot 机制：向模型发送请求时，按当前模式在 Prompt 最前面垫入对应黄金代码模板，
格式为：`请参考以下代码规范格式输出：\n{模板}\n请按照上述规范，完成以下需求：{用户输入}。`

新增 `FewShotTemplates.kt`：
- 三份**完整闭合、可编译**的黄金模板（ANDROID=Kotlin 原生 View 记事本、WEB=单文件 HTML
  iappyxOS 深色主题、JAVA=端侧真编译契约 MainActivity），每份约 1K 字符；
- 模板刻意用常规应用（记事本）范例，不含 SurfaceView/GameView/Snake 等游戏词，杜绝照抄出贪吃蛇；
- 无 `$` 插值符与 TODO 空壳；CHAT 模式无代码模板，原样返回不污染对话。
- `wrap(mode, userRequest)` 严格按用户格式拼接；`goldenFor(mode)` 供熔断估算复用。

### 接入点（MainActivity.runGeneration）
- 统一在 `engine.sendUserPrompt` 调用点包装：首稿/重写稿/续写稿都带规范锚点；
  仅 `intent == CODE` 时注入，聊天/问候不垫。
- 超长 prompt 熔断的 `nextPromptLen` 估算计入黄金模板长度，避免带模板的真实 prompt
  越过 4800 字符阈值却没拦住（日志曾出现长 prefill 生成中途进程被杀）。
- 新增面包屑 `KT_FEWSHOT mode=... wrappedLen=...` 便于真机核验注入是否生效。

### 设计权衡
黄金模板会增加每次请求的 prefill 长度（约 1K 字符 / 数百 token）。已在 v12.7 日志里看到
attempt 生成 57 分钟的上下文膨胀问题，故模板刻意精炼；若真机因模板变慢，可在
`FewShotTemplates` 里进一步缩短模板，或改为仅在首稿注入。

### 验证与交付
- 沙箱验证：三模板围栏闭合、无 `$`、无游戏词、文件头齐全；包装格式逐字符匹配用户模板，全部通过。
- versionCode 112 / versionName 12.8。
- 产物：`AI编程助手-v12.8-FewShot注入-arm64-release.apk` 及完整交付包 ZIP。

---

## 93. v12.9 —— 四模式路由（小模型能力适配）

### 需求与实现
按用户需求实现四种「模式路由」：切换模式时动态替换底层 System Prompt 并开启对应拦截器。

1. **Android 现代模式（ANDROID）**：纯 Kotlin；必须 ViewBinding、严禁 kotlinx；
   异步用 lifecycleScope；拦截器检测到 Java（新增 `public class` 特征）直接打回重写。
2. **Android 老式/兼容模式（ANDROID_LEGACY 新增）**：Java 或旧版 Kotlin（findViewById）；
   切换到该模式时 Toast 提醒「Java 代码较长，建议分多次请求完成以防截断」。
   Java 与 Kotlin 都放行；Compose（@Composable）按老式约束拦截。
3. **Web 模式（WEB）**：强制单文件 HTML（所有代码在一个 `<html>` 内）、
   禁止生成 package.json 等构建文件；拦截器新增裸 ESM import 特征
   （`import React` / `from 'react'` / `import Vue` / `from 'vue'` 等），
   React/Vue 只允许通过 CDN `<script src>` 引入。
4. **闲聊模式（CHAT）**：System Prompt 改为用户指定话术
   （「你现在是一个友好的助手…除非明确要求写代码，否则绝不输出 Markdown 代码块」）；
   问候词新增「今天天气如何 / 天气怎么样」等，命中自动走闲聊路由。

### 改动文件
- `DevMode.kt`：新增 ANDROID_LEGACY（prompt + briefPrompt）；ANDROID/WEB/CHAT 提示词按需求改写。
- `LanguageGuard.kt`：forbiddenPatterns 按四模式分流（现代模式加 public class；
  兼容模式禁 Python/HTML/Compose、放行 Java；Web 加 bareEsmImportFeatures）；
  forMode 补 ANDROID_LEGACY 守卫（正面锚定 findViewById 写法）。
- `CodeReviewer.kt`：四处 when 补 ANDROID_LEGACY 分支（代码块标记校验同 Android；
  语法检查按输出语言分流——Java 走宽松契约、Kotlin 走 androidChecks；
  hasModeKeyword 兼容 Kotlin/Java 关键字）。
- `CodeQualityGate.kt`：fence/anchor 补分支。
- `FewShotTemplates.kt`：新增 LEGACY_GOLDEN（findViewById + generateViewId 老式黄金模板）。
- `IntentRouter.kt`：greetings 增加天气类寒暄词。
- `MainActivity.kt`：switchMode 兼容模式提醒 Toast；语言名 when 补分支。

### 验证与交付
- `assembleRelease` 通过；versionCode 113 / versionName 12.9。
- 产物：`AI编程助手-v12.9-四模式路由-arm64-release.apk` 及完整交付包 ZIP。

---

## 94. v12.10 —— 「未定义」审查误报修复（真机截图 65902）

### 现象
Android 模式写记事本，连续 3 稿被打回：报「调用了 constructor 等函数」「使用了 findViewById，
代码里没有任何 val/var/参数声明」。截图里的代码是完全正常的 Kotlin。

### 根因（三处）
1. `kotlinKeywords` 豁免表漏 `constructor`——次构造函数 `constructor(x: Int)` 是合法 Kotlin，
   被 `RE_FUN_CALL` 抓去报"调用未定义方法"。
2. 未定义变量检查只豁免"名字后跟 `(`"的调用，`findViewById<EditText>(R.id.x)` 这种
   **泛型调用**名字后面是 `<`，漏豁免被当裸变量报出。
3. 结构性原因：这两条启发式检查都是 blocker（整稿打回），而白名单无法穷尽 1.5B/3B
   会用到的 API——漏一个就打死整稿，3 次重试机会全浪费在误报上。

### 修复
- `kotlinKeywords` 补 `constructor / init / get / set / field / suspend / operator` 等；
- `systemCalls` 补协程词（launch/async/await/runBlocking/Dispatchers…）与常用
  Android View/工具类构造名（EditText/Button/TextView/RecyclerView/AlertDialog…），
  兜住"漏 import"场景；
- 未定义变量检查新增泛型调用豁免：`<大写类型>(` 形态视为调用而非变量使用；
- **「调用未定义方法」「未定义变量」从 blocker 降级为警告**：仍会展示在审查报告里，
  但不再整稿打回。真正拼错的变量（eventACTION）与自定义未定义调用（newGame）仍会被抓出提示。

### 验证
- 回归 7 项全过：截图场景（constructor/findViewById/正常记事本）零误报；
  eventACTION 拼错、newGame() 未定义仍能抓出。
- versionCode 114 / versionName 12.10。

---

## 95. v12.11 —— 双模型意图路由（Nanbeige 对话 + Coder 编程）

### 需求
同时使用两个模型：对话用 Nanbeige（思考型），写代码用 Coder；只在意图需要不同模型时才切换；
不双驻留内存（不让 App 体积/内存爆炸）。

### 方案（互斥热切换，已验证引擎层支持）
- 引擎层实测可行：`engine.cleanUp()` → native `unload()` 释放权重 → 状态回 `Initialized`
  → 可再次 `loadModel()`。任一时刻只驻留一个模型，峰值内存与单模型方案完全相同。
  双驻留（2×2GB 权重）在 6~8GB 真机必然触发 LMK 杀进程，故不采用。
- **槽位**：编程模型 = 启动默认加载的模型（KEY_MODEL_NAME）；对话模型 = 新增槽位
  （KEY_CHAT_MODEL_NAME）。选择模型成功后会弹「模型用途」对话框归入槽位。
- **路由**：意图判定后调用 `ensureModelForIntent(intent)`——
  闲聊/问候 → 对话模型；写代码 → 编程模型。
- **零开销条件**：槽位未配置、目标与当前相同、目标文件不存在——三种情况都沿用当前模型，
  绝不无谓切换。同模型连发（连续写代码）零加载开销。
- **切换流程**：UI 橙灯提示「正在切换模型」→ 卸载 → 装载（保留聊天记录与输入框）
  → 意图路由重建 system prompt（KV 前缀缓存机制自动生效）。
- **失败兜底**：装载失败自动回切原模型，保证会话可用。
- **存储联动**：`pruneOldModelCopies` 保留两个槽位的模型副本，对话模型不再被清理。

### 注意
- 每次跨意图切换需重新装载（3B Q4 约 5~15 秒），UI 会提示进度。
  若两槽位设同一模型则永不切换。
- 对话模型文件（如 Nanbeige）需先选择并设为「对话模型」槽位一次，之后自动切换。

### 同时包含（v12.11 未完成的上一轮改动一并带入）
- `<think>` 思考型模型适配：ThinkStripper 剥离思考内容；语言守卫/watchdog/审查链
  都只看正文；思考段在气泡里折叠展示（点击展开）；golden 模板与现代模式 ViewBinding
  约束一致化（消除 Nanbeige <think> 里发现的矛盾）。
- 「未定义」审查误报修复（v12.10）：constructor/findViewById 泛型豁免、两条检查降级为警告。

---

## 96. v12.12 —— 存储占用透明化与修复

### 现象
系统应用信息显示存储占用 5.12GB。构成：两个模型副本（双模型热切换必需，
各 1.5~2.5GB）+ APK 本体 46MB + 编译器组件/打包产物若干。

### 修复（让占用可见、可控）
1. 「清理本地模型副本」菜单升级为**占用明细对话框**：分项显示编程模型/对话模型/
   其它副本/端侧打包产物各占多少，并说明双模型的占用代价。
2. 清理范围可选：**全部清理** 或 **仅清除对话模型副本**（清文件+清槽位；
   之后闲聊意图回落编程模型回答，不再切换）。
3. 端侧打包产物自动只保留最新一份（cacheDir/apkbuild 与外部目录），多次打包不再累积。
4. 「仅清对话模型」时若当前正在使用对话模型，会先卸载（与原清理逻辑一致）。

### 验证与交付
- versionCode 116 / versionName 12.12。
- 产物：`AI编程助手-v12.12-存储管理-arm64-release.apk` 及完整交付包 ZIP。

---

## 97. v12.13 —— 端侧 Kotlin 真编译（测试版）

### 背景
此前端侧真编译只支持 Java（v12.4）：当时评估 kotlinc 在 ART 上跑不通
（需 CodeAssist 的十几条 ArtPatchPass，沙箱无法复刻）。v12.13 复查发现
CodeAssist 新版已在真机运行完整的 dex 化 K2 编译器，可行性成立，遂立项实现。

### 沙箱 PoC（全通过）
1. kotlin-compiler-embeddable 2.1.0 + kotlin-stdlib + trove4j + coroutines +
   reflect，用 D8（r8 8.5.35，Google Maven）合并转 dex：**57MB jar → 6 个 dex
   共 51MB，48 秒完成**（历史资料里 dx 爆内存的问题在 D8 下不存在）。
2. 高危 API 静态扫描：java.lang.instrument 零引用；javax.script/management/beans
   仅出现在 daemon/scripting 懒加载路径（进程内 exec 不触发）；java.nio.file 需
   API 26+（App minSdk 33 满足）；sun.misc.Unsafe 在 ART 上存在。
3. 端到端验证（与真机同一份 kfascade dex + 同一反射入口）：
   `-no-jdk -no-stdlib -cp android-stub.jar:stdlib.jar:annotations.jar` 编译
   MainActivity.kt → `kotlinc exit=OK` → 1 个 class → D8 合并 stdlib →
   classes.dex 2.26MB，魔数 `dex.038` 有效。

### 实现
- 新增 `DevMode.KOTLIN` 模式：契约与 Java 模式一致（package com.example.webapp /
  class MainActivity : Activity() / 纯代码 UI），差异仅在语言；prompt 明令禁止
  R 资源引用与 ViewBinding（端侧没有资源编译，R 必然解析失败）。
- 新增 `OnDeviceKotlinCompiler.kt`：assets/compiler/kotlinc/ 六个编译器 dex +
  kfascade.dex（4.8K 门面，K2JVMCompiler.exec → D8）+ stdlib/annotations jar；
  解压后 setReadOnly（v12.7 修复）、optimizedDirectory 显式创建（v12.7 修复）。
- kfascade 的 D8 步骤把 **kotlin-stdlib 类合并进产物 dex**（否则用户 APK 运行时
  NoClassDefFoundError: kotlin.jvm.*）。
- LanguageGuard / CodeQualityGate / CodeReviewer / FewShotTemplates 补 KOTLIN 分支
  （禁 Java/HTML/Python；println( 误命中 print( 已滤除；审查查包名/主类/R/ViewBinding）。
- 设置抽屉 Kotlin 模式新增「端侧真编译 APK（Kotlin · 测试版）」入口；
  MainActivity.buildKotlinApkOnDevice() 复用 buildFromDex（shell-res.apk + apksig）。
- Manifest 开 **largeHeap**（kotlinc 需要 1~2GB 内存，编译前建议先「退出模型」）。
- **体积优化**：aapt2 对 .dex 扩展名强制 STORED，资产改存 .bin 走 DEFLATE
  （dex 压缩率 67%，App 自己解压不受影响），APK 98MB → 65MB（v12.12 为 48MB）。

### 使用前提与风险（务必知悉）
- 需切到「Kotlin 模式」生成代码后，点设置抽屉的端侧真编译入口。
- ⚠️ 真机 ART 兼容性未完全验证（沙箱无 ART 运行时）：kotlinc 首次解压 51MB dex
  + dexopt 较慢（1~2 分钟），编译本身在中端机型约 1~5 分钟。若出现
  NoSuchMethodError / VerifyError / OOM，请用 logcat 标签 `OnDeviceKotlinCompiler`
  抓日志反馈，以便逐条补 patch（CodeAssist 同款路径）。
- 产物 APK 复用 Java 模式的壳（com.example.webapp.MainActivity，纯代码 UI）。

### 验证与交付
- compileReleaseKotlin 通过；versionCode 117 / versionName 12.13。
- 产物：`AI编程助手-v12.13-端侧Kotlin编译-arm64-release.apk` 及完整交付包 ZIP。

---

## 98. v12.13.1 —— 真机首测两处修复（截图 65927）

### 现象
真机 Kotlin 模式生成成功，点端侧真编译弹「编译失败：compiler/kotlinc/kfascade.dex.bin...」。

### 根因与修复
1. **资产路径错位（打包失误）**：v12.13 把 dex 资产改名 .bin 时，kfascade.dex.bin
   放在 compiler/ 根目录，代码却仍去 compiler/kotlinc/ 子目录找——直接
   FileNotFoundException。修正映射：kfascade → compiler/ 根目录，六个编译器 dex
   → compiler/kotlinc/。
2. **模型漏 import android.view.View**：生成代码用了 View.generateViewId() 却没
   import（1.5~4B 小模型常态），端侧编译零容错必失败。双管齐下：
   - KOTLIN_GOLDEN 模板删掉无用的 `id = View.generateViewId()`（纯代码 UI 无人
     findViewById，模板自引风险）；
   - buildKotlinApkOnDevice 编译前自动补「用到但未 import」的 android.view.View。

### 交付
- versionCode 118 / versionName 12.13.1。

---

## 99. v12.14 —— 三模式精简 + 浅色模式跟随系统

### 功能精简（用户指定）
六模式收敛为三条路由，前两条都支持端侧生成 APK：
1. **Kotlin 原生模式**（端侧真编译 APK）：需要摄像头/蓝牙/传感器等底层硬件、或
   极高帧率渲染时用。强制 Kotlin，禁止引入复杂第三方库，单文件为主防截断。
   端侧 kotlinc+D8+apksig 真编译（v12.13 链路，真机 ART 兼容性仍在验证）。
2. **Web 套壳模式**（单文件 HTML → APK）：工具类、记账本、小游戏直接生成 HTML，
   一键端侧套壳成 APK（WebView 壳，链路成熟稳定）。纯单文件 HTML+JS，
   **禁止拉取外部 CDN 库**（v12.14 收紧：此前允许 React/Vue 走 CDN，现全部禁用）。
3. **闲聊/问答模式**：查资料、问报错、理清逻辑，坚决不吐代码。

### 删除的内容
- DevMode.ANDROID（ViewBinding 模式）、ANDROID_LEGACY（兼容模式）、JAVA（ecj 模式）
  三个枚举及全部关联：System Prompt、黄金模板、语言守卫/审查/质量闸分支、
  分步模板路由、CodeAssist 入口（buildAndroidApkWithCodeAssist）、Java 端侧编译入口
  （buildJavaApkOnDevice）。Kotlin 模式继承原 ANDROID 的分步默认开、跑偏硬闸、
  宏观需求三问等逻辑。默认模式：Kotlin。
- 注意：ecj/d8 等 Java 编译组件资产保留在 assets 里未删（体积已由 .bin 压缩控制，
  且 OnDeviceKotlinCompiler 依赖 android-stub.jar），后续视清理收益再定。

### 新增：浅色模式（跟随系统）
- Theme.kt 重构为双调色板：深色保持 One Dark 风格；新增浅色「明亮纸感」
  （背景 #F6F7F9 / 卡片 #FFFFFF / 主色 #3D59C6，语法高亮用暗化同色系保证对比度）。
- 跟随系统：未声明 uiMode configChanges，系统切换深浅色时 Activity 自动重建，
  AppTheme 内 isSystemInDarkTheme() 重选调色板 + MaterialTheme light/dark scheme，
  全部 UI 调用点（AppColors.*）零改动。
- XML 资源层（values-night）v5.8 起就有 DayNight 变体，与新逻辑一致。

### 交付
- versionCode 122 / versionName 12.14，编译一次通过（BUILD SUCCESSFUL）。
- 产物：AI编程助手-v12.14-三模式精简-arm64-release.apk（65MB）。

---

## 100. v12.14.1 —— 端侧 Kotlin 编译 PathUtil 根因修复

### 真机日志（65961）定位根因
v12.13.4 的探针门面首次生效，拿到决定性栈：
`exception: IllegalStateException: Resource not found: /org/jetbrains/kotlin/utils/PathUtil.class`
反编译确认：kotlinc 启动时 `computeKotlinPaths` → `PathUtil.getResourcePathForClass`
→ `PathManager.getResourceRoot` → `class.getResource("/.../PathUtil.class")`。
**ART 的 dex 不存 .class 资源**，getResource 必然 null → INTERNAL_ERROR。
（PROBE missing 的 java.beans / management / javax.script 均为懒加载路径，非致命。）

### 修复：伪造 Kotlin home 绕开 PathUtil
反编译发现 `computeKotlinPaths` 的取值顺序：
1. `System.getProperty("kotlin.home")`
2. `-kotlin-home` 参数
3. 都为空才走 PathUtil 资源定位
且拿到 home 后只检查 `isDirectory`；下游 `configureStandardLibs` 在 `-no-stdlib`
下直接跳过，jar 缺失也仅 STRONG_WARNING。

- 门面（kfascade）新增 `kotlinHome` 参数：目录有效即加 `-kotlin-home`；
- App 侧 `ensureKotlinHome()`：`filesDir/compiler/kotlin-home/lib/` 下放
  真实 `kotlin-stdlib.jar` / `kotlin-annotations-jvm.jar`（从已解压组件拷贝）；
- 沙箱端到端复验通过（kotlinc exit=OK，2.26MB dex 不变）；
- COMPONENTS_VERSION v13→v14：覆盖安装后强制重解压新门面（v12.13.4 教训）。

### 交付
versionCode 123 / versionName 12.14.1。真机若再报错，发 kotlin-compile-log.txt。

---

## 101. v12.14.2 —— Unsafe 遮蔽补丁 + 底栏对齐修复

### 真机日志（65975）第二层根因
kotlin-home 修复生效（已越过 PathUtil），新断点：
`NoSuchMethodException: getAndAddInt [Object, long, int]` —— shaded
`com.intellij.util.containers.Unsafe` 用 MethodHandles.Lookup.findVirtual 找
HotSpot JDK 私有的 Atomic.getAndAddInt，Android (libcore) 原子类无此方法，
ConcurrentLongObjectHashMap 类初始化失败 → CoreProgressManager 链式炸掉 kotlinc。

### 修复：同名 stub 遮蔽（CodeAssist ArtPatchPass 同思路）
反编译原版 Unsafe 拿到全部 10 个静态方法签名，写同包同名 stub 用 ART 自带的
sun.misc.Unsafe 实现（PROBE ok 确认存在）；DexClassLoader 的 dexPaths 中
kfascade.dex 排第一，stub 按类加载顺序遮蔽编译器内原版，编译器代码零感知。
沙箱端到端复验通过（kotlinc exit=OK）。COMPONENTS_VERSION v14→v15。

### UI 修复
底部输入栏 Row 由 Alignment.Bottom 改 CenterVertically：Bottom 对齐使 48dp
按钮比带内边距的输入框中心偏高（用户反馈「发送按键和对话框不水平」）。

### 交付
versionCode 124 / versionName 12.14.2。

---

## v12.23.0：彻底移除多模态，回归纯文本助手

### 决策背景
v12.20.0~v12.22.9 共十个版本持续修复 MiniCPM-V + mmproj 视觉装载，真机始终
`Failed to load CLIP model ... mmproj-model-f16.gguf`（rc=3）。该错误根因是投影器
文件与主模型/llama.cpp 版本不配套（KV key 改名、tensor 名不匹配、量化档位不一致），
属 native 读文件阶段问题，Kotlin 层的 GPU/CPU 双后端重试、超时取消、状态机修复均无法解决；
反而引入 ANR、乱码、装载卡死、内存吃紧等一连串副作用。核心场景是「AI 编程助手」，
视觉贡献极小，故决定整体移除。

### 移除范围
- Kotlin：`InferenceEngine`/`InferenceEngineImpl` 的 `loadMultimodalModel`、
  `sendUserPromptWithImage`、装载阶段/投影器进度/取消/错误回传接口；`MainActivity` 的
  `loadModelSmart`/`findMmprojForModel`/`copyImageToCache`/图片 launcher/视觉 ticker；
  `ChatViewModel` 的 pendingImage/visionCapable；`ChatScreen` 的 + 号选图、图片预览、
  消息气泡图片、模型列表「👁 视觉」标识；`Message.imageUri`。
- Native：`ai_chat.cpp` 的 MTMD/mmproj 全局变量、JNI 函数、两个大装载函数；
  `CMakeLists.txt` 的 `LLAMA_BUILD_MTMD` 与 mtmd include/link；删除整个
  `llama.cpp/tools/mtmd/` 目录及相关 CMake hook。
- 保留：`availableModels()` 过滤 `mmproj-*.gguf`（避免把投影器误当对话模型）。

### 交付
versionCode 173 / versionName 12.23.0（纯文本版，包体更小、无视觉副作用）。

## v12.24.0（单模型精简）：去掉多模型槽位与自动切换联动
用户决定只用 Qwen 一个模型，聊天与编程共用它。删掉 v11.x 起为「编程模型 + 对话模型」
双槽位设计的所有联动，回到干净的单模型方案：

- 删 `ensureModelForIntent()`（按意图在编程/对话模型间热切换）及 runGeneration 中的调用。
- 删 `autoAdjustModeForModel()`（按文件名含 coder 自动切 Kotlin、否则切闲聊）及两处调用；
  模式改由用户手动点 Kotlin/Web/闲聊 三个 tab 选择，加载模型不再改动模式。
- 删 `KEY_CHAT_MODEL_NAME` 对话模型槽位 prefs，及装载后「设为哪个槽位」弹窗；
  `pruneOldModelCopies`/`cleanModelCacheManually`/`doCleanModels` 简化为单模型清理。
- 保留：`switchMode()`（用户手动切模式需要）、`IntentRouter`（决定注入哪套 system prompt，
  与模型无关）、`displayNameForModel` 家族映射表（纯显示，有回归测试依赖）、
  `enable_thinking=false`（Qwen3 仍在用）。

### 交付
versionCode 174 / versionName 12.24.0。单模型、聊天编程共用；不再弹槽位选择、不再自动切模型。

## v12.24.1（交互优化）：保存按钮置灰 + 回车换行
- 底栏「保存/导出代码」按钮仅在有代码块时亮起：ChatScreen 顶层用 `CodeBlockParser`
  解析 messages 得 `hasCode` → BottomBar `canSaveCode` → 按钮 `enabled`。空会话点击不再
  弹「本条回复中没有检测到代码块」（设置抽屉里重复的「保存 / 导出代码」入口一并删除，
  只留底栏一个入口；保存弹窗自身的导出按钮保留）。
- 输入框回车改为换行：`ImeAction.Send` → `ImeAction.Default` + 空 `KeyboardActions`；
  发送只走右下角发送按钮，避免长提示词/代码打到一半误触发送（maxLines=4 支持多行）。

### v12.24.2 打包入口整合
- 端侧打包 APK 入口从设置抽屉统一移入「保存 / 导出代码」弹窗（底栏文件夹按钮）：
  Web 模式显示「一键打包 APK（HTML 套壳）」，Kotlin 模式显示「一键打包 APK（Kotlin 真编译）」，
  闲聊模式不显示。设置抽屉只留纯设置项，不再按模式分叉出两个打包入口。
- 弹窗内主次分明：端侧一键打包为主推（实心高亮），导出项目 ZIP → 手机 IDE 编译为次选。
- 生成中禁用打包按钮（分步生成的 Kotlin 代码分散在多条消息，未生成完就打包会拿到半成品）。

### v12.24.3 导出选项排序与命名优化
保存 / 导出弹窗的三项产出按「从轻到重」重排并优化叫法：
1. 导出为 HTML 文件（Web）/ 导出为 Kotlin 文件（Kotlin）——保存源码文件到手机；
2. 导出项目源码 ZIP——含完整工程，可用 CodeAssist / AIDE 继续编译；
3. 一键打包 APK——手机内直接生成可安装 APK（生成中禁用，避免半成品代码）。
多代码块（Kotlin 分步生成）时，其余段落仍在下方逐项列出供单独保存。

### v12.24.4 导出项样式修复
保存 / 导出弹窗第一项「导出为 HTML 文件 / 导出为 Kotlin 文件」原先只是普通文字行，
与下方两项的视觉层级不一致。现改为与「导出项目源码 ZIP」相同的浅蓝背景框
（PrimaryDim 底 + Primary 文字），三项呈现统一的「导出文件 / 导出 ZIP 浅底、打包 APK 深底主推」层级。

### v12.24.5 弹窗样式与预览标题修复
- 保存 / 导出弹窗：第一项「导出为源码文件」与第二项「导出项目源码 ZIP」原本两个浅蓝框紧挨、且与最下方
  「一键打包 APK」深蓝框颜色不一致。现三项统一为实心主色背景（Primary 底 + OnPrimary 文字），
  并在两项之间补 8dp 间距，避免背景框粘连。
- HTML 预览页顶部标题由「HTML 预览（iappyxOS 兼容）」简化为「HTML 预览」，去除 iappyxOS 字样。

### v12.24.6 分步生成改为纯手动
原先分步会被三处自动强制打开：①切到 Kotlin 模式；②输入被判定为游戏/复杂需求；③需求向导提交 Kotlin 项目。
现全部移除这些自动开启逻辑，分步开关默认关闭，完全由用户在设置页「分步生成 (防截断)」手动控制：
- `switchMode`：切模式不再强制开分步（仅切到 Web/聊天时把残留的手动分步关掉，避免拆散单文件）；
- `handleUserInput`：不再按游戏/复杂需求自动开/关分步；
- 需求向导：统一单次生成，不再自动启动 4 步分步引擎（复杂 App 若一次写不完，用户可自行手动开分步重试）。
`compileReleaseKotlin` 与 `testReleaseUnitTest` 均通过。

### v12.24.7 恢复自动分步 + 隐藏手动开关
- 恢复第②处自动分步：Kotlin 模式下输入游戏/复杂需求时自动开启分步（弹提示），普通需求一律单次生成，
  并把上一次残留的自动分步关掉，避免记事本等常规需求被拆成游戏骨架。
- 隐藏设置页「分步生成 (防截断)」手动开关：分步完全由需求性质自动触发，清理 ChatActions.onToggleStep 入口。
- 各操作环境核对：①切 Web/聊天自动关分步（单文件不被拆散）；②需求向导统一单次生成；
  ③顶栏「下一步」按钮由分步条自身控制，隐藏开关后仍可用；④清空对话/卸载模型/切模式
  统一用 setStepEnabled(false) 复位（含开关），避免残留分步条闪烁；⑤删除"建议开启分步"死提示。
- `compileReleaseKotlin` 与 `testReleaseUnitTest` 均通过。

### v12.25.0 轻量命名框替代需求向导
去掉复杂的多字段需求向导表单（平台/类名/一堆勾选/持久化），底栏「向导」按钮移除。
改为：在 Kotlin/Web 模式输入「做一个记事本软件」这类**新建软件需求并发送时**，自动弹一个极简命名框：
- **软件名称**：从需求智能推断预填（如"记事本""计算器""贪吃蛇"，通用需求从"做一个XXX"提取），可改；
  名称同步写入 `currentAppName`/唯一包名，决定导出 APK 的应用名与文件名，不再默认 "Generated App"。
- **约束**：保留平台对应的常用约束标签勾选（默认勾好），拼进结构化 prompt。
- 点「确定并生成」→ 用 `PromptBuilder.build()` 拼 prompt 发送；点取消/关闭 → 需求原文还原到输入框，不丢失。
- 触发范围严格限定：仅代码模式的新建需求；闲聊、追问（继续/改成…）、分步中间步不打扰。
- 清理：删除 `WizardSheet`（约 300 行）、`WizardStore` 持久化、`onToggleStep` 旧入口；新增 `PromptBuilder.isNewAppRequest` /
  `inferAppName` 纯函数并补单测（正常/追问/推断/边界全通过）。
`compileReleaseKotlin` 与 `testReleaseUnitTest` 均通过。

### v12.25.1 修复手动切换模型后首次发送 ANR
12-05 真机日志定位：`KT_MANUAL_SWITCH` 手动切模型后只重置了 `systemPromptSet=false`，
但漏了「加载模型」路径有的 system prompt 后台预热。导致首次发送时同步 prefill 约 2000-token
system prompt，在 4B 模型 + 1GB swap 上把整个进程冻结约 20 秒（`KT_PROCESS_FROZEN`），
用户点屏幕即 `Input dispatching timed out` → ANR 被杀。
- 修复：抽出 `recordAndPrewarmSystemPrompt()` 成员方法，「加载模型」与「手动切换模型」两条路径共用，
  切模型后也立即后台静默预热，UI 不阻塞、发送时若未热完则等待（有提示）。
- 说明：监控日志 `KT_PROCESS_FROZEN slept=20987ms` 已明确是进程/设备级冻结，非 native 死锁；
  日志里的 signal 3 是系统抓栈，非崩溃。
`compileReleaseKotlin` 与 `testReleaseUnitTest` 均通过。

### v12.25.2 端侧编译失败双重修复
用户真机截图：AI 生成的记事本 Kotlin 稿点「一键打包 APK」报「端侧编译失败：Kotlin 编译失败：
PROBE missing java.beans...」，真实错误被淹没。两层原因：
1. **错误摘要掩盖真实错误**：编译门面的 PROBE 探测（对 java.beans / management /
   javax.script 等 7 个可选类的 Class.forName，缺失非致命）输出行含 "Exception" 字样，
   被 `summarizeFailure` 当成错误行，3 条 PROBE 正好占满 take(3)，把真正的 kotlinc
   "error:" 挤出 toast。`summarizeFailure` 改为显式排除 PROBE 行、优先展示 error: 行。
2. **真实编译错误**：AI 把全屏常量写成 `WindowManager.LayoutParams.SYSTEM_UI_FLAG_FULLSCREEN`，
   但该常量实际定义在 `android.view.View`（javap 核实 android-stub.jar），kotlinc 报
   unresolved reference。`buildKotlinApkOnDevice` 编译前机械替换为 `View.SYSTEM_UI_FLAG_*`，
   复用已有的「缺 import android.view.View 自动补」逻辑，零语义风险。
`compileReleaseKotlin` 与 `testReleaseUnitTest` 均通过。

### 交付
versionCode 184 / versionName 12.25.2。

### v12.26.0 贴代码直接打包 APK
新增「贴码」功能：底栏独立按钮 → 对话框粘贴外部现成代码 → 选 Kotlin/Web → 填软件名 → 直接打包 APK，
全程不经 AI 生成、不依赖对话内容、无需加载模型。实现要点：
- `ChatViewModel` 加 `pasteBuildOpen` 状态；`ChatScreen` 加底栏「贴码」按钮 + `PasteBuildDialog`
  （平台二选一、软件名、代码多行框，自动去代码围栏）。
- `buildAndInstallApk(pastedHtml)` / `buildKotlinApkOnDevice(pastedCode)` 加可选代码源参数，
  贴码与对话两条来源共用同一套编译/打包/机械修复链路，零重复逻辑。
- 包名：`uniquePackageName(appName, seed)` 抽成顶层纯函数（WizardSpec 属性复用），
  贴码用「软件名+代码文本」作种子，18 字符与壳 manifest 等长，同软件不同代码不互相覆盖。
- Kotlin 贴码预处理：任意 package 行统一改写为 `com.example.webapp`，
  让既有「契约快检 + 唯一包名替换 + 机械修复」原样接管。
- 新增 3 个包名单测（18 字符/合法性、同种子稳定、异种子不同）。
`compileReleaseKotlin` 与 `testReleaseUnitTest` 均通过。

### 交付
versionCode 185 / versionName 12.26.0。

### v12.26.1 闲聊模式支持输出代码（编出代码→闲聊修正→贴码打包）
打通工作流：Kotlin/Web 编出代码 → 贴进闲聊让 AI 修正 → AI 在闲聊里回完整代码块 →
复制去底栏「贴码」打包 APK。改动集中在对闲聊的过度限制：
- `DevMode.CHAT.prompt`：从"坚决不吐代码"改为"默认自然语言；用户明确要写/改代码时输出
  完整 Kotlin(```kotlin) / HTML(```html) 代码块"，保留中文、时间、联网、禁思考约束。
- `LanguageGuard`：CHAT 的 forbiddenPatterns 改为空列表（原来把 ``` 和所有代码特征当违规，
  逐 token 扫描一旦出代码就打回重写）——这是闲聊不能出代码的真正执行点；chatGuard 文案同步。
- `predictLength`：CHAT 从 640 提到 2048，否则几十行代码改稿写不完。
- 确认无需改：`CodeQualityGate` / watchdog / 审查器在 `intent != CODE` 时已放行；
  命名框有 `devMode != CHAT` 守卫，贴代码修正不会误弹命名框。
- 单测更新：CHAT 由"禁代码"断言改为"放行代码块"。
`compileReleaseKotlin` 与 `testReleaseUnitTest` 均通过。

### 交付
versionCode 186 / versionName 12.26.1。
