cmake_minimum_required(VERSION 3.22.1)

project("ai-chat" VERSION 1.0.0 LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED true)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED true)

set(CMAKE_C_FLAGS   "${CMAKE_C_FLAGS}"   CACHE STRING "" FORCE)
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS}" CACHE STRING "" FORCE)

# --------------------------------------------------------------------------
# [gpu11] 强制 Release 级优化：Gradle 的 assembleDebug 会传 CMAKE_BUILD_TYPE=Debug，
# Android toolchain 不补 -O，clang 默认 -O0 会让量化 kernel 慢 10~40 倍。
# add_compile_options 必须放在 add_subdirectory 之前才对 llama.cpp 子目录生效。
# --------------------------------------------------------------------------
add_compile_options(-O3 -DNDEBUG)

# --------------------------------------------------------------------------
# [cpu-opt] ARMv8.2 + dotprod + fp16：默认的 armv8-a 不带点积指令，
# Q4_0/Q8_0 的量化矩阵乘只能走标量路径，解码慢 20%~40%。
# dotprod 自 Cortex-A75/A76（2018）起全线支持，fp16 同代覆盖。
# 不加 i8mm：那需要 ARMv8.6（2020 年后旗舰），会 SIGILL。
# --------------------------------------------------------------------------
if(ANDROID_ABI STREQUAL "arm64-v8a")
    add_compile_options(-march=armv8.2-a+dotprod+fp16+fp16fml)
endif()

# --------------------------------------------------------------------------
# [gpu11] OpenCL 后端开关（默认开，可用 -DOPERIT_ENABLE_OPENCL=OFF 关闭回退纯 CPU）
# 依赖：NDK sysroot 内的 CL 头文件 + libOpenCL.so（gradle 里已显式指定路径）
# --------------------------------------------------------------------------
option(OPERIT_ENABLE_OPENCL "Build ggml OpenCL backend (Adreno)" ON)

if(OPERIT_ENABLE_OPENCL)
    set(GGML_OPENCL                    ON  CACHE BOOL "" FORCE)
    set(GGML_OPENCL_USE_ADRENO_KERNELS ON  CACHE BOOL "" FORCE)
    set(GGML_OPENCL_EMBED_KERNELS      ON  CACHE BOOL "" FORCE)
    set(GGML_OPENCL_TARGET_VERSION     "300" CACHE STRING "" FORCE)
    set(GGML_BACKEND_DL                ON  CACHE BOOL "" FORCE)
else()
    set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
endif()
# --------------------------------------------------------------------------
# [vulkan] Vulkan 后端：libvulkan.so 是 NDK 公共库，不受 public.libraries 白名单
# 限制（OpenCL 在部分 ROM 上被 SELinux 拦死），Adreno 驱动完整支持。
# glslc 用 NDK 自带的 shader-tools，包一层脚本补 libc++.so 搜索路径。
# --------------------------------------------------------------------------
option(OPERIT_ENABLE_VULKAN "Build ggml Vulkan backend" OFF)
if(OPERIT_ENABLE_VULKAN)
    set(GGML_VULKAN ON CACHE BOOL "" FORCE)
    set(Vulkan_GLSLC_EXECUTABLE "/tmp/vksdk/bin/glslc" CACHE FILEPATH "" FORCE)
    set(Vulkan_INCLUDE_DIR "/tmp/vksdk/include" CACHE PATH "" FORCE)
    set(Vulkan_LIBRARY "${CMAKE_SYSROOT}/usr/lib/aarch64-linux-android/${ANDROID_PLATFORM_LEVEL}/libvulkan.so" CACHE FILEPATH "" FORCE)
    list(APPEND CMAKE_PREFIX_PATH "/tmp/spirv-cmake")
    set(SPIRV-Headers_DIR "/tmp/spirv-cmake/lib/cmake/SPIRV-Headers" CACHE PATH "" FORCE)
else()
    set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
endif()
set(GGML_LLAMAFILE  OFF CACHE BOOL "" FORCE)
set(GGML_CPU_REPACK ON  CACHE BOOL "" FORCE)

# --------------------------------------------------------------------------
# AI Chat library
# --------------------------------------------------------------------------

if(DEFINED ANDROID_ABI)
    message(STATUS "Detected Android ABI: ${ANDROID_ABI}")
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(GGML_SYSTEM_ARCH "ARM")
        set(GGML_CPU_KLEIDIAI OFF)   # 需联网拉 ARM 源码，离线构建关闭
        set(GGML_OPENMP ON)
    elseif(ANDROID_ABI STREQUAL "x86_64")
        set(GGML_SYSTEM_ARCH "x86")
        set(GGML_CPU_KLEIDIAI OFF)
        set(GGML_OPENMP OFF)
    else()
        message(FATAL_ERROR "Unsupported ABI: ${ANDROID_ABI}")
    endif()
endif()

set(LLAMA_SRC ${CMAKE_CURRENT_LIST_DIR}/../../../../llama.cpp)
add_subdirectory(${LLAMA_SRC} build-llama)

add_library(${CMAKE_PROJECT_NAME} SHARED
        ai_chat.cpp)

target_compile_definitions(${CMAKE_PROJECT_NAME} PRIVATE
        GGML_SYSTEM_ARCH=${GGML_SYSTEM_ARCH}
        GGML_CPU_KLEIDIAI=$<BOOL:${GGML_CPU_KLEIDIAI}>
        GGML_OPENMP=$<BOOL:${GGML_OPENMP}>
)

target_include_directories(${CMAKE_PROJECT_NAME} PRIVATE
        ${LLAMA_SRC}
        ${LLAMA_SRC}/common
        ${LLAMA_SRC}/include
        ${LLAMA_SRC}/ggml/include
        ${LLAMA_SRC}/ggml/src)

target_link_libraries(${CMAKE_PROJECT_NAME}
        llama
        llama-common
        android
        log)

# --------------------------------------------------------------------------
# [gpu11] OpenCL 后端存在性校验 + JNI 构建标记（运行时日志可自证 GPU 是否编进）
# --------------------------------------------------------------------------
if(TARGET ggml-opencl)
    add_dependencies(${CMAKE_PROJECT_NAME} ggml-opencl)
    target_compile_definitions(${CMAKE_PROJECT_NAME} PRIVATE OPERIT_HAS_OPENCL=1)
    message(STATUS "[gpu11] OpenCL backend ENABLED (ggml-opencl target present)")
elseif(OPERIT_ENABLE_OPENCL)
    message(FATAL_ERROR "[gpu11] OpenCL requested but ggml-opencl target NOT built. "
                        "Check OpenCL_INCLUDE_DIR / OpenCL_LIBRARY in NDK sysroot.")
else()
    message(STATUS "[gpu11] CPU-only build (OPERIT_ENABLE_OPENCL=OFF)")
endif()
