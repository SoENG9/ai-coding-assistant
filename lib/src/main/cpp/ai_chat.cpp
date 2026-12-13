#include <android/log.h>
#include <jni.h>
#include <iomanip>
#include <cmath>
#include <string>
#include <unistd.h>
#include <cstdlib>
#include <cstring>
#include <vector>
#include <csignal>
#include <execinfo.h>
#include <mutex>
#include <atomic>
#include <sampling.h>

#include "logging.h"
#include "chat.h"
#include "common.h"
#include "llama.h"
#include "ggml-backend.h"

// ==========================================================================
// [gpu11] OpenCL GPU 卸载支持（移植自 Operit gpu11 的最小可用子集）
//
// 设计要点：
//  1. 进程启动时默认 GGML_DISABLE_OPENCL=1，保持纯 CPU 安全基线；
//     仅在确认要使用 GPU 时（本 App 默认使用）一次性激活 OpenCL 后端。
//  2. 激活前用 dlsym + 手写签名保守探测 libOpenCL.so 能否枚举到 GPU，
//     并用 sigsetjmp 防护 SIGSEGV/SIGBUS——驱动崩溃时静默回退 CPU。
//  3. 用户可在 /sdcard/Download/minillama_cpu_only 放一个空文件强制纯 CPU
//     （回退通道，无需改代码/重装）。
// ==========================================================================
#ifdef OPERIT_HAS_OPENCL
#define MINILLAMA_OPENCL_BUILT 1
#else
#define MINILLAMA_OPENCL_BUILT 0
#endif

#include <dlfcn.h>
#include <fcntl.h>
#include <cerrno>
#include <cstdio>
#include <android/dlext.h>
#include <setjmp.h>
#include <signal.h>

// ==========================================================================
// [v4.9.4] JNI 异常隔离宏：C++ 异常绝不能穿出 JNI 边界，否则 ART 会 std::terminate
// 直接杀进程——表现为「生成第3稿时闪退、无 Java 日志、内存充足、native handler 也没装上」。
// 用宏把整个 JNI 函数体包进 try/catch，异常就地转成安全返回值。
// 用法：函数体第一行 JNI_TRY；最后一个 return 之后、函数 } 之前 JNI_CATCH_RET(x)。
// ==========================================================================
#define JNI_TRY try {
#define JNI_CATCH_RET(safe) \
    } catch (const std::exception &_jni_e) { \
        __android_log_print(ANDROID_LOG_ERROR, "llama.cpp", "[jni-guard] exception: %s", _jni_e.what()); \
        return (safe); \
    } catch (...) { \
        __android_log_print(ANDROID_LOG_ERROR, "llama.cpp", "[jni-guard] unknown exception"); \
        return (safe); \
    }
#define JNI_CATCH_VOID \
    } catch (const std::exception &_jni_e) { \
        __android_log_print(ANDROID_LOG_ERROR, "llama.cpp", "[jni-guard] exception: %s", _jni_e.what()); \
    } catch (...) { \
        __android_log_print(ANDROID_LOG_ERROR, "llama.cpp", "[jni-guard] unknown exception"); \
    }

// ==========================================================================
// [v4.9.5] 生成串行化 + 停止标志：日志铁证显示 attempt=3 (len=545) 生成途中
// 插入了 len=2 的新生成——两条生成线并发操作 g_context/g_batch/g_sampler/
// current_position 这些全局状态，无锁 → 内存踩踏 → SIGSEGV（无 Java 日志、
// 内存充足、native handler 也抓不到，因为踩踏发生在 write 面包屑的瞬间）。
// 解决：
//  1) 全局互斥锁 g_generation_mutex 把关键 JNI 入口串行化，任一时刻只有一条
//     生成线在动 native 全局状态；
//  2) native 停止标志 g_cancel_generation，Kotlin 点「停止」时立即置位，
//     generateNextToken 循环据此尽早退出，不再空转 decode。
// ==========================================================================
static std::mutex g_generation_mutex;
static std::atomic<bool> g_cancel_generation{false};

// [v12.16] 模型装载进度（0.f~1.f）：由 llama_model_params.progress_callback 回写，
// Kotlin 侧轮询 loadProgressNative() 显示百分比，消除「装载权重」阶段的黑盒等待感。
static std::atomic<float> g_load_progress{0.f};
static bool load_progress_cb(float progress, void * /*user_data*/) {
    g_load_progress.store(progress);
    return true;   // 返回 true = 继续装载
}

// RAII 锁守卫：C++ 函数内多处 return 也能自动解锁，避免死锁。
class GenLockGuard {
public:
    GenLockGuard()  { g_generation_mutex.lock(); }
    ~GenLockGuard() { g_generation_mutex.unlock(); }
    GenLockGuard(const GenLockGuard &) = delete;
    GenLockGuard &operator=(const GenLockGuard &) = delete;
};

static sigjmp_buf g_gpu_probe_jmp;
static struct sigaction g_gpu_old_segv;
static struct sigaction g_gpu_old_bus;

static void gpu_probe_crash_handler(int sig, siginfo_t *, void *) {
    siglongjmp(g_gpu_probe_jmp, sig == SIGBUS ? 2 : 1);
}

static void gpu_probe_install_handlers() {
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_sigaction = gpu_probe_crash_handler;
    sa.sa_flags = SA_SIGINFO;
    sigemptyset(&sa.sa_mask);
    sigaction(SIGSEGV, &sa, &g_gpu_old_segv);
    sigaction(SIGBUS,  &sa, &g_gpu_old_bus);
}

static void gpu_probe_restore_handlers() {
    sigaction(SIGSEGV, &g_gpu_old_segv, nullptr);
    sigaction(SIGBUS,  &g_gpu_old_bus,  nullptr);
    // [v4.9.3 修复] gpu_probe 用 sigaction 覆盖了诊断版 native_crash_handler，
    // 恢复时若只有 probe 的旧 handler（可能为 SIG_DFL），崩溃捕获就失效了 → 无日志。
    // 这里在恢复后重新挂回诊断 handler（若 App 已传入日志路径）。
    extern void reinstall_diag_crash_handlers();
    reinstall_diag_crash_handlers();
}

// 读取 public.libraries.txt 里所有匹配 OpenCL 的【原文行】，带回 UI 确诊。
// 关键：ROM 可能写的是 libOpenCL.so，也可能是别的名字（libOpenCL_qti.so 等），
// 或者虽然列了但那一行有 CRLF/注释/空格问题——只有原文能说清。
static std::string public_libs_opencl_lines() {
    static const char *kFiles[] = {
        "/system/etc/public.libraries.txt",
        "/vendor/etc/public.libraries.txt",
        "/system/etc/public.libraries-google.txt",
        "/odm/etc/public.libraries.txt",
    };
    std::string out;
    for (const char *f : kFiles) {
        FILE *fp = fopen(f, "r");
        if (!fp) continue;
        char line[256];
        while (fgets(line, sizeof(line), fp)) {
            if (strstr(line, "OpenCL")) {
                // 去掉行尾换行，只留有效内容
                std::string s(line);
                while (!s.empty() && (s.back() == '\n' || s.back() == '\r')) s.pop_back();
                LOGi("[gpu11] probe: %s -> '%s'", f, s.c_str());
                if (!out.empty()) out += " / ";
                out += s;
            }
        }
        fclose(fp);
    }
    return out;
}

// 用文件描述符 + android_dlopen_ext 加载。部分 ROM 没有把 libOpenCL 列入
// public.libraries.txt，按路径 dlopen 会被 classloader-namespace 拒绝；
// 走 FD 通道可以绕过路径可见性检查（SELinux 仍可能拦）。
static void *gpu_dlopen_via_fd(const char *path) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        LOGi("[gpu11] probe: open('%s') failed (errno=%d)", path, errno);
        return nullptr;
    }
    android_dlextinfo info;
    memset(&info, 0, sizeof(info));
    info.flags = ANDROID_DLEXT_USE_LIBRARY_FD;
    info.library_fd = fd;
    void *h = android_dlopen_ext(path, RTLD_NOW | RTLD_GLOBAL, &info);
    if (!h) {
        const char *e = dlerror();
        LOGw("[gpu11] probe: fd-dlopen '%s' FAILED: %s", path, e ? e : "unknown");
    } else {
        LOGi("[gpu11] probe: fd-dlopen OK via '%s'", path);
    }
    close(fd);
    return h;
}

// 打开 OpenCL 库。不同 ROM 的 vendor 库可见性差异很大：有的只能按名字命中
// /system 的 ICD loader，有的必须给绝对路径，还有的只能走 FD 通道。
// 统一用 RTLD_GLOBAL：让它的 soname 登记到全局，后续加载 libggml-opencl.so 时
// 其 DT_NEEDED "libOpenCL.so" 才能命中这份已加载的库，而不是再去撞 namespace。
static void *gpu_dlopen_opencl(std::string & detail) {
    // 与 AndroidManifest 里的 uses-native-library 声明保持一致：
    // Android 12+ 必须声明过的 vendor 库才会进入 classloader-namespace 搜索路径。
    static const char *kNames[] = {
        "libOpenCL.so",
        "libOpenCL-qti.so",
        "libOpenCL_qti.so",
        "libOpenCL-pixel.so",
    };
    static const char *kPaths[] = {
        "/vendor/lib64/libOpenCL.so",
        "/system/lib64/libOpenCL.so",
        "/system/vendor/lib64/libOpenCL.so",
        "/odm/lib64/libOpenCL.so",
        "/vendor/lib64/hw/libOpenCL.so",
    };
    detail.clear();
    // 标准 NDK 做法：只按名字 dlopen，不指定路径。用 RTLD_LAZY 更宽松
    //（RTLD_NOW 会要求所有符号立即解析，某些 vendor ICD 会因此失败）。
    for (const char *p : kNames) {
        void *h = dlopen(p, RTLD_LAZY | RTLD_GLOBAL);
        if (!h) h = dlopen(p, RTLD_NOW | RTLD_LOCAL);
        if (h) {
            LOGi("[gpu11] probe: dlopen OK via name '%s'", p);
            detail.clear();
            return h;
        }
        // 关键：把“按名字”失败的精确原因也带出来，之前这里被 dlerror() 清掉了。
        const char *e = dlerror();
        std::string msg = e ? e : "unknown";
        const auto pos = msg.find("dlopen failed: ");
        if (pos != std::string::npos) msg = msg.substr(pos + 15);
        if (msg.size() > 70) msg = msg.substr(0, 70) + "…";
        LOGw("[gpu11] probe: dlopen by NAME '%s' FAILED: %s", p, msg.c_str());
        detail = "按名dlopen：" + msg;
    }
    for (const char *p : kPaths) {
        if (void *h = dlopen(p, RTLD_NOW | RTLD_GLOBAL)) {
            LOGi("[gpu11] probe: dlopen OK via '%s'", p);
            return h;
        }
        const char *e = dlerror();
        std::string msg = e ? e : "unknown";
        const auto pos = msg.find("dlopen failed: ");
        if (pos != std::string::npos) msg = msg.substr(pos + 15);
        if (msg.size() > 60) msg = msg.substr(0, 60) + "…";
        LOGw("[gpu11] probe: dlopen '%s' FAILED: %s", p, msg.c_str());
        if (detail.size() < 90) {
            if (!detail.empty()) detail += " | ";
            detail += msg;
        }
        // 路径被 namespace 拒绝时，退到 FD 通道再试一次
        if (void *h2 = gpu_dlopen_via_fd(p)) {
            detail.clear();
            return h2;
        }
    }
    return nullptr;
}

// 探测结果状态：展示到 UI，用户无需 logcat 即可看到失败原因。
static std::string g_gpu_status = "未探测";

// 保守探测：dlopen libOpenCL.so，遍历【所有】platform 枚举 GPU 设备。
// 返回 true 表示至少有一个 GPU 设备；任何失败返回 false 并写入 g_gpu_status。
// 全程 dlsym，不 include CL 头文件，避免把 OpenCL 依赖引入 libai-chat.so。
//
// 关键（与 Operit 原版一致）：
//  1. 必须遍历全部 platform —— 不少设备的 platform[0] 并非 GPU，只看第一个会误判无 GPU。
//  2. 先调 clGetPlatformInfo 预检 —— 失败时上游 ggml_opencl_probe_devices() 的
//     CL_CHECK 会 abort（SIGABRT，sigsetjmp 拦不住），必须提前拦截。
static bool gpu_probe_has_adreno() {
    std::string dlErr;
    void *h = gpu_dlopen_opencl(dlErr);
    if (!h) {
        LOGw("[gpu11] probe: all OpenCL candidates FAILED: %s", dlErr.c_str());
        const std::string white = public_libs_opencl_lines();
        // 白名单原文 + 按名 dlopen 的精确错误，都带出来一次看个明白。
        g_gpu_status = "CPU（" + dlErr +
                       "；白名单:" + (white.empty() ? "无" : white) + "）";
        return false;
    }
    typedef int (*clGetPlatformIDs_t)(unsigned int, void **, unsigned int *);
    typedef int (*clGetPlatformInfo_t)(void *, unsigned int, size_t, void *, size_t *);
    typedef int (*clGetDeviceIDs_t)(void *, unsigned long, unsigned int, void **, unsigned int *);
    auto pGetPlatformIDs  = (clGetPlatformIDs_t)  dlsym(h, "clGetPlatformIDs");
    auto pGetPlatformInfo = (clGetPlatformInfo_t) dlsym(h, "clGetPlatformInfo");
    auto pGetDeviceIDs    = (clGetDeviceIDs_t)    dlsym(h, "clGetDeviceIDs");
    if (!pGetPlatformIDs || !pGetDeviceIDs) {
        LOGw("[gpu11] probe: dlsym clGet* FAILED");
        g_gpu_status = "CPU（OpenCL 符号缺失）";
        dlclose(h);
        return false;
    }
    unsigned int nPlatforms = 0;
    if (pGetPlatformIDs(0, nullptr, &nPlatforms) != 0 || nPlatforms == 0) {
        LOGw("[gpu11] probe: clGetPlatformIDs -> 0 platforms (no ICD vendor)");
        g_gpu_status = "CPU（无 OpenCL platform）";
        dlclose(h);
        return false;
    }
    std::vector<void *> platforms(nPlatforms);
    if (pGetPlatformIDs(nPlatforms, platforms.data(), nullptr) != 0) {
        LOGw("[gpu11] probe: clGetPlatformIDs(2nd) FAILED");
        g_gpu_status = "CPU（枚举 platform 失败）";
        dlclose(h);
        return false;
    }
    LOGi("[gpu11] probe: platforms=%u", nPlatforms);
    const unsigned long CL_DEVICE_TYPE_GPU = 1UL << 2;
    const unsigned int  CL_PLATFORM_NAME   = 0x0902;
    unsigned int nGpuDev = 0;
    for (unsigned int i = 0; i < nPlatforms; ++i) {
        if (pGetPlatformInfo) {
            char name[256] = {0};
            size_t nameLen = 0;
            if (pGetPlatformInfo(platforms[i], CL_PLATFORM_NAME, sizeof(name), name, &nameLen) != 0) {
                LOGw("[gpu11] probe: platform[%u] clGetPlatformInfo FAILED -> unsafe", i);
                g_gpu_status = "CPU（OpenCL platform 异常）";
                dlclose(h);
                return false;
            }
            LOGi("[gpu11] probe: platform[%u] name='%s'", i, name);
        }
        unsigned int nDev = 0;
        if (pGetDeviceIDs(platforms[i], CL_DEVICE_TYPE_GPU, 0, nullptr, &nDev) != 0 || nDev == 0) {
            LOGi("[gpu11] probe: platform[%u] no GPU device -> skip", i);
            continue;
        }
        nGpuDev += nDev;
        LOGi("[gpu11] probe: platform[%u] gpu_devices=%u", i, nDev);
    }
    dlclose(h);
    bool ok = (nGpuDev > 0);
    LOGi("[gpu11] probe: total gpu_devices=%u -> %s", nGpuDev, ok ? "GPU AVAILABLE" : "no GPU");
    if (!ok) g_gpu_status = "CPU（无 GPU 设备）";
    return ok;
}

// native library 目录（由 init() 传入）。Android 上必须按绝对路径加载 backend，
// ggml_backend_load_all() 的默认搜索路径拿不到 app 的 lib 目录。
static std::string g_native_lib_dir;

// GPU 卸载层数固化（v4.1 安全钳制）：
// 实测 Qwen1.5B（28 层）卸载 40 层（等效全量卸载）会超出 Adreno OpenCL 显存边界，
// 矩阵计算溢出产生"3333"复读乱码；20 层为完美状态。
// 任何 >20 或 <0（全部卸载）的请求一律钳制为 20，0=纯 CPU 合法保留。
static constexpr int kMaxGpuLayers = 20;
static int g_n_gpu_layers = 20;

// [prompt cache] 已 decode 进 KV cache 的 system prompt 及其 token 数。
// 若 processSystemPrompt 被重复调用（如 Activity 重建）且文本未变，直接复用 KV，不重算前缀。
static std::string g_cached_system_prompt;
// <|im_end|> 的真实 token id（prepare() 里解析，生成循环用作显式 EOS）
static llama_token   g_stop_im_end = -1;
static bool         g_system_prompt_decoded = false;
static int          g_cached_sys_tokens = 0;

// 统计当前已注册的 GPU 类型后端设备，顺带拼出设备名。
static int gpu_registered_devices(std::string & names) {
    int n = 0;
    const size_t count = ggml_backend_dev_count();
    for (size_t i = 0; i < count; ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (!dev) continue;
        if (ggml_backend_dev_type(dev) == GGML_BACKEND_DEVICE_TYPE_GPU) {
            ++n;
            const char * nm = ggml_backend_dev_name(dev);
            if (nm) { if (!names.empty()) names += ","; names += nm; }
        }
    }
    return n;
}

// 进程级一次性激活决策。返回 true 表示 OpenCL 可用且已激活。
static bool g_gpu_activated = false;
static bool gpu_try_activate() {
    static bool decided = false;
    static bool result = false;
    if (decided) return result;

    // 回退通道：存在该文件则强制纯 CPU
    if (access("/sdcard/Download/minillama_cpu_only", F_OK) == 0) {
        LOGi("[gpu11] cpu-only flag present -> keep OpenCL disabled");
        g_gpu_status = "CPU（已放置强制 CPU 文件）";
        decided = true; result = false;
        return false;
    }

    // [v12.18.4] 关键修复：用户显式把「GPU 卸载层数」设为 0（纯 CPU）时，
    // 绝不能再去 dlopen OpenCL 驱动。
    // 12-03 真机证据：gpu=0 仍连续崩溃——因为本函数根本不看 g_n_gpu_layers，
    // 照样 ggml_backend_load(libggml-opencl.so) 并把 Adreno 设备注册进进程，
    // 驱动自己的线程/显存管理/信号处理器全都留在进程里，崩溃风险一点没减。
    // 于是「降到 0」这个建议在旧版是失效的。这里直接短路：进程内完全不出现 OpenCL。
    // 注意不置 decided：用户之后若改回 20 层并重新装载，仍需能正常探测。
    if (g_n_gpu_layers <= 0) {
        LOGi("[gpu11] n_gpu_layers=0 (user CPU-only) -> skip OpenCL probe & dlopen entirely");
        g_gpu_status = "CPU（已设定 0 层，未加载 OpenCL）";
        result = false;
        return false;
    }

#if MINILLAMA_OPENCL_BUILT
    // 信号防护下的探测 + 后端注册，驱动崩溃则回退 CPU
    gpu_probe_install_handlers();
    int jump = sigsetjmp(g_gpu_probe_jmp, 1);
    if (jump == 0) {
        if (gpu_probe_has_adreno()) {
            unsetenv("GGML_DISABLE_OPENCL");
            // 优先按 App 的 lib 目录加载 OpenCL backend（init() 里同一路径曾因
            // disable 门控被跳过注册，这里重新加载一次即可真正注册）。
            bool loaded = false;
            if (!g_native_lib_dir.empty()) {
                const std::string so = g_native_lib_dir + "/libggml-opencl.so";
                if (access(so.c_str(), F_OK) == 0) {
                    loaded = (ggml_backend_load(so.c_str()) != nullptr);
                    LOGi("[gpu11] load %s -> %s", so.c_str(), loaded ? "ok" : "null");
                }
            }
            if (!loaded) {
                ggml_backend_load_all();
            }
            // 关键校验：注册成功不等于能用，必须真的有 GPU 设备注册进来，
            // 否则要如实报 CPU，避免界面显示 GPU 而实际跑 CPU。
            std::string devNames;
            const int nGpuDev = gpu_registered_devices(devNames);
            if (nGpuDev > 0) {
                g_gpu_activated = true;
                g_gpu_status = "GPU (OpenCL)" + (devNames.empty() ? "" : " · " + devNames);
                result = true;
                LOGi("[gpu11] OpenCL backend ACTIVATED, gpu_devices=%d (%s)", nGpuDev, devNames.c_str());
            } else {
                g_gpu_activated = false;
                g_gpu_status = "CPU（OpenCL 后端未注册到设备）";
                result = false;
                LOGw("[gpu11] opencl loaded but no GPU device registered -> CPU");
            }
        } else {
            LOGi("[gpu11] no GPU detected -> stay CPU-only");
            // 具体失败原因已由 gpu_probe_has_adreno() 写入 g_gpu_status
        }
    } else {
        LOGe("[gpu11] probe CRASH (signal %d) -> fallback to CPU, process kept alive", jump);
        setenv("GGML_DISABLE_OPENCL", "1", 1);
        g_gpu_status = "CPU（探测崩溃已回退）";
        result = false;
    }
    gpu_probe_restore_handlers();
#else
    LOGi("[gpu11] OpenCL backend NOT compiled in -> CPU-only");
    g_gpu_status = "CPU（未编译 OpenCL）";
#endif
    decided = true;
    return result;
}

// 供 UI 查询当前推理后端：true=OpenCL GPU 已激活，false=纯 CPU
extern "C"
JNIEXPORT jboolean JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_isGpuActiveNative(JNIEnv * /*env*/, jobject /*unused*/) {
    // 进程级缓存：若尚未决策则在此触发，重复调用无副作用
    gpu_try_activate();
    return g_gpu_activated ? JNI_TRUE : JNI_FALSE;
}

// [v12.16] 查询当前模型装载进度（0~1）。装载期间 Kotlin 侧轮询显示百分比。
extern "C"
JNIEXPORT jfloat JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_loadProgressNative(JNIEnv * /*env*/, jobject /*unused*/) {
    return g_load_progress.load();
}

// 供 UI 查询后端详细状态（失败时含原因），如 "GPU (OpenCL)" / "CPU（无 GPU 设备）"
extern "C"
JNIEXPORT jstring JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_gpuBackendStatusNative(JNIEnv *env, jobject /*unused*/) {
    gpu_try_activate();
    return env->NewStringUTF(g_gpu_status.c_str());
}

// ==========================================================================
// [诊断版 v4.9.1] native 崩溃捕获：SIGSEGV/SIGABRT/SIGBUS/SIGILL/FPE 时
// 把信号名 + backtrace 符号写进 App 传入的崩溃日志文件，然后交还默认 handler。
// 只使用 async-signal-safe 的调用（open/write/close/backtrace_symbols_fd）。
// ==========================================================================
static char g_crash_log_path[512] = {0};
static volatile sig_atomic_t g_diag_handlers_installed = 0;   // [v4.9.3]
// [v12.18.4] 安装时预开的崩溃日志句柄：handler 内不再 open（少一步是一步）
static int g_crash_fd = -1;
// [v12.18.4] 备用信号栈：主线程栈溢出（深递归）引发的 SIGSEGV 必须有独立栈才能进 handler
static char g_alt_stack[64 * 1024];

// [v4.9.3] 前向声明：reinstall 需要在 handler 定义之前引用它
// [v12.18.4] 改为 sigaction + SA_SIGINFO 三参形式（需要 si_code / si_addr）
static void native_crash_handler(int sig, siginfo_t *info, void *uctx);
static void install_diag_crash_handlers();

static void diag_write(int fd, const char *s) {
    if (!s) return;
    size_t n = strlen(s);
    ssize_t written = write(fd, s, n);
    (void) written;
}

// [v12.18.4] 纯 write 的十进制输出（itoa 手写版，避免 snprintf 的潜在锁）
static void diag_write_num(int fd, long long v) {
    char tmp[24];
    char out[24];
    int i = 0, j = 0;
    bool neg = v < 0;
    unsigned long long u = neg ? (unsigned long long) (-v) : (unsigned long long) v;
    if (u == 0) tmp[i++] = '0';
    while (u > 0 && i < 22) { tmp[i++] = (char) ('0' + (int) (u % 10ULL)); u /= 10ULL; }
    if (neg) tmp[i++] = '-';
    while (i > 0) out[j++] = tmp[--i];
    ssize_t written = write(fd, out, (size_t) j);
    (void) written;
}

// [v12.18.4] 纯 write 的十六进制输出
static void diag_write_hex(int fd, unsigned long long v) {
    static const char *kHex = "0123456789abcdef";
    char out[20];
    int j = 0, started = 0;
    for (int shift = 60; shift >= 0; shift -= 4) {
        unsigned int d = (unsigned int) ((v >> shift) & 0xFULL);
        if (d != 0 || started || shift == 0) { out[j++] = kHex[d]; started = 1; }
    }
    ssize_t written = write(fd, out, (size_t) j);
    (void) written;
}

// [v4.9.3] native 面包屑：崩溃前留下最后阶段标记到同一日志文件。
// open/append/close 立即落盘，不依赖 logcat（缓冲区可能被清空或抓不到）。
static void native_crumb(const char *tag) {
    if (!g_crash_log_path[0]) return;
    const int fd = open(g_crash_log_path, O_WRONLY | O_CREAT | O_APPEND, 0666);
    if (fd >= 0) {
        diag_write(fd, "[native] ");
        diag_write(fd, tag);
        diag_write(fd, "\n");
        close(fd);
    }
}

// [v4.9.3] 供 gpu_probe_restore_handlers() 在恢复后重新挂回诊断 handler。
void reinstall_diag_crash_handlers() {
    if (!g_diag_handlers_installed) return;
    install_diag_crash_handlers();
}

/**
 * [v12.18.4] 诊断 handler 安装。
 *
 * 12-03 真机教训（两次连续崩溃都只拿到 "handler 未触发" 的假象）：
 *  1) 旧版第一行是 __android_log_print()，它要走 logd socket + stdio 锁。
 *     如果崩溃发生在 malloc/free 内部（堆损坏最常见的形态），handler 自己就死锁，
 *     进程既不死也不响应 → 系统按 ANR 记录，ApplicationExitInfo 里只剩 reason=6，
 *     真实的 SIGSEGV 信号号被永久丢掉。所以 handler 内只允许 write()。
 *  2) 旧版用 signal() 安装，没有 SA_ONSTACK：主线程栈溢出时 handler 无法运行。
 *  3) 旧版没有超时兜底：一旦卡住就是永久 ANR（而不是 crash），证据链全断。
 *     新版在 handler 入口 alarm(3)，任何一步阻塞都会被 SIGALRM 直接终止进程。
 */
static void install_diag_crash_handlers() {
    if (g_crash_log_path[0] && g_crash_fd < 0) {
        g_crash_fd = open(g_crash_log_path, O_WRONLY | O_CREAT | O_APPEND, 0666);
    }
    // 备用信号栈（只需装一次，重复调用无害）
    static bool alt_ready = false;
    if (!alt_ready) {
        stack_t ss;
        memset(&ss, 0, sizeof(ss));
        ss.ss_sp = g_alt_stack;
        ss.ss_size = sizeof(g_alt_stack);
        ss.ss_flags = 0;
        if (sigaltstack(&ss, nullptr) == 0) alt_ready = true;
    }

    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_sigaction = native_crash_handler;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK | SA_RESETHAND;
    sigemptyset(&sa.sa_mask);
    sigaction(SIGSEGV, &sa, nullptr);
    sigaction(SIGABRT, &sa, nullptr);
    sigaction(SIGBUS,  &sa, nullptr);
    sigaction(SIGILL,  &sa, nullptr);
    sigaction(SIGFPE,  &sa, nullptr);
}

static void native_crash_handler(int sig, siginfo_t *info, void * /*uctx*/) {
    // ---- 从这一行起，只允许 async-signal-safe 调用 ----
    // 硬看门狗：后续任何一步（写盘/backtrace）若卡死，3 秒后 SIGALRM 默认动作
    // 直接终止进程 → 系统记录为 crash 而不是 ANR，证据不会被 ANR 覆盖。
    alarm(3);

    int fd = g_crash_fd;
    if (fd < 0) {
        const char *path = g_crash_log_path[0] ? g_crash_log_path : "/data/local/tmp/ai_chat_crash.log";
        fd = open(path, O_WRONLY | O_CREAT | O_APPEND, 0666);
    }

    if (fd >= 0) {
        const char *name = "UNKNOWN";
        switch (sig) {
            case SIGSEGV: name = "SIGSEGV (11) 空指针/越界访存"; break;
            case SIGABRT: name = "SIGABRT (6)  abort/断言失败"; break;
            case SIGBUS:  name = "SIGBUS  (7)  总线错误/内存映射"; break;
            case SIGILL:  name = "SIGILL  (4)  非法指令"; break;
            case SIGFPE:  name = "SIGFPE  (8)  浮点异常/除零"; break;
        }
        // 第一段：纯数字，绝对落盘。有这一段就能确定「handler 确实被触发过」，
        // 并且能区分空指针（addr=0x0）与野指针/堆损坏（addr=随机地址）。
        diag_write(fd, "\n========== NATIVE CRASH ==========\n[diag] HANDLER_ENTER tid=");
        diag_write_num(fd, (long long) gettid());
        diag_write(fd, " sig=");
        diag_write_num(fd, (long long) sig);
        diag_write(fd, " code=");
        diag_write_num(fd, (long long) (info ? info->si_code : -1));
        diag_write(fd, " addr=0x");
        diag_write_hex(fd, (unsigned long long) (uintptr_t) (info ? info->si_addr : nullptr));
        diag_write(fd, "\n");
        diag_write(fd, "signal: ");
        diag_write(fd, name);
        // [v4.9.3] tombstone 标记：只依赖 write，保证「至少有日志」
        diag_write(fd, "\n--- tombstone ---\n");
        diag_write(fd, "native signal caught; process will terminate.\n");
        diag_write(fd, "backtrace (best effort):\n");
        void *frames[64];
        const int n = backtrace(frames, 64);
        // backtrace_symbols_fd 内部只用 write，bionic 上 signal-safe
        backtrace_symbols_fd(frames, n, fd);
        diag_write(fd, "==================================\n");
        if (fd != g_crash_fd) close(fd);
    }

    alarm(0);
    // 交还系统默认处理：bionic 下 SIG_DFL 会走 debuggerd 生成完整 tombstone
    struct sigaction dfl;
    memset(&dfl, 0, sizeof(dfl));
    dfl.sa_handler = SIG_DFL;
    sigemptyset(&dfl.sa_mask);
    sigaction(sig, &dfl, nullptr);
    raise(sig);
    _exit(139);   // 理论上走不到：raise 已终止进程
}

extern "C"
JNIEXPORT void JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_setCrashLogPathNative(JNIEnv *env, jobject /*unused*/, jstring jpath) {
    if (!jpath) return;
    const char *p = env->GetStringUTFChars(jpath, nullptr);
    if (p) {
        strncpy(g_crash_log_path, p, sizeof(g_crash_log_path) - 1);
        g_crash_log_path[sizeof(g_crash_log_path) - 1] = '\0';
        env->ReleaseStringUTFChars(jpath, p);
    }
    g_diag_handlers_installed = 1;
    // [v12.18.4] 路径变了就重开预置句柄（首次调用时 g_crash_fd 为 -1）
    if (g_crash_fd < 0 && g_crash_log_path[0]) {
        g_crash_fd = open(g_crash_log_path, O_WRONLY | O_CREAT | O_APPEND, 0666);
    }
    install_diag_crash_handlers();
    __android_log_print(ANDROID_LOG_INFO, "llama.cpp", "[diag] crash handler installed: %s (fd=%d)",
                        g_crash_log_path, g_crash_fd);
}

// [v4.9.5] 用户点「停止」时由 Kotlin 调用：立即置位 native 停止标志，
// 让 generateNextToken 循环在下一个 token 边界退出，不再继续 decode。
extern "C"
JNIEXPORT void JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_requestCancelNative(JNIEnv * /*env*/, jobject /*unused*/) {
    g_cancel_generation.store(true);
    native_crumb("CANCEL_REQUESTED");
    __android_log_print(ANDROID_LOG_INFO, "llama.cpp", "[v4.9.5] native cancel requested");
}

extern "C"
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *, void *) {
    // 先保持纯 CPU 安全基线，激活决策推迟到 load model 时
    setenv("GGML_DISABLE_OPENCL", "1", 1);
    setenv("GGML_DISABLE_VULKAN", "1", 1);
    __android_log_print(ANDROID_LOG_INFO, "llama.cpp",
                        "[gpu11] JNI_OnLoad: CPU baseline set; OpenCL activates on model load "
                        "(built=%d)", MINILLAMA_OPENCL_BUILT);
    return JNI_VERSION_1_6;
}

template<class T>
static std::string join(const std::vector<T> &values, const std::string &delim) {
    std::ostringstream str;
    for (size_t i = 0; i < values.size(); i++) {
        str << values[i];
        if (i < values.size() - 1) { str << delim; }
    }
    return str.str();
}

/**
 * LLama resources: context, model, batch and sampler
 */
// v4.2 线程策略：只吃大核。decode 是内存带宽瓶颈，A510 小核带宽只有大核的
// 1/3 左右，掺进来反而增加同步开销拖慢 t/s。8 核手机（如 8 Gen 2：1 X3 + 4 A7xx
// 大核簇 + 3 A510 小核）按 8 - 3 = 5 线程，正好等于大核簇数量。
constexpr int   N_THREADS_MIN           = 2;
constexpr int   N_THREADS_MAX           = 5;
constexpr int   N_THREADS_HEADROOM      = 3;

constexpr int   DEFAULT_CONTEXT_SIZE    = 8192;
constexpr int   OVERFLOW_HEADROOM       = 4;
constexpr int   BATCH_SIZE              = 512;
// 生成参数（v3.9）：temp 0.6 / top_p 0.92 / top_k 40 / repeat 1.15 / presence 0.25。
// v3.8 把 temp 压到 0.2 且关掉 repeat 惩罚（1.0=禁用），结果 1.5B 一旦采样到数字 token
// 就锁死在 "3333…" —— 低温把 logit 差距按 1/0.2 放大 5 倍，重复惩罚在峰值前完全无效。
// 实测必须"适度温度 + 开启重复惩罚"才能既稳定又不复读。
constexpr float DEFAULT_SAMPLER_TEMP    = 0.6f;

// [speculative] 投机解码：草稿模型每轮连吐的 token 数（n_max）。
// 用户要求 3~4；取 3 在移动端 GPU 上是接受率与验证开销的折中。
constexpr int   SPEC_N_DRAFT            = 3;

static llama_model                      * g_model;
static llama_context                    * g_context;
static llama_batch                        g_batch;

/**
 * [v6.3] 实际 KV 容量上限。
 *
 * 旧实现到处用 DEFAULT_CONTEXT_SIZE(8192) 做容量判断，但 init_context 只是"警告"
 * 模型训练上下文更小（MiniCPM5-2.6B = 4096）却不钳制，llama 实际只分配 4096 个 cell。
 * 于是：代码以为还有 4000+ 空间 → stop_generation_position 设到 4096 以外 →
 * 位置越过训练范围，模型立刻输出 EOS/乱码（真机表现："围栏只出现 1 次""无完整代码块"
 * "刚写一半就截断"）。
 * 统一以 llama 真实分配的 n_ctx 为准，容量判断、生成预算都对齐实际值。
 */
static int ctx_limit() {
    if (g_context) {
        const int n = (int) llama_n_ctx(g_context);
        if (n > 0) return n;
    }
    return DEFAULT_CONTEXT_SIZE;
}
static common_chat_templates_ptr          g_chat_templates;
static common_sampler                   * g_sampler;

// [speculative] 草稿模型相关资源。g_spec_enabled 为 true 时 generateNextToken
// 走投机路径；草稿模型加载失败/词表不匹配时保持 false，自动回退单模型路径。
static llama_model                      * g_model_draft   = nullptr;
static llama_context                    * g_context_draft = nullptr;
static llama_batch                        g_batch_draft;
static common_sampler                   * g_sampler_draft = nullptr;
static bool                               g_spec_enabled  = false;
static bool                               g_batch_draft_init = false;
// draft 侧的当前位置，与 target 的 current_position 同步推进。
static llama_pos                          g_draft_position = 0;

// [v12.18.5] 释放当前模型相关的全部运行期资源，并把指针置空。
// 修复两个真 bug：
//  1) load() 里旧实现直接 `g_model = model` 覆盖指针，**旧模型从不释放**——
//     2.4GB 权重 + 全部 tensor 一直泄漏到进程退出。本 App 支持「编程模型 / 对话模型」
//     双模型切换，切一次就是 4.8GB 常驻，必然触发系统 thrash（主线程被页面回收拖死
//     → Input dispatching 超时 → ANR），这也是 12-02/12-03 反复 ANR/被杀的主因之一。
//  2) unload() 释放后没有置空 → g_model/g_context/g_sampler 成了悬垂指针，
//     任何后续调用都是 use-after-free（表现为随机地址的 SIGSEGV）。
static void release_runtime_models() {
    // 采样器持有 model 的词表指针，必须先于 model 释放
    if (g_sampler) { common_sampler_free(g_sampler); g_sampler = nullptr; }
    if (g_sampler_draft) { common_sampler_free(g_sampler_draft); g_sampler_draft = nullptr; }
    if (g_batch_draft_init) { llama_batch_free(g_batch_draft); g_batch_draft_init = false; }
    if (g_context_draft) { llama_free(g_context_draft); g_context_draft = nullptr; }
    if (g_model_draft) { llama_model_free(g_model_draft); g_model_draft = nullptr; }
    g_spec_enabled = false;
    // 先 context 后 model（context 引用 model）
    if (g_context) { llama_free(g_context); g_context = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    g_chat_templates.reset();
    // 换模型后前缀缓存必然失效
    g_system_prompt_decoded = false;
    g_cached_system_prompt.clear();
    g_cached_sys_tokens = 0;
}


extern "C"
JNIEXPORT void JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_init(JNIEnv *env, jobject /*unused*/, jstring nativeLibDir) {
    // Set llama log handler to Android
    llama_log_set(aichat_android_log_callback, nullptr);

    // Loading all CPU backend variants
    const auto *path_to_backend = env->GetStringUTFChars(nativeLibDir, 0);
    LOGi("Loading backends from %s", path_to_backend);
    g_native_lib_dir = path_to_backend;
    ggml_backend_load_all_from_path(path_to_backend);
    env->ReleaseStringUTFChars(nativeLibDir, path_to_backend);

    // Initialize backends
    llama_backend_init();
    LOGi("Backend initiated; Log handler set.");
}

extern "C"
JNIEXPORT void JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_setNGpuLayers(JNIEnv * /*env*/, jobject /*unused*/, jint n) {
    // v4.1 安全钳制：>20 或 <0（全部卸载）一律钳到 20，防止超出 OpenCL 显存边界；
    // 0=纯 CPU 合法保留，1~20 原样生效。
    if (n < 0 || n > kMaxGpuLayers) {
        LOGw("[gpu11] requested n_gpu_layers=%d exceeds safe cap %d, clamped", n, kMaxGpuLayers);
        n = kMaxGpuLayers;
    }
    g_n_gpu_layers = n;
    LOGi("[gpu11] setNGpuLayers=%d", g_n_gpu_layers);
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_load(JNIEnv *env, jobject, jstring jmodel_path) {
    JNI_TRY
    GenLockGuard _gen_lock;   // [v4.9.5] 加载/卸载与生成串行化
    g_cancel_generation.store(true);
    native_crumb("LOAD_MODEL_BEGIN");
    // [v12.18.5] 关键：装载新模型前必须先释放旧模型。
    // 旧实现直接覆盖 g_model 指针，旧模型 2.4GB 常驻不释放；双模型切换 = 4.8GB，
    // 直接把设备拖进 thrash（页面回收 → 主线程卡死 → ANR）。释放后单模型装载
    // 峰值内存立刻降一半，同时消除 unload 之后的悬垂指针风险。
    release_runtime_models();
    native_crumb("OLD_MODEL_RELEASED");
    llama_model_params model_params = llama_model_default_params();
    // [v12.16] 挂装载进度回调（llama.cpp 原生支持，权重分块加载时持续回报 0~1）
    g_load_progress.store(0.f);
    model_params.progress_callback = &load_progress_cb;
    model_params.progress_callback_user_data = nullptr;

    // [gpu11] 模型加载前激活 OpenCL 后端并把全部层卸载到 GPU。
    // n_gpu_layers 属于 llama_model_params（不是 context params），必须在此设置；
    // -1 表示全部层。GPU 不可用/驱动异常时 gpu_try_activate() 自动回退 CPU（n_gpu_layers=0）。
    const bool gpuReady = gpu_try_activate();
    // UI 可覆盖卸载层数：g_n_gpu_layers=-1 全卸载，>=0 部分卸载，GPU 不可用时强制 0。
    model_params.n_gpu_layers = gpuReady ? g_n_gpu_layers : 0;
    LOGi("[gpu11] model load: n_gpu_layers=%d gpuReady=%d (requested=%d)",
         model_params.n_gpu_layers, gpuReady ? 1 : 0, g_n_gpu_layers);

    const auto *model_path = env->GetStringUTFChars(jmodel_path, 0);
    LOGd("%s: Loading model from: \n%s\n", __func__, model_path);

    native_crumb("MODEL_FILE_LOADING");
    auto *model = llama_model_load_from_file(model_path, model_params);
    env->ReleaseStringUTFChars(jmodel_path, model_path);
    native_crumb("MODEL_FILE_LOADED");
    if (!model) {
        native_crumb("MODEL_LOAD_FAILED");
        return 1;
    }
    g_model = model;
    g_load_progress.store(1.f);   // [v12.16] 装载完成
    // 换模型后，旧的前缀缓存失效。
    g_system_prompt_decoded = false;
    g_cached_system_prompt.clear();
    g_cached_sys_tokens = 0;
    native_crumb("LOAD_MODEL_DONE");
    return 0;
    JNI_CATCH_RET(1)
}

/**
 * [speculative] 加载草稿模型（如 Qwen2.5-Coder-0.5B.gguf）。
 * 返回 0 表示可用；非 0 表示校验失败并自动回退单模型路径。
 * 必须在 load() 之后、prepare() 之前调用。
 */
extern "C"
JNIEXPORT jint JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_loadDraftModel(JNIEnv *env, jobject, jstring jdraft_path) {
    g_spec_enabled = false;
    if (!g_model) {
        LOGe("[spec] loadDraftModel called before target model loaded");
        return 1;
    }

    llama_model_params dmp = llama_model_default_params();
    // 草稿模型同样卸载到 GPU（若 OpenCL 可用），否则草稿阶段会拖慢整体。
    const bool gpuReady = gpu_try_activate();
    dmp.n_gpu_layers = gpuReady ? -1 : 0;

    const auto *draft_path = env->GetStringUTFChars(jdraft_path, 0);
    LOGi("[spec] loading draft model from %s (n_gpu_layers=%d)", draft_path, dmp.n_gpu_layers);
    auto *draft = llama_model_load_from_file(draft_path, dmp);
    env->ReleaseStringUTFChars(jdraft_path, draft_path);
    if (!draft) {
        LOGe("[spec] failed to load draft model, falling back to single model");
        return 2;
    }

    // 词表必须兼容：大小相近 + 逐 token 文本一致（Qwen2.5-Coder 0.5B/1.5B 应满足）。
    const auto *vocab_tgt = llama_model_get_vocab(g_model);
    const auto *vocab_dft = llama_model_get_vocab(draft);
    if (llama_vocab_type(vocab_tgt) != llama_vocab_type(vocab_dft)) {
        LOGe("[spec] vocab type mismatch, disable speculation");
        llama_model_free(draft);
        return 3;
    }
    const int n_tgt = llama_vocab_n_tokens(vocab_tgt);
    const int n_dft = llama_vocab_n_tokens(vocab_dft);
    if (std::abs(n_tgt - n_dft) > 8) {
        LOGe("[spec] vocab size mismatch (%d vs %d), disable speculation", n_tgt, n_dft);
        llama_model_free(draft);
        return 4;
    }
    const int n_cmp = std::min(n_tgt, n_dft);
    for (int i = 0; i < n_cmp; ++i) {
        if (std::strcmp(llama_vocab_get_text(vocab_tgt, i),
                        llama_vocab_get_text(vocab_dft, i)) != 0) {
            LOGe("[spec] vocab token %d differs, disable speculation", i);
            llama_model_free(draft);
            return 5;
        }
    }
    // BOS/EOS 必须一致，否则对话模板与停止条件会错乱。
    if (llama_vocab_get_add_bos(vocab_tgt) != llama_vocab_get_add_bos(vocab_dft) ||
        llama_vocab_bos(vocab_tgt) != llama_vocab_bos(vocab_dft) ||
        llama_vocab_eos(vocab_tgt) != llama_vocab_eos(vocab_dft)) {
        LOGe("[spec] BOS/EOS mismatch, disable speculation");
        llama_model_free(draft);
        return 6;
    }

    if (g_model_draft) llama_model_free(g_model_draft);
    g_model_draft = draft;
    LOGi("[spec] draft model OK (vocab=%d), speculation ENABLED", n_dft);
    return 0;
}

static llama_context *init_context(llama_model *model, const int n_ctx = DEFAULT_CONTEXT_SIZE) {
    if (!model) {
        LOGe("%s: model cannot be null", __func__);
        return nullptr;
    }

    // Multi-threading setup
    const int n_threads = std::max(N_THREADS_MIN, std::min(N_THREADS_MAX,
                                                     (int) sysconf(_SC_NPROCESSORS_ONLN) -
                                                     N_THREADS_HEADROOM));
    LOGi("%s: Using %d threads", __func__, n_threads);

    // Context parameters setup
    llama_context_params ctx_params = llama_context_default_params();
    const int trained_context_size = llama_model_n_ctx_train(model);
    // [v6.3] 真正钳制到训练上下文（原来只打警告不钳制）：
    // 超出训练范围的位置 RoPE 无意义，模型会立刻输出 EOS/乱码，表现为"生成秒断"。
    int effective_ctx = n_ctx;
    if (trained_context_size > 0 && effective_ctx > trained_context_size) {
        LOGw("%s: Model trained with %d context; clamping n_ctx %d -> %d",
             __func__, trained_context_size, effective_ctx, trained_context_size);
        effective_ctx = trained_context_size;
    }
    ctx_params.n_ctx = effective_ctx;
    ctx_params.n_batch = BATCH_SIZE;
    ctx_params.n_ubatch = BATCH_SIZE;
    ctx_params.n_threads = n_threads;
    ctx_params.n_threads_batch = n_threads;

    // [gpu11] KV cache 卸载到 GPU（层卸载已在 load() 里通过 n_gpu_layers 完成）。
    // flash_attn 强制关闭（OpenCL 下 FA 缺 kernel 会崩，llama.cpp issue #21501）。
    // gpu_try_activate() 带进程级缓存，重复调用结果一致；失败自动回退纯 CPU。
    const bool gpuReady = gpu_try_activate();
    ctx_params.offload_kqv = gpuReady ? true : false;
#if defined(LLAMA_FLASH_ATTN_TYPE_DISABLED)
    // GPU(OpenCL) 下 FA 缺 kernel 会崩（llama.cpp #21501），必须关；
    // CPU 下交给 llama 自选 AUTO，prefill 能快一截。
    ctx_params.flash_attn_type = gpuReady ? LLAMA_FLASH_ATTN_TYPE_DISABLED
                                          : LLAMA_FLASH_ATTN_TYPE_AUTO;
#endif
    LOGi("[gpu11] context: offload_kqv=%d flash_attn=%d gpuReady=%d",
         ctx_params.offload_kqv ? 1 : 0, (int) ctx_params.flash_attn_type, gpuReady ? 1 : 0);
    auto *context = llama_init_from_model(g_model, ctx_params);
    if (context == nullptr) {
        LOGe("%s: llama_new_context_with_model() returned null)", __func__);
    }
    return context;
}

static common_sampler *new_sampler(float temp) {
    common_params_sampling sparams;
    // v3.9 反退化采样（"3333…" 事故后的定稿参数）：
    //   temperature 0.6   ：太低会锁死在单 token 循环，太高会自创语法
    //   repeat 1.15       ：乘法重复惩罚，是打断 "3 3 3 3" 最有效的一道闸
    //   penalty_last_n128 ：窗口放大到 128，覆盖整段退化前缀
    //   presence 0.25     ：温和加成惩罚，避免把正常 token 压到负值
    //   top_p 0.92 / top_k 40：剪长尾但不剪掉合法候选
    sparams.temp            = temp;
    sparams.penalty_last_n  = 128;
    sparams.penalty_repeat  = 1.15f;
    sparams.penalty_present = 0.25f;
    sparams.penalty_freq    = 0.0f;
    sparams.top_p           = 0.92f;
    sparams.top_k           = 40;
    sparams.min_p           = 0.05f;
    // DRY：llama.cpp 官方的"序列复读"惩罚，专治 "3 3 3 3…" 这种整段重复，
    // 比单纯的 repeat penalty 更精准（不会误伤正常的重复标识符）。
    sparams.dry_multiplier      = 0.8f;
    sparams.dry_base            = 1.75f;
    sparams.dry_allowed_length  = 2;
    sparams.dry_penalty_last_n  = 128;
    return common_sampler_init(g_model, sparams);
}

/**
 * [v12.20.0] 装载后的公共准备流程（上下文 / batch / chat 模板 / 采样器 / 停止 token）。
 * n_ctx 由调用方决定：纯文本走 DEFAULT_CONTEXT_SIZE；多模态固定 2048
 * （视觉 token 极耗 KV 内存，Q8 主模型 + F16 投影器本就吃满内存，必须限上下文）。
 */
static int prepare_runtime(const int n_ctx) {
    auto *context = init_context(g_model, n_ctx);
    if (!context) { return 1; }
    g_context = context;
    g_batch = llama_batch_init(BATCH_SIZE, 0, 1);
    g_chat_templates = common_chat_templates_init(g_model, "");
    g_sampler = new_sampler(DEFAULT_SAMPLER_TEMP);

    // [stop] 显式解析 <|im_end|> 的 token id（Qwen2.5 通常是 151645）。
    // 只靠 llama_vocab_is_eog 在有模板抖动/特殊 GGUF 时可能漏判，这里把 EOS/EOT 一并纳入。
    {
        const auto t = common_tokenize(g_context, "<|im_end|>", false, true);
        g_stop_im_end = (t.size() == 1) ? t[0] : -1;
        const auto *vocab = llama_model_get_vocab(g_model);
        LOGi("[stop] <|im_end|> id=%d (tokens=%zu), eog_eos=%d, eot=%d",
             (int) g_stop_im_end, t.size(),
             (int) llama_vocab_eos(vocab), (int) llama_vocab_eot(vocab));
        if (t.size() != 1) {
            LOGw("[stop] <|im_end|> 被切成 %zu 个 token，仅依赖 is_eog 判定", t.size());
        }
    }

    // [speculative] 投机解码已停用：真机实测该功能使速度从 17.8 掉到 0.8 token/s，
    // 且输出退化为乱码（每轮 3draft+1batch+2N 重解码 + 6 次 15 万词表 argmax，
    // 开销远超收益）。保留全部代码便于以后修复，但强制不激活，始终走稳定单 token 路径。
    const bool SPECULATION_DISABLED = true;
    if (!SPECULATION_DISABLED && g_model_draft && g_spec_enabled == false) {
        auto *dctx = init_context(g_model_draft);
        if (dctx) {
            g_context_draft = dctx;
            g_batch_draft = llama_batch_init(BATCH_SIZE, 0, 1);
            g_batch_draft_init = true;
            // 草稿采样器用贪心（temp=0）：投机验证需要确定性，且 draft 只负责
            // 提出候选 token，不追求多样性；重复惩罚由 target 侧 sampler 承担。
            common_params_sampling dsp;
            dsp.temp = 0.0f;
            g_sampler_draft = common_sampler_init(g_model_draft, dsp);
            g_draft_position = 0;
            if (g_sampler_draft) {
                g_spec_enabled = true;
                LOGi("[spec] draft context/sampler ready, speculation ACTIVE (n_draft=%d)", SPEC_N_DRAFT);
            }
        }
        if (!g_spec_enabled) {
            LOGw("[spec] draft init failed, falling back to single model");
        }
    }
    return 0;
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_prepare(JNIEnv * /*env*/, jobject /*unused*/) {
    return prepare_runtime(DEFAULT_CONTEXT_SIZE);
}

static std::string get_backend() {
    std::vector<std::string> backends;
    for (size_t i = 0; i < ggml_backend_reg_count(); i++) {
        auto *reg = ggml_backend_reg_get(i);
        std::string name = ggml_backend_reg_name(reg);
        if (name != "CPU") {
            backends.push_back(ggml_backend_reg_name(reg));
        }
    }
    return backends.empty() ? "CPU" : join(backends, ",");
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_systemInfo(JNIEnv *env, jobject /*unused*/) {
    return env->NewStringUTF(llama_print_system_info());
}


/**
 * Completion loop's long-term states:
 * - chat management
 * - position tracking
 */
constexpr const char *ROLE_SYSTEM       = "system";
constexpr const char *ROLE_USER         = "user";
constexpr const char *ROLE_ASSISTANT    = "assistant";

static std::vector<common_chat_msg> chat_msgs;
static llama_pos system_prompt_position;
static llama_pos current_position;
static llama_pos stop_generation_position;

static void reset_long_term_states(const bool clear_kv_cache = true) {
    chat_msgs.clear();
    system_prompt_position = 0;
    current_position = 0;

    if (clear_kv_cache) {
        // [v12.18.5] 上下文可能已被 release_runtime_models() 释放并置空
        //（未装载 / 已卸载），此时再碰 g_context 就是空指针解引用。
        if (!g_context) return;
        llama_memory_clear(llama_get_memory(g_context), false);
        // [speculative] 同步重置草稿模型状态，保证两模型从同一起点开始。
        if (g_spec_enabled) {
            llama_memory_clear(llama_get_memory(g_context_draft), false);
            g_draft_position = 0;
            if (g_sampler_draft) common_sampler_reset(g_sampler_draft);
        }
    }
}

/**
 * TODO-hyin: implement sliding-window version as a better alternative
 *
 * Context shifting by discarding the older half of the tokens appended after system prompt:
 * - take the [system_prompt_position] first tokens from the original prompt
 * - take half of the last (system_prompt_position - system_prompt_position) tokens
 * - recompute the logits in batches
 */
static void shift_context() {
    const int n_discard = (current_position - system_prompt_position) / 2;
    LOGi("%s: Discarding %d tokens", __func__, n_discard);
    llama_memory_seq_rm(llama_get_memory(g_context), 0, system_prompt_position, system_prompt_position + n_discard);
    llama_memory_seq_add(llama_get_memory(g_context), 0, system_prompt_position + n_discard, current_position, -n_discard);
    // [speculative] draft 与 target 位置始终一致，同步 shift。
    if (g_spec_enabled) {
        llama_memory_seq_rm(llama_get_memory(g_context_draft), 0, system_prompt_position, system_prompt_position + n_discard);
        llama_memory_seq_add(llama_get_memory(g_context_draft), 0, system_prompt_position + n_discard, g_draft_position, -n_discard);
        g_draft_position -= n_discard;
    }
    current_position -= n_discard;
    LOGi("%s: Context shifting done! Current position: %d", __func__, current_position);
}

/**
 * 已真正解码进 KV 的完整 Prompt 文本（v4.0 新增，取代 v3.x 的 diff 拼接）。
 *
 * v3.x 的做法：每轮让 common_chat_format_single 自己算「相对历史的增量」。
 * 该函数内部是 `fmt_new.substr(fmt_past.size())`——两个致命问题：
 *   1) 没有前缀校验，模板一抖动（换行/空白差异）就会截出半截标签；
 *   2) fmt_past 比 fmt_new 长时 substr 直接抛 std::out_of_range，穿过 JNI 崩进程。
 * 一旦截出的增量不是「<|im_start|>assistant\n 之后的新内容」，模型就是在续写
 * 半截标签或系统提示词——这正是「模型把内部提示词当回答吐出来」的直接原因。
 *
 * v4.0 改为：每轮都用模板重新渲染【完整对话】，再和 g_decoded_prefix 做严格前缀比对，
 * 只有确认「已解码前缀完全相同」才只喂增量；否则整段清 KV 重建。
 */
static std::string g_decoded_prefix;
static bool        g_using_jinja = true;

/** 只把消息记入历史，不再由它计算任何 diff 文本。 */
static void push_message(const std::string &role, const std::string &content) {
    common_chat_msg msg;
    msg.role = role;
    msg.content = content;
    chat_msgs.push_back(msg);
    LOGi("[prompt] history += %s (%zu chars)", role.c_str(), content.size());
}

/**
 * 用模型自带模板把【整段对话】渲染成完整文本。
 * jinja 优先（能读到 GGUF 里真正的模板），失败时回退 llama.cpp 内置格式。
 * add_bos/add_eos 强制 false：Qwen 的 <|im_start|> 已覆盖 BOS 语义，
 * 再追加一次 BOS(<|endoftext|>) 会让模型一开头就认为文档结束。
 */
static std::string render_conversation(bool add_ass, bool &ok) {
    common_chat_templates_inputs inputs;
    inputs.messages              = chat_msgs;
    inputs.add_generation_prompt = add_ass;
    inputs.add_bos               = false;
    inputs.add_eos               = false;
    inputs.use_jinja             = g_using_jinja;
    // [v5.0] 恢复 v3.2 验证过的 Qwen3 思考模式关闭：
    // Qwen3 是 thinking 模型，默认会在 <think> 里烧掉全部 token 预算，正文只剩几行
    // （表现为「1697 tokens 却只吐 2 行代码、连续多稿被敷衍闸拦截」）。
    // 双写：struct 字段（读 inputs.enable_thinking 的模板）+ chat_template_kwargs
    //（Qwen3 官方模板 `enable_thinking is defined and enable_thinking is false`）。
    // kwargs 的值会被 json::parse，必须传布尔字面量 "false" 而非带引号字符串。
    // Qwen2.5-Coder / MiniCPM 模板无 thinking 分支，这两个设置对它们无任何副作用。
    inputs.enable_thinking                        = false;
    inputs.chat_template_kwargs["enable_thinking"] = "false";
    try {
        return common_chat_templates_apply(g_chat_templates.get(), inputs).prompt;
    } catch (const std::exception &e) {
        LOGw("[prompt] jinja render failed (%s), fallback to legacy", e.what());
        if (!g_using_jinja) { ok = false; return {}; }
        g_using_jinja      = false;
        inputs.use_jinja   = false;
        try {
            return common_chat_templates_apply(g_chat_templates.get(), inputs).prompt;
        } catch (const std::exception &e2) {
            LOGe("[prompt] legacy render failed (%s)", e2.what());
            ok = false;
            return {};
        }
    }
}

/**
 * 把真实 Prompt 打进 logcat（换行转义成 \n，方便肉眼核对 ChatML），并做结构自检：
 * 必须以 <|im_start|> 开头；生成轮必须以 <|im_start|>assistant\n 结尾。
 */
static void log_prompt(const char *tag, const std::string &p) {
    std::string esc;
    esc.reserve(p.size() + 32);
    for (const char c : p) {
        if (c == '\n')      esc += "\\n";
        else if (c == '\r') esc += "\\r";
        else                esc += c;
    }
    const size_t cap = 1600;
    LOGi("[prompt] ===== %s (%zu chars) =====\n%s%s",
         tag, p.size(), esc.substr(0, cap).c_str(),
         esc.size() > cap ? " …(log 截断，完整内容见 token 列表)" : "");

    const bool starts_ok = p.rfind("<|im_start|>", 0) == 0;
    static const std::string ASS_TAIL = "<|im_start|>assistant\n";
    const bool ends_ass = p.size() >= ASS_TAIL.size() &&
                          p.compare(p.size() - ASS_TAIL.size(), ASS_TAIL.size(), ASS_TAIL) == 0;
    int n_start = 0, n_end = 0;
    for (size_t pos = p.find("<|im_start|>"); pos != std::string::npos;
         pos = p.find("<|im_start|>", pos + 1)) n_start++;
    for (size_t pos = p.find("<|im_end|>"); pos != std::string::npos;
         pos = p.find("<|im_end|>", pos + 1)) n_end++;
    LOGi("[prompt] check: start_ok=%d assistant_tail=%d im_start=%d im_end=%d",
         (int) starts_ok, (int) ends_ass, n_start, n_end);
    if (!starts_ok) {
        LOGw("[prompt] WARNING: prompt 不是以 <|im_start|> 开头，模型可能直接续写原文");
    }
    if (ends_ass == false && p.find("<|im_start|>assistant") == std::string::npos) {
        LOGw("[prompt] WARNING: 缺少 assistant 引导标记，模型会把系统提示词当正文续写");
    }
}

/**
 * Completion loop's short-term states:
 * - stop generation position
 * - token chars caching
 * - current assistant message being generated
 */

/**
 * 上一次生成是怎么结束的（决定 Kotlin 侧是否判定为"被截断"）：
 *   0 = 未知 / 还没开始
 *   1 = 正常遇到 EOG（<|im_end|> / <|endoftext|>）
 *   2 = 达到 n_predict 上限（预算用尽 = 截断）
 *   3 = llama_decode 失败（显存/OpenCL 出错 = 截断）
 *   4 = 退化复读（同一 token/字符死循环）
 * 只有 1 才算"模型自己写完了"。
 */
static int g_last_stop_reason = 0;
constexpr int STOP_REASON_UNKNOWN = 0;
constexpr int STOP_REASON_EOG     = 1;
constexpr int STOP_REASON_LIMIT   = 2;
constexpr int STOP_REASON_DECODE  = 3;
constexpr int STOP_REASON_REPEAT  = 4;

// 退化（复读）检测状态：连续同 token 或同字符超阈值就直接停，交给上层重试。
static llama_token g_last_tok       = -1;
static int         g_same_tok_count = 0;
static char        g_last_char      = 0;
static int         g_same_char_count = 0;
constexpr int REPEAT_MAX_SAME_TOKEN = 16;
constexpr int REPEAT_MAX_SAME_CHAR  = 24;

static void reset_repeat_guard() {
    g_last_tok = -1;
    g_same_tok_count = 0;
    g_last_char = 0;
    g_same_char_count = 0;
}
static std::string cached_token_chars;
static std::ostringstream assistant_ss;

static void reset_short_term_states() {
    stop_generation_position = 0;
    cached_token_chars.clear();
    assistant_ss.str("");
}

static int decode_tokens_in_batches(
        llama_context *context,
        llama_batch &batch,
        const llama_tokens &tokens,
        const llama_pos start_pos,
        const bool compute_last_logit = false) {
    LOGd("%s: Decode %d tokens starting at position %d", __func__, (int) tokens.size(), start_pos);
    for (int i = 0; i < (int) tokens.size(); i += BATCH_SIZE) {
        const int cur_batch_size = std::min((int) tokens.size() - i, BATCH_SIZE);
        common_batch_clear(batch);
        LOGv("%s: Preparing a batch size of %d starting at: %d", __func__, cur_batch_size, i);

        // v4.8.2: batch 中途 shift 是致命的——shift_context() 前移 KV 后，
        // 本循环后续 token 的 position 仍按旧 start_pos+i+j 计算，与 KV 实际位置
        // 错位，llama_decode 会在越界/空洞位置读写 -> native SIGSEGV（"跑一会儿闪退"）。
        // 容量预判已上移到调用方（不够则整段重建），这里只做安全中止兜底。
        if (start_pos + i + cur_batch_size >= ctx_limit() - OVERFLOW_HEADROOM) {
            LOGe("%s: batch won't fit (pos=%d i=%d n=%d) -> abort (no mid-batch shift)",
                 __func__, (int) start_pos, i, cur_batch_size);
            return 2;
        }

        for (int j = 0; j < cur_batch_size; j++) {
            const llama_token token_id = tokens[i + j];
            const llama_pos position = start_pos + i + j;
            const bool want_logit = compute_last_logit && (i + j == (int) tokens.size() - 1);
            common_batch_add(batch, token_id, position, {0}, want_logit);
        }

        const int decode_result = llama_decode(context, batch);
        if (decode_result) {
            LOGe("%s: llama_decode failed w/ %d", __func__, decode_result);
            return 1;
        }
    }
    return 0;
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_processSystemPrompt(
        JNIEnv *env,
        jobject /*unused*/,
        jstring jsystem_prompt
) {
    JNI_TRY
    GenLockGuard _gen_lock;   // [v4.9.5] system 注入重建 KV 时与生成串行化
    const auto *system_prompt = env->GetStringUTFChars(jsystem_prompt, nullptr);
    std::string sys_text(system_prompt);
    env->ReleaseStringUTFChars(jsystem_prompt, system_prompt);

    LOGi("[prompt] setSystemPrompt: %zu chars, jinja=%d", sys_text.size(), (int) g_using_jinja);

    // 1) 硬复位：KV / 位置 / 消息历史 / 采样器 / 退化计数，全部归零。
    //    注意 reset_long_term_states 会清 chat_msgs，所以必须先复位再压入 system。
    reset_long_term_states();
    reset_short_term_states();
    reset_repeat_guard();
    if (g_sampler) { common_sampler_reset(g_sampler); }
    g_decoded_prefix.clear();
    g_system_prompt_decoded = false;

    // 2) 消息历史只有 system 一条（system 永远不拼进 user 里）
    push_message(ROLE_SYSTEM, sys_text);

    // 3) 用模板渲染完整前缀（不带 assistant 引导）
    bool ok = true;
    const std::string full = render_conversation(false, ok);
    if (!ok || full.empty()) {
        LOGe("%s: render_conversation failed", __func__);
        return 3;
    }
    log_prompt("system", full);

    // 4) 分词：文本已是完整 ChatML，禁止再追加 special token
    const auto tokens = common_tokenize(g_context, full, /*add_special=*/false, /*parse_special=*/true);
    LOGi("[prompt] system tokens=%zu, first=%d %d %d",
         tokens.size(),
         tokens.empty() ? -1 : (int) tokens[0],
         tokens.size() > 1 ? (int) tokens[1] : -1,
         tokens.size() > 2 ? (int) tokens[2] : -1);
    for (const auto id : tokens) {
        LOGv("token: `%s`\t -> `%d`", common_token_to_piece(g_context, id).c_str(), id);
    }

    const int max_batch_size = ctx_limit() - OVERFLOW_HEADROOM;
    if ((int) tokens.size() > max_batch_size) {
        LOGe("%s: System prompt too long! %d tokens, max %d", __func__, (int) tokens.size(), max_batch_size);
        return 1;
    }

    if (decode_tokens_in_batches(g_context, g_batch, tokens, 0)) {
        LOGe("%s: llama_decode() failed!", __func__);
        return 2;
    }

    current_position = system_prompt_position = (int) tokens.size();
    g_decoded_prefix        = full;
    g_system_prompt_decoded = true;
    g_cached_system_prompt  = full;
    g_cached_sys_tokens     = (int) tokens.size();
    LOGi("[prompt] system prefix decoded: %d tokens, position=%d", (int) tokens.size(), (int) current_position);
    return 0;
    JNI_CATCH_RET(1)
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_processUserPrompt(
        JNIEnv *env,
        jobject /*unused*/,
        jstring juser_prompt,
        jint n_predict
) {
    JNI_TRY
    // [v4.9.5] 与 generateNextToken 共用同一把锁，杜绝「边生成边喂新 prompt」
    // 对 KV / batch / current_position 的并发踩踏（本次崩溃的直接原因）。
    GenLockGuard _gen_lock;
    g_cancel_generation.store(false);   // 新一轮 prompt 到来，清除上一轮的停止标志
    reset_short_term_states();
    reset_repeat_guard();
    g_last_stop_reason = STOP_REASON_UNKNOWN;

    const auto *const user_prompt = env->GetStringUTFChars(juser_prompt, nullptr);
    std::string user_text(user_prompt);
    env->ReleaseStringUTFChars(juser_prompt, user_prompt);
    LOGi("[prompt] user turn: %zu chars", user_text.size());

    if (chat_msgs.empty() || chat_msgs.front().role != ROLE_SYSTEM) {
        // 没注入过 system（例如刚卸载重载），先垫一条兜底，避免首轮没有 system 段。
        LOGe("%s: system prompt missing, user turn rejected", __func__);
        return 3;
    }

    // 1) user 只作为一条独立消息进历史，绝不与 system 文本拼接
    push_message(ROLE_USER, user_text);

    // 2) 渲染完整对话（带 <|im_start|>assistant\n 引导）
    bool ok = true;
    const std::string full = render_conversation(true, ok);
    if (!ok || full.empty()) {
        LOGe("%s: render_conversation failed", __func__);
        return 3;
    }
    log_prompt("full", full);

    // 3) 前缀校验：只有「已解码前缀完全相同」才走增量，否则整段重建。
    std::string delta;
    bool rebuild = true;
    if (!g_decoded_prefix.empty() && full.size() > g_decoded_prefix.size() &&
        full.compare(0, g_decoded_prefix.size(), g_decoded_prefix) == 0) {
        delta   = full.substr(g_decoded_prefix.size());
        rebuild = false;
        LOGi("[prompt] prefix MATCH (%zu chars decoded), delta=%zu chars -> decode delta only",
             g_decoded_prefix.size(), delta.size());
    } else {
        LOGw("[prompt] prefix MISMATCH (decoded=%zu, full=%zu) -> wipe KV and rebuild整段",
             g_decoded_prefix.size(), full.size());
        const auto history = chat_msgs;          // reset 会清空历史，先存一份
        reset_long_term_states();
        reset_short_term_states();
        reset_repeat_guard();
        chat_msgs = history;
        if (g_sampler) { common_sampler_reset(g_sampler); }
    }

    // 4) 分词（文本自带全部特殊标记，add_special 必须 false）
    const auto tokens = common_tokenize(g_context, rebuild ? full : delta,
                                       /*add_special=*/false, /*parse_special=*/true);
    for (const auto id : tokens) {
        LOGv("token: `%s`\t -> `%d`", common_token_to_piece(g_context, id).c_str(), id);
    }

    const int max_batch_size = ctx_limit() - OVERFLOW_HEADROOM;
    if ((int) tokens.size() > max_batch_size) {
        LOGe("%s: prompt too long! %d tokens, max %d", __func__, (int) tokens.size(), max_batch_size);
        return 1;
    }

    // v4.8.2: 容量预判——增量路径若 current_position + 本轮 token 会撑爆 ctx，
    // 强制整段重建（从头 decode）。绝不调用 decode_tokens_in_batches 的中途 shift，
    // 那是 KV 错位崩溃的根源。system prompt + 已确认历史文本都在 chat_msgs 里，
    // 整段重建只是多花一次 prefill，不会丢上下文。
    if (!rebuild && current_position + (llama_pos) tokens.size() >= ctx_limit() - OVERFLOW_HEADROOM) {
        LOGw("[prompt] incremental would overflow KV (pos=%d + %d >= %d) -> full rebuild",
             (int) current_position, (int) tokens.size(), ctx_limit() - OVERFLOW_HEADROOM);
        const auto history = chat_msgs;
        reset_long_term_states();
        reset_short_term_states();
        reset_repeat_guard();
        chat_msgs = history;
        if (g_sampler) { common_sampler_reset(g_sampler); }
        g_decoded_prefix.clear();
        // 按整段重新分词
        const auto full_tokens = common_tokenize(g_context, full, /*add_special=*/false, /*parse_special=*/true);
        LOGi("[prompt] full rebuild tokens=%d", (int) full_tokens.size());
        if (decode_tokens_in_batches(g_context, g_batch, full_tokens, 0, true)) {
            LOGe("%s: full rebuild decode failed!", __func__);
            return 2;
        }
        current_position = (llama_pos) full_tokens.size();
        system_prompt_position = 0;
        g_decoded_prefix = full;
        // [v6.3] 预算按剩余空间钳制（原来直接 +n_predict，位置会越过训练上下文）
        {
            const int cap = ctx_limit() - OVERFLOW_HEADROOM;
            const int room = std::max(0, cap - (int) current_position);
            const int effective_predict = std::max(64, std::min((int) n_predict, room));
            stop_generation_position = std::min((llama_pos) (current_position + effective_predict), (llama_pos) cap);
            LOGi("[gen] rebuild: n_predict=%d -> effective=%d (room=%d, ctx=%d, pos=%d, stop_pos=%d)",
                 (int) n_predict, effective_predict, room, ctx_limit(),
                 (int) current_position, (int) stop_generation_position);
        }
        return 0;
    }

    // 5) 解码：rebuild 从 0 开始，增量从当前位置接上
    const llama_pos start_pos = rebuild ? 0 : current_position;
    if (decode_tokens_in_batches(g_context, g_batch, tokens, start_pos, true)) {
        LOGe("%s: llama_decode() failed!", __func__);
        return 2;
    }
    if (rebuild) {
        current_position = 0;
        system_prompt_position = 0;   // 重建后不再有「保留前缀」的概念，整段都算对话
    }
    current_position += (int) tokens.size();
    g_decoded_prefix  = full;

    // [v6.3] 预算按剩余空间钳制：真机"第 2 步刚写一半就截断"的直接原因是
    // stop_pos 被设到训练上下文之外（n_predict 1280 无视了只剩几百的 room）。
    {
        const int cap = ctx_limit() - OVERFLOW_HEADROOM;
        const int room = std::max(0, cap - (int) current_position);
        const int effective_predict = std::max(64, std::min((int) n_predict, room));
        stop_generation_position = std::min((llama_pos) (current_position + effective_predict), (llama_pos) cap);
        LOGi("[gen] n_predict=%d -> effective=%d (room=%d, ctx=%d, pos=%d, stop_pos=%d)",
             (int) n_predict, effective_predict, room, ctx_limit(),
             (int) current_position, (int) stop_generation_position);
    }
    LOGi("[gen] decoded_tokens=%d, start_pos=%d, ctx=%d",
         (int) tokens.size(), (int) current_position, ctx_limit());
    return 0;
    JNI_CATCH_RET(4)
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_resetConversationNative(
        JNIEnv * /*env*/, jobject /*unused*/
) {
    GenLockGuard _gen_lock;   // [v4.9.5] 与生成串行化，避免 reset 时正好有 token 在 decode
    g_cancel_generation.store(true);   // 清会话即中止任何在途生成
    if (!g_context) { return 1; }
    // 清 KV + 清历史 + 位置归零 + 采样器归零：彻底断开上一轮的任何残留。
    reset_long_term_states();
    reset_short_term_states();
    reset_repeat_guard();
    g_decoded_prefix.clear();
    g_system_prompt_decoded = false;
    g_cached_system_prompt.clear();
    g_cached_sys_tokens = 0;
    if (g_sampler) { common_sampler_reset(g_sampler); }
    LOGi("[reset] conversation cleared: KV wiped, position=0, history cleared");
    return 0;
}

static bool is_valid_utf8(const char *string) {
    if (!string) { return true; }

    const auto *bytes = (const unsigned char *) string;
    int num;

    while (*bytes != 0x00) {
        if ((*bytes & 0x80) == 0x00) {
            // U+0000 to U+007F
            num = 1;
        } else if ((*bytes & 0xE0) == 0xC0) {
            // U+0080 to U+07FF
            num = 2;
        } else if ((*bytes & 0xF0) == 0xE0) {
            // U+0800 to U+FFFF
            num = 3;
        } else if ((*bytes & 0xF8) == 0xF0) {
            // U+10000 to U+10FFFF
            num = 4;
        } else {
            return false;
        }

        bytes += 1;
        for (int i = 1; i < num; ++i) {
            if ((*bytes & 0xC0) != 0x80) {
                return false;
            }
            bytes += 1;
        }
    }
    return true;
}

/** 取 logits 的贪心 argmax（投机验证用，与草稿模型的贪心候选可比）。 */
static llama_token greedy_argmax(llama_context *ctx, int idx) {
    const float *logits = llama_get_logits_ith(ctx, idx);
    const int n_vocab = llama_vocab_n_tokens(llama_model_get_vocab(g_model));
    llama_token best = 0;
    float best_p = logits[0];
    for (int i = 1; i < n_vocab; ++i) {
        if (logits[i] > best_p) { best_p = logits[i]; best = i; }
    }
    return best;
}

/**
 * [speculative] 投机解码一轮：草稿连吐 N 个候选 → 目标批量验证 → 贪心比对 → 回退。
 * 返回本轮产出的所有 token（已按序 accept 进 target sampler）。
 * 发生任何错误时清空并返回 false，调用方回退单 token 路径。
 */
static bool speculative_step(std::vector<llama_token> &out_tokens) {
    out_tokens.clear();
    const auto *vocab_tgt = llama_model_get_vocab(g_model);

    // --- 1. 草稿模型贪心连吐 SPEC_N_DRAFT 个候选 token ---
    std::vector<llama_token> drafted;
    drafted.reserve(SPEC_N_DRAFT);
    llama_pos draft_pos = g_draft_position;
    for (int i = 0; i < SPEC_N_DRAFT; ++i) {
        const llama_token t = greedy_argmax(g_context_draft, -1);
        drafted.push_back(t);
        // 让草稿模型消化这个 token，为下一步产出 logits（最后一个也要，供位置对齐）。
        common_batch_clear(g_batch_draft);
        common_batch_add(g_batch_draft, t, draft_pos, {0}, true);
        if (llama_decode(g_context_draft, g_batch_draft) != 0) {
            LOGe("[spec] draft decode failed at i=%d", i);
            return false;
        }
        ++draft_pos;
    }

    // --- 2. 目标模型批量验证这 N 个候选 ---
    common_batch_clear(g_batch);
    for (int i = 0; i < SPEC_N_DRAFT; ++i) {
        common_batch_add(g_batch, drafted[i], current_position + i, {0}, true);
    }
    if (llama_decode(g_context, g_batch) != 0) {
        LOGe("[spec] target batch decode failed");
        return false;
    }

    // --- 3. 贪心比对：target 在每个位置的 argmax 是否等于草稿候选 ---
    int n_accept = 0;
    llama_token correction = LLAMA_TOKEN_NULL;
    bool hit_eos = false;
    for (int i = 0; i < SPEC_N_DRAFT; ++i) {
        const llama_token tgt_tok = greedy_argmax(g_context, i);
        if (tgt_tok == drafted[i]) {
            ++n_accept;
            if (llama_vocab_is_eog(vocab_tgt, tgt_tok)) { hit_eos = true; break; }
        } else {
            // 第一个不匹配的位置：用 target 的贪心 token 纠正，之后丢弃。
            correction = tgt_tok;
            if (llama_vocab_is_eog(vocab_tgt, tgt_tok)) hit_eos = true;
            break;
        }
    }

    // 收集输出 token：接受的草稿 token + 纠正 token（若有）。
    for (int i = 0; i < n_accept; ++i) out_tokens.push_back(drafted[i]);
    if (correction != LLAMA_TOKEN_NULL) out_tokens.push_back(correction);
    // 极端情况：一个都没接受且 correction 也为空（version 不匹配），保底取第一个草稿。
    if (out_tokens.empty()) out_tokens.push_back(drafted[0]);

    // --- 4. KV cache 回退到接受位置 ---
    // target 多 decode 了 (N - n_accept) 个不该接受的 token，draft 多 decode 了 (N) 个。
    // 把两者 KV 都回滚到 n_accept 之前，然后只把真正输出的 token 重新 decode 一次，
    // 使两个 context 的 KV 与 current_position 严格对齐。
    const llama_pos accepted_pos = current_position + n_accept;
    llama_memory_seq_rm(llama_get_memory(g_context), 0, accepted_pos, -1);
    llama_memory_seq_rm(llama_get_memory(g_context_draft), 0, accepted_pos, -1);

    // 重新 decode 输出 token（target 与 draft 都走一遍），保证下一轮 logits 正确。
    llama_pos pos = accepted_pos;
    for (const llama_token tok : out_tokens) {
        common_batch_clear(g_batch);
        common_batch_add(g_batch, tok, pos, {0}, true);
        if (llama_decode(g_context, g_batch) != 0) return false;
        common_batch_clear(g_batch_draft);
        common_batch_add(g_batch_draft, tok, pos, {0}, true);
        if (llama_decode(g_context_draft, g_batch_draft) != 0) return false;
        ++pos;
    }

    // target sampler 同步 accept 输出 token（维持重复惩罚窗口）。
    for (const llama_token tok : out_tokens) common_sampler_accept(g_sampler, tok, true);

    current_position += (int) out_tokens.size();
    g_draft_position = current_position;
    (void) hit_eos; // EOG 由调用方按 token 逐个检测
    return true;
}

extern "C"
JNIEXPORT void JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_setGenerationTempNative(
        JNIEnv * /*env*/, jobject /*unused*/, jfloat temp) {
    // 重试时上调温度：0.2 这种低温一旦锁死在同一 token 上，靠惩罚救不回来，
    // 必须换一个采样分布重新走一遍。范围夹在 [0.1, 1.2] 之间，防止上层传疯值。
    const float t = temp < 0.1f ? 0.1f : (temp > 1.2f ? 1.2f : temp);
    // [v12.18.5] 采样器可能已被 release_runtime_models() 释放（装载/卸载后置空），
    // 旧实现只在 g_sampler 非空时重建 → 换过模型后温度设置直接失效。
    if (g_model) {
        if (g_sampler) common_sampler_free(g_sampler);
        g_sampler = new_sampler(t);
    }
    LOGi("[gen] sampler temp set to %.2f", t);
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_generateNextToken(
        JNIEnv *env,
        jobject /*unused*/
) {
    // [v4.9.4] 顶层异常隔离：C++ 异常绝不能穿出 JNI 边界，否则 std::terminate
    // 直接杀进程（表现为「第3稿生成时闪退、无 Java 日志、内存充足」）。
    JNI_TRY
    // [v4.9.5] 生成串行化：任一时刻只允许一条生成线操作 g_context/g_batch 等全局状态。
    // 用户点停止后另一条 sendUserPrompt 进来时，会在这里排队等锁，旧的 generateNextToken
    // 看到停止标志后立即返回 nullptr，不会与新 prompt 的 decode 并发踩踏 KV。
    GenLockGuard _gen_lock;
    if (g_cancel_generation.load()) {
        g_last_stop_reason = STOP_REASON_LIMIT;
        return nullptr;
    }
    // [v12.18.5] 兜底：模型/上下文/采样器任一为空（未 prepare，或刚被卸载）时
    // 直接返回，绝不让 nullptr 流进 llama_decode / common_sampler_sample ——
    // 那是必崩的段错误，而且崩在 native 里没有任何 Java 栈可看。
    if (!g_model || !g_context) {
        g_last_stop_reason = STOP_REASON_LIMIT;
        return nullptr;
    }
    if (!g_sampler) g_sampler = new_sampler(DEFAULT_SAMPLER_TEMP);
    // Infinite text generation via context shifting
    if (current_position >= ctx_limit() - OVERFLOW_HEADROOM) {
        LOGw("%s: Context full! Shifting...", __func__);
        shift_context();
    }

    // Stop if reaching the marked position
    if (current_position >= stop_generation_position) {
        LOGw("%s: STOP: hitting stop position: %d (n_predict budget exhausted -> truncated)", __func__, stop_generation_position);
        g_last_stop_reason = STOP_REASON_LIMIT;
        return nullptr;
    }

    std::vector<llama_token> tokens;

    if (g_spec_enabled) {
        // 投机路径：一次产出多个 token。
        if (!speculative_step(tokens)) {
            LOGw("[spec] speculation step failed, disabling for this session");
            g_spec_enabled = false;
            tokens.clear();
        }
    }

    if (!g_spec_enabled) {
        // 原单 token 路径：采样 → decode。
        const auto new_token_id = common_sampler_sample(g_sampler, g_context, -1);
        common_sampler_accept(g_sampler, new_token_id, true);
        common_batch_clear(g_batch);
        common_batch_add(g_batch, new_token_id, current_position, {0}, true);
        // [v4.9.5] 面包屑节流：每个 token 写 2 行，403 token 就 800+ 行，
        // 直接把 30000 字节的日志撑满、把真正的崩溃标记挤出对话框。
        // 改为每 32 token 记一次进度，失败仍必记（失败是定位关键）。
        static int _decode_crumb_n = 0;
        if ((_decode_crumb_n++ % 32) == 0) native_crumb("DECODE_TICK");
        if (llama_decode(g_context, g_batch) != 0) {
            native_crumb("DECODE_FAILED");
            LOGe("%s: llama_decode() failed for generated token", __func__);
            g_last_stop_reason = STOP_REASON_DECODE;
            return nullptr;
        }
        current_position++;
        tokens.push_back(new_token_id);
    }

    // 逐个 token 处理停止符与 UTF-8 文本转换。
    // 停止判断统一用 llama.cpp 标准 EOG（Qwen2.5 的 <|im_end|> 已由词表标记为 EOG）。
    const auto *vocab = llama_model_get_vocab(g_model);
    for (const llama_token tok : tokens) {
        // [repeat-guard] token 级：同一 token 连续 16 次（"3 3 3 3…"）直接判退化
        if (tok == g_last_tok) {
            if (++g_same_tok_count >= REPEAT_MAX_SAME_TOKEN) {
                LOGw("[repeat-guard] token %d repeated %d times -> degenerate, stop",
                     (int) tok, g_same_tok_count);
                assistant_ss << cached_token_chars;
                push_message(ROLE_ASSISTANT, assistant_ss.str());
                g_decoded_prefix += assistant_ss.str();
                g_last_stop_reason = STOP_REASON_REPEAT;
                if (!cached_token_chars.empty()) {
                    jstring r = env->NewStringUTF(cached_token_chars.c_str());
                    cached_token_chars.clear();
                    return r;
                }
                return nullptr;
            }
        } else {
            g_last_tok = tok;
            g_same_tok_count = 1;
        }

        const bool is_stop = llama_vocab_is_eog(vocab, tok)
                          || tok == llama_vocab_eos(vocab)
                          || tok == llama_vocab_eot(vocab)
                          || (g_stop_im_end >= 0 && tok == g_stop_im_end);
        if (is_stop) {
            LOGd("id: %d,\tIS STOP (eog)!\nSTOP.", tok);
            // 先把最后一段待定文本并入，再写历史——否则历史里会少掉结尾那几个字。
            assistant_ss << cached_token_chars;
            push_message(ROLE_ASSISTANT, assistant_ss.str());
            g_decoded_prefix += assistant_ss.str();
            g_last_stop_reason = STOP_REASON_EOG;
            // 停止符之前的 token 已经在下面转成文本返回；这里返回累计文本（可能为空）。
            if (!cached_token_chars.empty()) {
                jstring r = env->NewStringUTF(cached_token_chars.c_str());
                cached_token_chars.clear();
                return r;
            }
            return nullptr;
        }
        auto piece = common_token_to_piece(g_context, tok);
        cached_token_chars += piece;

        // [repeat-guard] 字符级：同一字符连续 24 次（跨 token 的 "3333…" 也能抓到）
        for (const char c : piece) {
            if (c == g_last_char) {
                if (++g_same_char_count >= REPEAT_MAX_SAME_CHAR) {
                    LOGw("[repeat-guard] char '%c' repeated %d times -> degenerate, stop",
                         c, g_same_char_count);
                    assistant_ss << cached_token_chars;
                    push_message(ROLE_ASSISTANT, assistant_ss.str());
                    g_decoded_prefix += assistant_ss.str();
                    g_last_stop_reason = STOP_REASON_REPEAT;
                    jstring r = env->NewStringUTF(cached_token_chars.c_str());
                    cached_token_chars.clear();
                    return r;
                }
            } else {
                g_last_char = c;
                g_same_char_count = 1;
            }
        }
    }

    // 只返回完整 UTF-8 前缀；不完整的多字节序列留在缓存里等下一个 token 补齐。
    if (is_valid_utf8(cached_token_chars.c_str())) {
        jstring result = env->NewStringUTF(cached_token_chars.c_str());
        assistant_ss << cached_token_chars;
        cached_token_chars.clear();
        return result;
    }
    return env->NewStringUTF("");
    JNI_CATCH_RET(nullptr)
}


extern "C"
JNIEXPORT jint JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_lastStopReasonNative(JNIEnv * /*env*/, jobject /*unused*/) {
    return g_last_stop_reason;
}

extern "C"
JNIEXPORT void JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_unload(JNIEnv * /*unused*/, jobject /*unused*/) {
    GenLockGuard _gen_lock;   // [v4.9.5] 卸载与生成串行化，防止释放时仍有 token 在 decode
    g_cancel_generation.store(true);
    // Reset long-term & short-term states
    reset_long_term_states();
    reset_short_term_states();

    // [speculative] 先释放草稿资源。
    g_spec_enabled = false;
    // [v12.18.5] 统一走 release_runtime_models()：除了释放，还会把
    // g_model / g_context / g_sampler 置空。旧实现只 free 不置空，
    // 卸载后这些指针全是悬垂的，后续任何一次访问都是 use-after-free。
    release_runtime_models();
    llama_batch_free(g_batch);
}

extern "C"
JNIEXPORT void JNICALL
Java_com_arm_aichat_internal_InferenceEngineImpl_shutdown(JNIEnv *, jobject /*unused*/) {
    llama_backend_free();
}
