plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.jetbrains.kotlin.android)
}

android {
    namespace = "com.arm.aichat"
    compileSdk = 36

    // gpu11: 用与 Operit gpu11 相同的 NDK 27（其 sysroot 含交叉编译的 libOpenCL.so 311K）
    ndkVersion = "27.0.12077973"

    defaultConfig {
        minSdk = 33

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")

        ndk {
             // 仅保留真实手机主流架构，减小 APK 体积与编译时间
             abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                arguments += "-DCMAKE_BUILD_TYPE=Release"
                arguments += "-DCMAKE_MESSAGE_LOG_LEVEL=DEBUG"
                arguments += "-DCMAKE_VERBOSE_MAKEFILE=ON"

                arguments += "-DBUILD_SHARED_LIBS=ON"
                arguments += "-DLLAMA_BUILD_APP=OFF"
                arguments += "-DLLAMA_BUILD_COMMON=ON"
                arguments += "-DLLAMA_OPENSSL=OFF"

                arguments += "-DGGML_NATIVE=OFF"
                arguments += "-DGGML_BACKEND_DL=ON"
                arguments += "-DGGML_CPU_ALL_VARIANTS=OFF"
                arguments += "-DGGML_LLAMAFILE=OFF"

                // gpu11: 启用 OpenCL 后端（Adreno kernels），CPU 后端保留作 fallback
                arguments += "-DOPERIT_ENABLE_OPENCL=ON"
                arguments += "-DGGML_OPENCL=ON"
                arguments += "-DGGML_OPENCL_USE_ADRENO_KERNELS=ON"
                arguments += "-DGGML_OPENCL_EMBED_KERNELS=ON"
                arguments += "-DGGML_OPENCL_TARGET_VERSION=300"
                // OpenCL 依赖来自 NDK sysroot（Khronos headers + ICD loader）。
                // 路径按当前平台与 SDK 位置自动推导，避免写死本机路径；
                // 特殊情况可在 gradle.properties 覆盖：
                //   opencl.includeDir=...   opencl.library=...
                val openclHost = System.getProperty("os.name").lowercase().let { os ->
                    when {
                        os.contains("windows") -> "windows-x86_64"
                        os.contains("mac") || os.contains("darwin") ->
                            if (System.getProperty("os.arch").contains("aarch64")) "darwin-arm64" else "darwin-x86_64"
                        else -> "linux-x86_64"
                    }
                }
                // SDK 路径：环境变量优先，其次 local.properties，最后 AGP 的 sdkDirectory
                val sdkPath = System.getenv("ANDROID_HOME")
                    ?: System.getenv("ANDROID_SDK_ROOT")
                    ?: run {
                        val lp = rootProject.file("local.properties")
                        if (lp.exists()) lp.readLines().firstOrNull { it.trim().startsWith("sdk.dir=") }
                            ?.substringAfter("sdk.dir=")?.trim()?.replace("\\", "/")
                        else null
                    }
                    ?: android.sdkDirectory.absolutePath
                val ndkSysroot = "$sdkPath/ndk/$ndkVersion/toolchains/llvm/prebuilt/$openclHost/sysroot"
                val openclInclude = providers.gradleProperty("opencl.includeDir").orElse("$ndkSysroot/usr/include").get()
                val openclLib = providers.gradleProperty("opencl.library")
                    .orElse("$ndkSysroot/usr/lib/aarch64-linux-android/libOpenCL.so").get()
                arguments += "-DOpenCL_INCLUDE_DIR=$openclInclude"
                arguments += "-DOpenCL_LIBRARY=$openclLib"
            }
        }
        aarMetadata {
            minCompileSdk = 35
        }
    }
    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        jvmToolchain(17)

        compileOptions {
            targetCompatibility = JavaVersion.VERSION_17
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    publishing {
        singleVariant("release") {
            withJavadocJar()
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.datastore.preferences)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
}
