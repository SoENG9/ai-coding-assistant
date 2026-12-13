package com.minillama

/**
 * [v14.5.0] Termux 侧脚本生成（纯字符串，便于单测）。
 *
 * 两段脚本都按「Termux 官方 RUN_COMMAND」协议由 App 传入执行：
 *  - setup_termux.sh：换清华源 → 装 JDK17/gradle/wget/unzip → 下载 cmdline-tools
 *    → 接受 license → 装 platform 34 + build-tools 34 → 写 ANDROID_HOME/PATH 到 .bashrc
 *  - build_apk.sh  ：cd 到 App 的 ProjectBuild 目录 → gradle assembleDebug → 日志落地
 */
object TermuxScripts {

    /**
     * [v15.0.10] 供 UI「一键复制」的裸命令：在 Termux 里执行会弹出存储授权框。
     *
     * 真机坑：~/storage 已存在时 termux-setup-storage 会先问 "Do you want to continue? [y/n]"，
     * 用户没来得及输入 y 就显示 Aborting configuration（截图实测）。用 `echo y |` 自动应答，
     * 第一次执行（~/storage 不存在）时不会有该提示，管道输入被忽略，同样安全。
     */
    const val SETUP_STORAGE_COMMAND = "echo y | termux-setup-storage"

    /**
     * [v15.0.9] 全新 / 重置 Termux 的手动补救命令（全部是纯 shell 命令，供 UI 一键复制）。
     *
     * 背景：Termux 重装或清数据后，allow-external-apps 配置丢失，RUN_COMMAND 会被静默忽略，
     * App 里所有「自动配置 / 自动初始化 / 一键编译」按钮都下发失败，只剩面板超时。
     * 而"自动配置"本身也走 RUN_COMMAND，全新 Termux 上同样无效——形成鸡生蛋。
     * 唯一出路是在 Termux 里手动敲一次。这里把用户在 Termux 里需要敲的全部命令集中成
     * 可复制块，并在编译失败时由面板显式提示，避免再靠聊天里发命令。
     */
    /** ① 打开外部调用开关并立即生效（一行搞定，幂等；整段复制粘贴回车） */
    const val ALLOW_EXTERNAL_COMMAND =
        "echo 'allow-external-apps = true' >> ~/.termux/termux.properties && termux-reload-settings"

    /** ② 验证 allow-external-apps 是否真的写进去了 */
    const val VERIFY_EXTERNAL_COMMAND =
        "grep 'allow-external-apps' ~/.termux/termux.properties"

    /** ③ 检查 JDK / Gradle / Android SDK 是否还在（全新 Termux 会报 not found） */
    const val CHECK_ENV_COMMAND =
        "command -v java && command -v gradle && ls -d ~/android-sdk/platforms/android-34"

    /** ④ 公共目录中转目录是否可写（编译日志与 APK 都走这里） */
    const val CHECK_PUBLIC_DIR_COMMAND =
        "mkdir -p /sdcard/Download/MiniLlamaBuild && ls -ld /sdcard/Download/MiniLlamaBuild"

    /**
     * [v15.0.6] 锁定的 Gradle 版本。AGP 8.1.4 + Kotlin 1.9.22 不兼容 Gradle 9.x
     * （报错 DependencyHandler.module 被移除），必须固定在 8.x。
     */
    const val GRADLE_VERSION = "8.6"

    /**
     * [v15.0.6] 存储授权脚本：让 Termux 以【前台会话】执行 termux-setup-storage，
     * 弹出「允许 Termux 访问文件」授权框——这是公共目录编译通道的必要前置。
     *
     * 注意与 v15.0.1 的区别：那时把 termux-setup-storage 塞进 setup() 的【后台】长脚本，
     * 无 TTY 时权限弹窗会挂起整段脚本，故移除；现在单独以 background=false 前台执行，
     * 弹窗正常显示、用户点允许即可，不会再挂起编译脚本。
     */
    fun setupStorage(): String = """
        #!/data/data/com.termux/files/usr/bin/bash
        export PATH=${'$'}PREFIX/bin:${'$'}PATH
        echo "==== 正在请求 Termux 存储权限 ===="
        echo "请在随后弹出的授权框点【允许】（Android 11+ 需开启「允许管理所有文件」）"
        $SETUP_STORAGE_COMMAND
        echo "==== 授权请求已发出，请回到 App 点「检测并继续」 ===="
    """.trimIndent() + "\n"

    /**
     * 换源 + 装编译链（完整含 Android SDK）。$ 全部用 ${'$'} 转义，避免 Kotlin 字符串插值。
     *
     * [v15.0.1] 关键修复：
     *  - 去掉会卡住的 termux-setup-storage（RUN_COMMAND 无 TTY 时权限弹窗会挂起整段脚本）；
     *    存储授权改由向导的探测命令验证——写探测文件成功即说明存储权限已开。
     *  - 环境变量本脚本内立即 export，不依赖 .bashrc 是否 source。
     *  - 就绪标志仍写 termux_env_ready（完整跑完才写），但它不再是解锁的唯一依据，
     *    App 端已改为 Intent 探测 + 暴力跳过双保险。
     */
    fun setup(appPackage: String): String = """
        #!/data/data/com.termux/files/usr/bin/bash
        echo "==== 步骤1/5：换清华源 ===="
        echo "deb https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main stable main" > ${'$'}PREFIX/etc/apt/sources.list
        pkg update -y && pkg upgrade -y
        echo "==== 步骤2/5：安装 JDK17 / gradle / wget / unzip / aapt2 ===="
        # [v15.0.11] aapt2 必须装 Termux 的 arm64 版本：AGP 从 Maven 下载的 aapt2 是 x86_64 ELF，
        # 在 arm64 手机上无法执行（报 syntax error: unexpected '('），编译必失败。
        pkg install openjdk-17 gradle wget unzip aapt2 -y
        echo "==== 步骤3/5：下载 Android cmdline-tools ===="
        cd ${'$'}HOME
        wget --timeout=30 --tries=3 https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip -O cmdline-tools.zip
        mkdir -p ${'$'}HOME/android-sdk/cmdline-tools
        unzip -o cmdline-tools.zip -d ${'$'}HOME/android-sdk/cmdline-tools
        rm -rf ${'$'}HOME/android-sdk/cmdline-tools/latest
        mv ${'$'}HOME/android-sdk/cmdline-tools/cmdline-tools ${'$'}HOME/android-sdk/cmdline-tools/latest
        echo "==== 步骤4/5：接受 licenses 并安装 platform 34 + build-tools 34 ===="
        export ANDROID_HOME=${'$'}HOME/android-sdk
        export PATH=${'$'}PATH:${'$'}ANDROID_HOME/cmdline-tools/latest/bin
        yes | ${'$'}ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager --licenses
        ${'$'}ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager "platforms;android-34" "build-tools;34.0.0"
        echo "==== 步骤5/5：写入环境变量与就绪标志 ===="
        grep -q 'ANDROID_HOME' ${'$'}HOME/.bashrc 2>/dev/null || echo 'export ANDROID_HOME=${'$'}HOME/android-sdk' >> ${'$'}HOME/.bashrc
        grep -q 'cmdline-tools/latest/bin' ${'$'}HOME/.bashrc 2>/dev/null || echo 'export PATH=${'$'}PATH:${'$'}ANDROID_HOME/cmdline-tools/latest/bin' >> ${'$'}HOME/.bashrc
        # [v15.0.11] 关键：让 AGP 用 Termux arm64 aapt2，不用 Maven 的 x86_64 版（arm64 手机必失败）
        mkdir -p ${'$'}HOME/.gradle
        grep -q '^android.aapt2FromMavenOverride=' ${'$'}HOME/.gradle/gradle.properties 2>/dev/null || echo "android.aapt2FromMavenOverride=${'$'}PREFIX/bin/aapt2" >> ${'$'}HOME/.gradle/gradle.properties
        STATUS_DIR="/sdcard/Android/data/$appPackage/files"
        OK=1
        command -v gradle >/dev/null 2>&1 || OK=0
        command -v java >/dev/null 2>&1 || OK=0
        [ -x "${'$'}ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ] || OK=0
        [ -d "${'$'}ANDROID_HOME/platforms/android-34" ] || OK=0
        mkdir -p "${'$'}STATUS_DIR" 2>/dev/null || OK=0
        if [ "${'$'}OK" = "1" ]; then
          echo "SETUP_DONE" > "${'$'}STATUS_DIR/termux_env_ready"
          echo "==== 环境全部就绪 SETUP_DONE ===="
        else
          echo "SETUP_INCOMPLETE" > "${'$'}STATUS_DIR/termux_env_ready"
          echo "==== 部分组件安装失败 SETUP_INCOMPLETE，请重跑 ===="
        fi
    """.trimIndent() + "\n"

    /**
     * [v15.0.5] 后台编译脚本——基于公共目录中转，彻底绕开 Android/data 隔离。
     *
     * 真机根因：App 工程写在 /sdcard/Android/data/<pkg>/files，Android 11+ 下 Termux 无权读取，
     * 连脚本文件都打不开 → 脚本从未执行 → 无日志 → 超时。v15.0.3 的「复制到 home」方案失效正因如此。
     *
     * 新方案：
     *   - App 先把工程打包成 project.zip 写到公共目录 /sdcard/Download/MiniLlamaBuild（双方可访问），
     *     并预建空的 build_log.txt / app-debug.apk 占位；脚本本身内联执行（见 buildApkInline），
     *     Termux 完全不需要读 App 私有目录。
     *   - 脚本：解压 project.zip 到 Termux home → 编译 → 把日志与 APK 覆盖写回公共目录。
     *   - App 读回自己创建的 Uri 即拿到最新产物。
     */
    fun buildApk(appPackage: String): String = """
        #!/data/data/com.termux/files/usr/bin/bash
        PUB="${PublicDownload.FS_DIR}"
        WORK="${'$'}HOME/MiniLlamaBuild"
        echo "==== [1/4] 解压工程 ${'$'}PUB/project.zip 到 ${'$'}WORK ===="
        rm -rf "${'$'}WORK"
        mkdir -p "${'$'}WORK"
        unzip -o "${'$'}PUB/project.zip" -d "${'$'}WORK" > "${'$'}PUB/build_log.txt" 2>&1
        if [ ! -f "${'$'}WORK/app/build.gradle.kts" ] && [ ! -f "${'$'}WORK/app/build.gradle" ]; then
          echo "解压工程失败：请确认公共目录 ${'$'}PUB/project.zip 存在且可读" >> "${'$'}PUB/build_log.txt"
          echo "BUILD_EXIT=99" >> "${'$'}PUB/build_log.txt"
          exit 1
        fi
        cd "${'$'}WORK" || exit 1
        rm -f "${'$'}WORK/app/build/outputs/apk/debug/app-debug.apk" 2>/dev/null
        # [v15.0.8] manifest 预处理：去 BOM / CR，并把前 3 行 + 首 96 字节打进日志，
        # 之后再报 "Error parsing AndroidManifest.xml" 就能直接从日志看出是哪个字节坏了。
        MF="${'$'}WORK/app/src/main/AndroidManifest.xml"
        if [ -f "${'$'}MF" ]; then
          sed -i '1s/^\xef\xbb\xbf//' "${'$'}MF" 2>/dev/null
          sed -i 's/\r$//' "${'$'}MF" 2>/dev/null
          echo "==== manifest 诊断（前 3 行）====" >> "${'$'}PUB/build_log.txt"
          head -3 "${'$'}MF" >> "${'$'}PUB/build_log.txt" 2>&1
          head -c 96 "${'$'}MF" | od -c >> "${'$'}PUB/build_log.txt" 2>&1
        fi
        export ANDROID_HOME=${'$'}HOME/android-sdk
        export PATH=${'$'}PATH:${'$'}ANDROID_HOME/cmdline-tools/latest/bin:${'$'}ANDROID_HOME/platform-tools
        # [v15.0.11] AAPT2 架构自愈——本轮真根因：
        # AGP 从 Maven 下载的 aapt2 是 x86_64 ELF，arm64 手机执行时把 ELF 当脚本解析，
        # 报 "syntax error: unexpected '('" → processDebugResources FAILED。
        # 解法：强制 AGP 用 Termux 自带 arm64 aapt2（PREFIX 环境变量下的 bin/aapt2）。
        # 写在 ~/.gradle/gradle.properties（全局），同时覆盖 Kotlin 工程与 WebView 工程两条通道。
        # 每次编译都做幂等检查：用户环境是旧的、没重跑初始化时也能自动补齐。
        AAPT2="${'$'}PREFIX/bin/aapt2"
        if [ ! -x "${'$'}AAPT2" ]; then
          echo "==== [1b/4] 未发现 arm64 aapt2，自动安装（仅一次）====" >> "${'$'}PUB/build_log.txt"
          pkg install -y aapt2 >> "${'$'}PUB/build_log.txt" 2>&1
        fi
        if [ -x "${'$'}AAPT2" ]; then
          mkdir -p "${'$'}HOME/.gradle"
          grep -q '^android.aapt2FromMavenOverride=' "${'$'}HOME/.gradle/gradle.properties" 2>/dev/null || echo "android.aapt2FromMavenOverride=${'$'}AAPT2" >> "${'$'}HOME/.gradle/gradle.properties"
          echo "==== aapt2 已就绪：${'$'}AAPT2 ====" >> "${'$'}PUB/build_log.txt"
          "${'$'}AAPT2" version >> "${'$'}PUB/build_log.txt" 2>&1 || true
        else
          echo "==== 警告：arm64 aapt2 不可用，编译可能因 x86_64 aapt2 失败；请在 Termux 执行 pkg install -y aapt2 ====" >> "${'$'}PUB/build_log.txt"
        fi
        echo "==== [2/4] gradle assembleDebug ====" >> "${'$'}PUB/build_log.txt"
        bash ./gradlew assembleDebug >> "${'$'}PUB/build_log.txt" 2>&1
        EXIT=${'$'}?
        # [v15.0.8] 自愈：若唯一失败点是 manifest 解析，用最简纯 ASCII manifest 重写后再编一次，
        # 保证用户这一次就能拿到 APK（而不是再等一版）。
        if [ "${'$'}EXIT" -ne 0 ] && grep -q "Error parsing.*AndroidManifest" "${'$'}PUB/build_log.txt" 2>/dev/null; then
          echo "==== [2b/4] manifest 解析失败，自动重写最简 manifest 后重试 ====" >> "${'$'}PUB/build_log.txt"
          MAIN="${'$'}(grep -rhoE 'class[[:space:]]+[A-Za-z0-9_]+[[:space:]]*:[[:space:]]*(androidx\.appcompat\.app\.)?(AppCompat|Component)?Activity' "${'$'}WORK/app/src/main/java" 2>/dev/null | head -1 | sed -E 's/.*class[[:space:]]+([A-Za-z0-9_]+).*/\1/')"
          [ -z "${'$'}MAIN" ] && MAIN=MainActivity
          {
            echo '<?xml version="1.0" encoding="utf-8"?>'
            echo '<manifest xmlns:android="http://schemas.android.com/apk/res/android">'
            echo '    <application android:allowBackup="true" android:label="@string/app_name" android:theme="@style/AppTheme">'
            echo "        <activity android:name=\".${'$'}MAIN\" android:exported=\"true\">"
            echo '            <intent-filter>'
            echo '                <action android:name="android.intent.action.MAIN" />'
            echo '                <category android:name="android.intent.category.LAUNCHER" />'
            echo '            </intent-filter>'
            echo '        </activity>'
            echo '    </application>'
            echo '</manifest>'
          } > "${'$'}MF"
          echo "---- 重写后的 manifest（main=${'$'}MAIN）----" >> "${'$'}PUB/build_log.txt"
          cat "${'$'}MF" >> "${'$'}PUB/build_log.txt" 2>&1
          bash ./gradlew assembleDebug >> "${'$'}PUB/build_log.txt" 2>&1
          EXIT=${'$'}?
        fi
        # [v15.0.28] Gradle 缓存/增量产物损坏自愈：
        # 真机日志链 = outputFiles.bin 写入失败(Could not add entry ... to cache)
        #            + mergeDebugResources 的 values.xml (No such file or directory)
        #            + aapt2 "No package ID 7f found"。
        # 这类错误是编译环境问题，改代码自救无效；且损坏发生在「本次构建写缓存过程中」，
        # 重建工程目录(rm -rf ${'$'}WORK)也没用。正解：停守护进程 → 清项目缓存与 daemon 状态
        # → 用 --no-daemon 全新进程 + --refresh-dependencies 强制重解析依赖，原地重编一次。
        if [ "${'$'}EXIT" -ne 0 ] && grep -qE "outputFiles[.]bin|CorruptedCacheException|Corrupted DataBlock|Could not add entry.*to cache|values[.]xml \(No such file or directory\)|No package ID 7f found" "${'$'}PUB/build_log.txt" 2>/dev/null; then
          echo "==== [2c/4] 检测到 Gradle 缓存/增量产物损坏，自动清理并重试一次 ====" >> "${'$'}PUB/build_log.txt"
          bash ./gradlew --stop >> "${'$'}PUB/build_log.txt" 2>&1 || true
          rm -rf "${'$'}WORK/.gradle" "${'$'}WORK/app/build" "${'$'}WORK/build" 2>/dev/null || true
          rm -rf "${'$'}HOME/.gradle/daemon" 2>/dev/null || true
          bash ./gradlew --no-daemon --refresh-dependencies assembleDebug >> "${'$'}PUB/build_log.txt" 2>&1
          EXIT=${'$'}?
          # 修复后仍失败：写标记，让 App 识别为环境问题、走专门指引，不再触发「AI 改代码」自愈闭环
          if [ "${'$'}EXIT" -ne 0 ]; then
            echo "CACHE_REPAIR_FAILED=1" >> "${'$'}PUB/build_log.txt"
          fi
        fi
        echo "BUILD_EXIT=${'$'}EXIT" >> "${'$'}PUB/build_log.txt"
        echo "==== [3/4] 回传日志与 APK 到公共目录 ====" >> "${'$'}PUB/build_log.txt"
        APK="${'$'}WORK/app/build/outputs/apk/debug/app-debug.apk"
        if [ -f "${'$'}APK" ]; then
          # [v15.0.29] 先写到一个全新文件名（不用 App 预建的占位 Uri），
          # 再原子 mv 覆盖——避免 MediaStore 仍缓存 0 字节占位、openInputStream 读回空。
          cp "${'$'}APK" "${'$'}PUB/app-debug.new.apk" 2>/dev/null
          mv -f "${'$'}PUB/app-debug.new.apk" "${'$'}PUB/app-debug.apk" 2>/dev/null
          # 主动通知 Android 媒体库刷新该文件的元数据(_size)，App 侧只查元数据即可判定 APK 就位，
          # 不再读回 60MB 大文件（那条链路正是「编译成功却回传失败」的根因）。
          APK_BYTES=${'$'}(stat -c %s "${'$'}PUB/app-debug.apk" 2>/dev/null || wc -c < "${'$'}PUB/app-debug.apk" 2>/dev/null)
          am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://${'$'}PUB/app-debug.apk" >/dev/null 2>&1 || true
          echo "==== APK 已回传 ${'$'}{APK_BYTES:-?} 字节，已发媒体扫描广播 ====" >> "${'$'}PUB/build_log.txt"
        fi
        echo "==== [4/4] 完成 BUILD_EXIT=${'$'}EXIT ====" >> "${'$'}PUB/build_log.txt"
    """.trimIndent() + "\n"

    /**
     * [v15.0.5] 内联执行版：把编译脚本作为 `bash -c '<脚本>'` 的参数直接传给 Termux，
     * 这样 Termux 完全不需要读取 App 私有目录里的 build_apk.sh 文件（那正是打不开的文件之一）。
     * 脚本内容由 buildApk() 生成，仅去掉 shebang 首行（作为 -c 参数不需要）。
     */
    fun buildApkInline(appPackage: String): String =
        buildApk(appPackage).lineSequence()
            .filterNot { it.startsWith("#!") }
            .joinToString("\n")


    /**
     * [v15.0.3] 自动配置脚本：通过 RUN_COMMAND 让 Termux 自己完成 allow-external-apps
     * 配置 + 存储授权 + 重载设置，用户不用再手动敲任何命令。
     * 幂等：grep 检测后按需追加，不重复写。
     */
    fun autoConfig(): String = """
        #!/data/data/com.termux/files/usr/bin/bash
        echo "==== 自动配置 Termux 外部调用权限 ===="
        grep -q '^allow-external-apps[[:space:]]*=[[:space:]]*true' ${'$'}HOME/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps = true' >> ${'$'}HOME/.termux/termux.properties
        echo "allow-external-apps 已配置"
        termux-reload-settings 2>/dev/null
        echo "==== 完成；如需存储权限请在 Termux 弹出的授权框点允许 ===="
    """.trimIndent() + "\n"

    /**
     * 没有内置 gradle wrapper jar，用一个转发脚本冒充 ./gradlew。
     *
     * [v15.0.6] 关键修复：不再直接 exec 系统 gradle（Termux 的 pkg 装的是 Gradle 9.x，
     * 与 AGP 8.1.4 / Kotlin 1.9.22 不兼容，报 DependencyHandler.module 被移除）。
     * 改为锁定 Gradle ${GRADLE_VERSION}：首次自动下载到 ${'$'}HOME/gradle-${GRADLE_VERSION} 并缓存，
     * 之后直接复用；下载失败才回退系统 gradle。
     * 镜像优先清华/腾讯，回退 services.gradle.org。
     */
    fun gradlewShim(): String = """
        #!/data/data/com.termux/files/usr/bin/bash
        # 由「AI 编程助手」生成：锁定 Gradle ${GRADLE_VERSION}（AGP 8.1.4 兼容 8.x，不兼容 9.x）
        # 关键：必须先记住工程目录，下载 Gradle 会 cd 到 HOME，若忘了切回来，
        # gradle 会在 ${'$'}HOME 找 settings.gradle 而报 "does not contain a Gradle build"。
        ORIG_PWD="${'$'}PWD"
        GVER=${GRADLE_VERSION}
        GDIR="${'$'}HOME/gradle-${'$'}GVER"
        if [ ! -x "${'$'}GDIR/bin/gradle" ]; then
          echo "==== 首次下载 Gradle ${'$'}GVER（约 130MB，仅一次）===="
          cd "${'$'}HOME" || exit 1
          ZIP="gradle-${'$'}GVER-bin.zip"
          rm -f "${'$'}ZIP"
          wget -q --timeout=30 --tries=3 "https://mirrors.cloud.tencent.com/gradle/${'$'}ZIP" -O "${'$'}ZIP" \
            || wget -q --timeout=30 --tries=3 "https://mirrors.tuna.tsinghua.edu.cn/gradle/${'$'}ZIP" -O "${'$'}ZIP" \
            || wget -q --timeout=30 --tries=3 "https://services.gradle.org/distributions/${'$'}ZIP" -O "${'$'}ZIP"
          if [ -s "${'$'}ZIP" ]; then
            unzip -o -q "${'$'}ZIP" -d "${'$'}HOME" && rm -f "${'$'}ZIP"
          fi
        fi
        # 无论是否下载，都切回调用时的工程目录，保证 gradle 在正确目录执行
        cd "${'$'}ORIG_PWD" 2>/dev/null || true
        if [ -x "${'$'}GDIR/bin/gradle" ]; then
          exec "${'$'}GDIR/bin/gradle" "${'$'}@"
        fi
        echo "==== 固定版本 Gradle 不可用，回退系统 gradle ===="
        exec gradle "${'$'}@"
    """.trimIndent() + "\n"
}
