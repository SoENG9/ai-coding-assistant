#include "ggml-backend-dl.h"

#ifdef _WIN32

dl_handle * dl_load_library(const fs::path & path) {
    // suppress error dialogs for missing DLLs
    DWORD old_mode = SetErrorMode(SEM_FAILCRITICALERRORS);
    SetErrorMode(old_mode | SEM_FAILCRITICALERRORS);

    HMODULE handle = LoadLibraryW(path.wstring().c_str());

    SetErrorMode(old_mode);

    return handle;
}

void * dl_get_sym(dl_handle * handle, const char * name) {
    DWORD old_mode = SetErrorMode(SEM_FAILCRITICALERRORS);
    SetErrorMode(old_mode | SEM_FAILCRITICALERRORS);

    void * p = (void *) GetProcAddress(handle, name);

    SetErrorMode(old_mode);

    return p;
}

const char * dl_error() {
    return "";
}

#else

dl_handle * dl_load_library(const fs::path & path) {
#if defined(__ANDROID__)
    // [PATCH 0022 / gpu4] Android 上禁止 dlopen 绝对路径（W^X / linker namespace）：
    // 从 API 24 起，应用进程 dlopen 一个「绝对路径且不在应用 nativeLibraryDir
    // 命名空间内」的 .so 会直接失败（EPERM / "is not accessible for the
    // namespace"），即便文件可读。而 APK 内的 lib/arm64-v8a/*.so 在运行时由
    // linker 以 nativeLibraryDir 为搜索根暴露。
    //
    // 因此这里只取文件名（basename）交给 dlopen，让它走 SOINFO 查找：
    //   - 库已在进程内（被 libLlamaWrapper 或其他 .so 依赖）→ 复用同 one
    //   - 未加载 → linker 在 nativeLibraryDir 中按名查找，成功加载
    // 两条路径都不涉及绝对路径 dlopen，规避 EPERM。
    const std::string full = path.string();
    const size_t slash = full.find_last_of('/');
    const std::string base = (slash == std::string::npos) ? full : full.substr(slash + 1);
    dl_handle * handle = dlopen(base.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (handle == nullptr) {
        // 回退：某些 ROM 的 linker namespace 仍允许绝对路径，再试一次。
        handle = dlopen(full.c_str(), RTLD_NOW | RTLD_LOCAL);
    }
    return handle;
#else
    dl_handle * handle = dlopen(path.string().c_str(), RTLD_NOW | RTLD_LOCAL);
    return handle;
#endif
}

void * dl_get_sym(dl_handle * handle, const char * name) {
    return dlsym(handle, name);
}

const char * dl_error() {
    const char *rslt = dlerror();
    return rslt != nullptr ? rslt : "";
}

#endif
