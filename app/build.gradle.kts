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

// 语音同传内置 Key:放在本机不进版本库的 translate.properties;只有 ACS-6 打进 BuildConfig。
val translateProps = Properties().apply {
    val f = rootProject.file("translate.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val liveTranslateApiKey = translateProps.getProperty("liveTranslateApiKey", "").trim()

// 流式语音（AI 通话 / 语音输入）内置 Key:同样放本机不进版本库的 voice.properties；只有 ACS-6 使用。
val voiceProps = Properties().apply {
    val f = rootProject.file("voice.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val streamingVoiceApiKey = voiceProps.getProperty("streamingVoiceApiKey", "").trim()

// ACS-6 预置 AGNES 服务商的 Key:本机不进版本库的 agnes.properties；只有 ACS-6 使用。
val agnesProps = Properties().apply {
    val f = rootProject.file("agnes.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val agnesApiKey = agnesProps.getProperty("agnesApiKey", "").trim()

// ACS-3 管理员版自带的模型配置（AGNES Key）：放本机不进版本库的 acs3.properties。
// 只有 ACS-8 管理员版把它作为首次启动的默认模型配置写入，普通包不使用。
val acs3Props = Properties().apply {
    val f = rootProject.file("acs3.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val acs3AgnesApiKey = acs3Props.getProperty("agnesApiKey", "").trim()

// ACS-6 反重打包:当前签名证书的 SHA-256。由本机 acs6.properties 提供，换签名时同步更新。
val acs6Props = Properties().apply {
    val f = rootProject.file("acs6.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val acs6SignerSha256 = acs6Props.getProperty("expectedSignerSha256", "").trim().lowercase()

// 仅管理员构建（ACS-2/ACS-3）内嵌的 ECDSA 发码私钥；ACS-6 构建必须为空。
val licenseSigningKeyB64: String = runCatching {
    val f = rootProject.file("license-signing-private.pem")
    if (!f.exists()) "" else f.readText()
        .substringAfter("-----BEGIN PRIVATE KEY-----")
        .substringBefore("-----END PRIVATE KEY-----")
        .filterNot { it.isWhitespace() }
}.getOrDefault("")

/** 把内置 Key 转成 XOR 十六进制串,避免明文直接出现在 BuildConfig/DEX 字符串池里。 */
fun obfuscateSecret(value: String): String {
    if (value.isEmpty()) return ""
    val bytes = value.toByteArray(Charsets.UTF_8)
    val hex = "0123456789abcdef"
    val out = StringBuilder(bytes.size * 2)
    for (b in bytes) {
        val x = (b.toInt() xor 0x5A) and 0xFF
        out.append(hex[x ushr 4]).append(hex[x and 0x0F])
    }
    return out.toString()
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
        // ACS-6 独立正式签名；只影响 acs6 构建，不改变 ACS-3 等包。
        val acs6Store = acs6Props.getProperty("storeFile", "").trim()
        val acs6StoreFile = acs6Store.takeIf { it.isNotBlank() }?.let { rootProject.file(it) }
        if (acs6StoreFile != null && acs6StoreFile.exists()) {
            create("acs6Release") {
                storeFile = acs6StoreFile
                storePassword = acs6Props.getProperty("storePassword")
                keyAlias = acs6Props.getProperty("keyAlias")
                keyPassword = acs6Props.getProperty("keyPassword")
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
// 零设置 AI 接听构建：自动打开 AI 通话开关，并优先走不依赖 shell 助手的本地免提音频通路。
buildConfigField("boolean", "AUTO_CALL_SETUP", "false")
        // 整包管理员放行（跳过会员门控）。默认保持现有开发行为；ACS-6 收费测试包设为 false。
        buildConfigField("boolean", "ADMIN_BYPASS", "true")
        buildConfigField("String", "LIVE_TRANSLATE_API_KEY", "\"\"")
        buildConfigField("String", "STREAMING_VOICE_API_KEY", "\"\"")
        buildConfigField("String", "AGNES_API_KEY", "\"\"")
        buildConfigField("boolean", "HARDENED", "false")
        buildConfigField("String", "EXPECTED_SIGNER_SHA256", "\"\"")
        buildConfigField("boolean", "ADMIN_CODE_GENERATOR", "false")
        buildConfigField("String", "ADMIN_LICENSE_KEY", "\"\"")
        // 管理员全权限版（ACS-8 管理员版）打开：默认放开所有功能开关与自主执行；
        // 普通包保持 false。
        buildConfigField("boolean", "ADMIN_ALL_ACCESS", "false")
        // 普通 ACS-6/8/9/10 不展示随包删除的七个技能；ACS-3 与管理员全权限版为 false（全量技能）。
        buildConfigField("boolean", "BUILTIN_SKILLS_PRUNED", "false")
        buildConfigField("boolean", "ACS_MEMBER", "false")
        buildConfigField("boolean", "DIALER_MODE", "false")
        buildConfigField("String", "DIALER_DEVICE_FPS", "\"\"")
        buildConfigField("boolean", "AUTO_SETUP", "false")
        // ACS-8 管理员版首次启动预置 ACS-3 的全部模型配置（AGNES 主/看图/轻量/生图/生视频）。
        buildConfigField("boolean", "ACS3_MODELS_SEED", "false")
        buildConfigField("String", "ACS3_AGNES_API_KEY", "\"\"")
        // 调试桥在普通/管理员构建保持可用；ACS-6 HARDENED 构建关闭外部入口。
        manifestPlaceholders["acsHooksExported"] = "true"
        manifestPlaceholders["acsTestHooksExported"] = "true"
        manifestPlaceholders["dialerMode"] = "false"
        manifestPlaceholders["dialerInCallUi"] = "false"
        manifestPlaceholders["autoSetup"] = "false"
    }

    // 沙箱程序只有 arm64 版本(jniLibs/arm64-v8a);APK 不限 ABI,别的设备照常安装、显示「此设备不支持沙箱」。
    // 沙箱程序要从 nativeLibraryDir 直接执行,安装时必须解到磁盘
    packaging { jniLibs { useLegacyPackaging = true } }

    // 发布用的包(perf、release)按架构再出一份:除了全架构包,另出只带 arm64-v8a 原生库的小包。
    // 两个包代码、资源、版本号、签名都一样,只差 lib/ 下的其他架构;各自是完整 APK,不是一起安装的拆分包。
    // 产物:app-universal-<类型>.apk、app-arm64-v8a-<类型>.apk。拆分对所有构建类型生效,
    // 所以只在这次构建要出 perf/release 包时打开,单独构建调试包时产物仍是 app-debug.apk。
    // ACS-6/ACS-8/ACS-9/ACS-10 微信分发可用 -Pacs6Arm64 / -Pacs8Arm64 / -Pacs9Arm64 / -Pacs10Arm64 / -PacsArm64：
    // 只打 arm64-v8a，避免把 x86/32 位原生库一起塞进安装包。
    val acsArm64Only = (providers.gradleProperty("acsArm64").isPresent ||
        providers.gradleProperty("acs6Arm64").isPresent ||
        providers.gradleProperty("acs8Arm64").isPresent ||
        providers.gradleProperty("acs9Arm64").isPresent ||
        providers.gradleProperty("acs10Arm64").isPresent) &&
        gradle.startParameter.taskNames.any {
            it.contains("acs6", ignoreCase = true) || it.contains("acs8", ignoreCase = true) ||
                it.contains("acs9", ignoreCase = true) || it.contains("acs10", ignoreCase = true) ||
                it.contains("acs1", ignoreCase = true)
        }
    splits {
        abi {
            isEnable = acsArm64Only ||
                gradle.startParameter.taskNames.any { Regex("(?i)(perf|release)").containsMatchIn(it) }
            reset()
            include("arm64-v8a")
            isUniversalApk = !acsArm64Only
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
            // 管理员功能在手机内发 ACS-6 非对称激活码；私钥只在管理员包里。
            buildConfigField("boolean", "ADMIN_CODE_GENERATOR", "true")
            buildConfigField("String", "ADMIN_LICENSE_KEY", "\"${obfuscateSecret(licenseSigningKeyB64)}\"")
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
        }
        // ACS-6:收费功能验证包。包名挂 .a6，与 ACS-3 并存、数据独立；
        // 本包关闭整包管理员放行，让会员门控按普通用户生效（验证试用/月付/Pro）。
        create("acs6") {
            initWith(getByName("acs3"))
            applicationIdSuffix = ".a6"
            versionNameSuffix = "-acs6"
            resValue("string", "app_name", "ACS-6")
            buildConfigField("boolean", "ADMIN_BYPASS", "false")
            buildConfigField("boolean", "ADMIN_CODE_GENERATOR", "false")
            buildConfigField("String", "ADMIN_LICENSE_KEY", "\"\"")
            buildConfigField("boolean", "BUILTIN_SKILLS_PRUNED", "true")
            buildConfigField("String", "LIVE_TRANSLATE_API_KEY", "\"${obfuscateSecret(liveTranslateApiKey)}\"")
            buildConfigField("String", "STREAMING_VOICE_API_KEY", "\"${obfuscateSecret(streamingVoiceApiKey)}\"")
            buildConfigField("String", "AGNES_API_KEY", "\"${obfuscateSecret(agnesApiKey)}\"")
            buildConfigField("boolean", "HARDENED", "true")
            buildConfigField("String", "EXPECTED_SIGNER_SHA256", "\"$acs6SignerSha256\"")
            manifestPlaceholders["acsHooksExported"] = "false"
            manifestPlaceholders["acsTestHooksExported"] = "false"
            // 有独立正式 keystore 时优先使用；没有时保留原回退，便于其他机器构建。
            signingConfig = signingConfigs.findByName("acs6Release")
                ?: signingConfigs.findByName("release")
                ?: signingConfigs.getByName("debug")
            // ACS-6 才开启 R8 混淆与资源压缩；其他包保持原样，避免影响正在使用的 ACS-3。
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            matchingFallbacks += "acs3"
        }
        // ACS-8: 与 ACS-6 同能力、同签名，去除指定的内置技能并带预置提醒；
        // 包名 .a8，可与 ACS-6 并存，数据独立。
create("acs8") {
initWith(getByName("acs6"))
applicationIdSuffix = ".a8"
versionNameSuffix = "-acs8"
resValue("string", "app_name", "ACS-8")
buildConfigField("boolean", "AUTO_CALL_SETUP", "true")
matchingFallbacks += "acs6"
}
        // ACS-8管理员版：继承 ACS-8 的自动接听、签名、R8 与内置 Key，
        // 同时写入 ACS-3 的管理员特权（整包管理员放行、App 内发码私钥）、
        // 关闭加固限制、开放全部导出入口与全部功能开关，并内置 ACS-3 的全部技能。
        // 包名 .a8admin，可与 ACS-8 并存，数据独立。仅作管理员自用，不可分发给普通用户。
        create("acs8admin") {
            initWith(getByName("acs8"))
            applicationIdSuffix = ".a8admin"
            versionNameSuffix = "-acs8admin"
            resValue("string", "app_name", "ACS-8管理员版")
            buildConfigField("boolean", "ADMIN_BYPASS", "true")
            buildConfigField("boolean", "ADMIN_CODE_GENERATOR", "true")
            buildConfigField("String", "ADMIN_LICENSE_KEY", "\"${obfuscateSecret(licenseSigningKeyB64)}\"")
            buildConfigField("boolean", "HARDENED", "false")
            buildConfigField("String", "EXPECTED_SIGNER_SHA256", "\"\"")
            buildConfigField("boolean", "ADMIN_ALL_ACCESS", "true")
            buildConfigField("boolean", "BUILTIN_SKILLS_PRUNED", "false")
            buildConfigField("boolean", "ACS3_MODELS_SEED", "true")
            buildConfigField("String", "ACS3_AGNES_API_KEY", "\"${obfuscateSecret(acs3AgnesApiKey.ifEmpty { agnesApiKey })}\"")
            manifestPlaceholders["acsHooksExported"] = "true"
            manifestPlaceholders["acsTestHooksExported"] = "true"
            // R8 8.7.3 会把 TaskRun.execute 这个大型协程状态机优化成 ART 校验不通过的字节码，
            // 点发送后 TaskService 启动任务时抛 VerifyError 闪退（2026-12-18 真机确认）。
            // 管理员自用版关闭混淆/资源压缩来规避，功能与其它配置不变。
            isMinifyEnabled = false
            isShrinkResources = false
            matchingFallbacks += "acs8"
        }
        // ACS-9: 面向 HarmonyOS 4.x/兼容版（Android 12 内核）的华为适配包；
        // 包名 .a9、应用名 ACS-9，继承 ACS-8 的签名/R8/会员和内置 Key。
        create("acs9") {
            initWith(getByName("acs8"))
            applicationIdSuffix = ".a9"
            versionNameSuffix = "-acs9"
            resValue("string", "app_name", "ACS-9")
            matchingFallbacks += "acs8"
        }
        // ACS-10: ACS-9 的下一版；仍是鸿蒙 4.x/兼容版 APK（不是纯血 NEXT 的 HAP）。
        create("acs10") {
            initWith(getByName("acs9"))
            applicationIdSuffix = ".a10"
            versionNameSuffix = "-acs10"
            resValue("string", "app_name", "ACS")
            // ACS 会员版：15 天全功能试用，月会员用固定内置模型，年会员自定义模型。
            buildConfigField("boolean", "ACS_MEMBER", "true")
            buildConfigField("boolean", "BUILTIN_SKILLS_PRUNED", "false")
            // ACS-10 不包含微信 AI 接听/代接功能。
            buildConfigField("boolean", "WECHAT_CALL", "false")
            // 不再执行 ACS-8 的零设置强制关闭逻辑，允许用户启用 AI 自动接听。
            buildConfigField("boolean", "AUTO_CALL_SETUP", "false")
            // 内置固定模型配置（月会员/试用使用）。
            buildConfigField("boolean", "ACS3_MODELS_SEED", "true")
            buildConfigField("String", "ACS3_AGNES_API_KEY", "\"${obfuscateSecret(acs3AgnesApiKey.ifEmpty { agnesApiKey })}\"")
            matchingFallbacks += "acs9"
        }
        // 独立默认拨号器模式：仅在 -PdialerDevices=指纹1,指纹2 明确指定设备时启用。
        create("acs10dialer") {
            initWith(getByName("acs10"))
            applicationIdSuffix = ".a10dialer"
            versionNameSuffix = "-acs10dialer"
            resValue("string", "app_name", "ACS 电话模式")
            buildConfigField("boolean", "DIALER_MODE", "true")
            buildConfigField(
                "String",
                "DIALER_DEVICE_FPS",
                "\"${(providers.gradleProperty("dialerDevices").orNull ?: "").trim()}\"",
            )
            manifestPlaceholders["dialerMode"] = "true"
            manifestPlaceholders["dialerInCallUi"] = "true"
            matchingFallbacks += "acs10"
        }
        // ACS-10 管理员版：与 ACS-1 共用 USB/Root/无线调试自动连接能力，
        // 但保持普通（非默认拨号器）模式，避免改变系统电话应用。
        create("acs10admin") {
            initWith(getByName("acs10"))
            applicationIdSuffix = ".a10admin"
            versionNameSuffix = "-acs10admin"
            resValue("string", "app_name", "ACS-10管理员版")
            buildConfigField("boolean", "ADMIN_BYPASS", "true")
            buildConfigField("boolean", "ADMIN_CODE_GENERATOR", "true")
            buildConfigField("boolean", "HARDENED", "false")
            buildConfigField("String", "EXPECTED_SIGNER_SHA256", "\"\"")
            buildConfigField("boolean", "ADMIN_ALL_ACCESS", "true")
            buildConfigField("boolean", "BUILTIN_SKILLS_PRUNED", "false")
            buildConfigField("boolean", "ACS3_MODELS_SEED", "true")
            manifestPlaceholders["acsHooksExported"] = "true"
            manifestPlaceholders["acsTestHooksExported"] = "true"
            isMinifyEnabled = false
            isShrinkResources = false
            matchingFallbacks += "acs10"
        }
        // ACS-1 默认拨号器验证版：测试构建，允许任意设备验证直连拨号器模式；
        // 正式 acs10dialer 仍必须通过 -PdialerDevices 指定设备指纹。
        create("acs1dialer") {
            initWith(getByName("acs10"))
            applicationIdSuffix = ".a1dialer"
            versionNameSuffix = "-acs1dialer"
            resValue("string", "app_name", "ACS-1")
            buildConfigField("boolean", "DIALER_MODE", "true")
            buildConfigField("String", "DIALER_DEVICE_FPS", "\"*\"")
            buildConfigField("boolean", "AUTO_SETUP", "true")
            // ACS-1 验证版同样启用反调试/防重打包/防克隆与 R8 混淆。
            buildConfigField("boolean", "HARDENED", "true")
            buildConfigField("String", "EXPECTED_SIGNER_SHA256", "\"$acs6SignerSha256\"")
            buildConfigField("String", "STREAMING_VOICE_API_KEY", "\"${obfuscateSecret(streamingVoiceApiKey)}\"")
            signingConfig = signingConfigs.findByName("acs6Release")
                ?: signingConfigs.findByName("release")
                ?: signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            manifestPlaceholders["acsHooksExported"] = "false"
            manifestPlaceholders["acsTestHooksExported"] = "false"
            manifestPlaceholders["dialerMode"] = "true"
            manifestPlaceholders["dialerInCallUi"] = "true"
            manifestPlaceholders["autoSetup"] = "true"
            matchingFallbacks += "acs10"
        }
        // 仅用于 run-as 真机验证；与 acs10 同包名、同签名，可直接覆盖安装并保留数据。
        create("acs10debug") {
            initWith(getByName("acs10"))
            isDebuggable = true
        }
        // 本地预览:acs2 的全部能力,但用本机调试签名、包名再挂 .a2dev,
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
