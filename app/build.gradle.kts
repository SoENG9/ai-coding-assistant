plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.jetbrains.kotlin.android)
    alias(libs.plugins.jetbrains.kotlin.compose)
}

android {
    namespace = "com.minillama"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.minillama.aichat"

        minSdk = 33
        targetSdk = 34

        versionCode = 255
        versionName = "15.0.35"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildFeatures {
        compose = true
    }

    // [v12.17.7] Lint 基线：已清理 52 项未用资源；剩余风格类警告（UseKtx/SdCardPath 等）记入基线，
    // 之后 Lint 只报新增问题，可作 CI 门禁
    lint {
        baseline = file("lint-baseline.xml")
    }

    buildTypes {
        debug {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android.txt"),
                "proguard-rules.pro"
            )
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.bundles.androidx)
    implementation(libs.material)

    // Compose
    implementation(platform(libs.compose.bom))
    implementation(libs.bundles.compose)
    debugImplementation(libs.compose.ui.tooling)

    implementation(project(":lib"))

    // [v11.9] 端侧一键出包：apksig 纯 Java 签名库（无 native 依赖，Android 可直接运行）
    implementation(files("libs/apksig-8.5.2.jar"))

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
