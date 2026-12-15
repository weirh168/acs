import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// 关于页上的构建编号:当前提交的短哈希;没有 git(如从源码包编译)时写 dev
val gitHash: String = runCatching {
    providers.exec { commandLine("git", "rev-parse", "--short=7", "HEAD") }.standardOutput.asText.get().trim()
}.getOrNull()?.takeIf { it.isNotEmpty() } ?: "dev"

// 发布签名:keystore.properties 在同目录(不进版本库),没有它时 release 包仍是未签名,行为与上游一致。
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.wangzan101.mika"
    compileSdk = 36

    // JVM 单测里 android.util.Log 之类没有真实实现:默认给返回值,别让它们抛
    // "Method w in android.util.Log not mocked"。只有真正依赖安卓框架的用例才需要 Robolectric。
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    defaultConfig {
        // 并存安装用:与官方 com.wangzan101.mika 分开,签名不同也能装在同一台手机上。
        // namespace 保持不变,所以 R / BuildConfig / 无障碍服务类名都不受影响。
        applicationId = "com.wangzan101.mika.mod"
        resValue("string", "app_name", "ACS")
        minSdk = 29
        // 2026-12 起升到 36(Android 16)。compileSdk 已是 36;行为变化见
        // _acs-audit-findings.md「Android 版本适配」与 ci.yml 的 android-compat 矩阵。
        targetSdk = 36
        versionCode = 271
        versionName = "3.26"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GIT_HASH", "\"$gitHash\"")
        // 关于页版本号后的 Beta 标记;出正式版时改成 false
        buildConfigField("boolean", "BETA", "true")
        buildConfigField("boolean", "ADB_LOGS", "false")
        // 微信代接只在新开的 ACS-2 里启用,ACS-1 保持原样
        buildConfigField("boolean", "WECHAT_CALL", "false")
    }

    // 沙箱程序只有 arm64 版本(jniLibs/arm64-v8a);APK 不限 ABI,别的设备照常安装、显示「此设备不支持沙箱」。
    // 沙箱程序要从 nativeLibraryDir 直接执行,安装时必须解到磁盘
    packaging { jniLibs { useLegacyPackaging = true } }

    // 发布用的包(perf、release)按架构再出一份:除了全架构包,另出只带 arm64-v8a 原生库的小包。
    // 两个包代码、资源、版本号、签名都一样,只差 lib/ 下的其他架构;各自是完整 APK,不是一起安装的拆分包。
    // 产物:app-universal-<类型>.apk、app-arm64-v8a-<类型>.apk。拆分对所有构建类型生效,
    // 所以只在这次构建要出 perf/release 包时打开,单独构建调试包时产物仍是 app-debug.apk。
    splits {
        abi {
            isEnable = gradle.startParameter.taskNames.any { Regex("(?i)(perf|release)").containsMatchIn(it) }
            reset()
            include("arm64-v8a")
            isUniversalApk = true
        }
    }
    // 自带的运行环境(assets/runtime/rootfs.tar.xz,tools/sandbox/build-runtime.py 生成)已是 xz,不再压一遍
    androidResources { noCompress += "xz" }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // 评测任务集(仓库根目录 eval/tasks)打进测试包的 assets,真机评测跑器从那里读题
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("eval/tasks"))

    buildTypes {
        getByName("debug") {
            // 固定签名:调试包与发布包用同一把 acs-release.jks,换机器/清缓存也不会变
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
        getByName("release") {
            signingConfig = signingConfigs.findByName("release")
            // 正式包不再挂 Beta 标记(调试包仍是 beta)
            buildConfigField("boolean", "BETA", "false")
            buildConfigField("boolean", "ADB_LOGS", "false")
            isMinifyEnabled = false
        }
        // 真机验收时并排安装,保留发行版和用户数据;默认构建标识不变。
        if (providers.gradleProperty("devInstall").isPresent) getByName("debug") {
            applicationIdSuffix = ".dev"
            resValue("string", "app_name", "ACS Dev")
        }
        // 发布候选的验收包:和 release 完全同源同签名,只是包名加 .rel,能和调试包并排装在一台手机上,
        // 用来在不丢调试数据的前提下确认真实发布包能装、能启动。
        create("releaseCheck") {
            initWith(getByName("release"))
            applicationIdSuffix = ".rel"
            versionNameSuffix = "-rel"
            signingConfig = signingConfigs.findByName("release")
            matchingFallbacks += "release"
        }
        // 1.50 起的试验包:包名再加一层 .a1、名字叫 ACS-1,和现有 .rel(以及 .mod)并存安装,
        // 升级试验版本不会碰到手机上正在用的 ACS。数据和加密都独立,首次要重新配置。
        create("lab") {
            initWith(getByName("releaseCheck"))
            applicationIdSuffix = ".a1"
            versionNameSuffix = "-lab"
            resValue("string", "app_name", "ACS-1")
            matchingFallbacks += "releaseCheck"
        }
        // ACS-2:单独一条线,用来实验微信 VoIP 代接(.a2 包,和 .a1 并存安装,数据独立)
        create("acs2") {
            initWith(getByName("releaseCheck"))
            applicationIdSuffix = ".a2"
            versionNameSuffix = "-acs2"
            resValue("string", "app_name", "ACS-2")
            buildConfigField("boolean", "WECHAT_CALL", "true")
            matchingFallbacks += "releaseCheck"
        }
        // ACS-3:和 acs2 同能力(微信代接),包名挂 .a3,作为第三份可并存的正式应用。
        // 有发布签名就用发布签名;在没有 keystore 的机器上退回调试钥匙,保证能装能用。
        create("acs3") {
            initWith(getByName("acs2"))
            applicationIdSuffix = ".a3"
            versionNameSuffix = "-acs3"
            resValue("string", "app_name", "ACS-3")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            matchingFallbacks += "acs2"
        }        // 本地预览:acs2 的全部能力,但用本机调试签名、包名再挂 .a2dev,
        // 用来在有发布签名之前先看界面(不改动已装的 ACS-2)。./gradlew :app:assembleAcs2dev
        create("acs2dev") {
            initWith(getByName("acs2"))
            applicationIdSuffix = ".a2dev"
            versionNameSuffix = "-preview"
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = true
            resValue("string", "app_name", "ACS-2 预览")
            matchingFallbacks += "acs2"
        }// 看流畅度用的包:和发布版一样不可调试(调试包不做预先编译,界面慢好几倍,手感不作数),
        // 用本机调试签名,能直接覆盖调试包、保留数据;可被性能工具采样。./gradlew :app:assemblePerf
        create("perf") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isProfileable = true
            matchingFallbacks += "release"
        }
        // 本地日志检查包：并排安装，允许 adb run-as，首次启动即记录详细 Trace。
        create("logs") {
            initWith(getByName("perf"))
            applicationIdSuffix = ".logs"
            versionNameSuffix = "-logs"
            isDebuggable = true
            isProfileable = false
            resValue("string", "app_name", "ACS Logs")
            buildConfigField("boolean", "ADB_LOGS", "true")
            matchingFallbacks += "release"
        }
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }
}

kotlin {
    jvmToolchain(21)
    // 同 core：构建跑在 JDK 21 上，产物目标保持 17，与 compileOptions 一致。
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.protobuf.lite)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.webkit)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.xz)
    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)
    implementation(libs.commonmark.ext.gfm.strikethrough)
    // 两种识别模型都随 APK 安装；首次使用不依赖 Play 服务下载。
    implementation(libs.mlkit.text.recognition)
    implementation(libs.mlkit.text.recognition.chinese)
    // 微信绑定二维码只在本机编码，不调用在线图片服务。
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    // 沙箱路径契约(core 的 testFixtures):AndroidSandbox 在 JVM 与真机上都跑同一套
    testImplementation(testFixtures(project(":core")))
    androidTestImplementation(testFixtures(project(":core")))

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.junit)
}

// LicensesTest 读仓库的 licenses/THIRD_PARTY_NOTICES.md:让它参与测试的增量判断
tasks.withType<Test>().configureEach {
    inputs.file(rootProject.file("licenses/THIRD_PARTY_NOTICES.md")).withPropertyName("thirdPartyNotices")
}
