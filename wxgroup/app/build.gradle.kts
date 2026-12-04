plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.lx.wxgroup"
    compileSdk = 35
    // 显式指定本地已装的 build-tools。AGP 8.7.3 默认要 34.0.0，
    // 本机只有 35.0.0/35.0.1/36.0.0，不写这行会报 "Failed to find Build Tools revision 34.0.0"
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.lx.wxgroup"
        minSdk = 26
        // 刻意压低 targetSdk：模块 APK 不是普通应用，跟到最新 target 只会引来
        // 一堆与自己无关的行为变更（包可见性、后台启动限制等）
        targetSdk = 33
        // 正式版 1.0.0（R102：调试设施全清，功能冻结）。历史 0.x 均为开发版。
        // versionCode 与 versionName 对齐取 10000（1.0.0）：模块不上架，仅便于 adb install -r 覆盖区分版本。
        versionCode = 10000
        versionName = "1.0.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        // DexKit 自带 so，必须走 legacy packaging，否则 Android 6+ 上不解压，运行时崩溃
        jniLibs.useLegacyPackaging = true
        resources.excludes.add("/META-INF/*")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // 模块 APK 走 LSPosed 加载、不上架应用市场，无需独立签名密钥。
            // 复用 debug 签名保证 `adb install -r` 能直接覆盖开发版；
            // 如需独立密钥，在此换成 signingConfigs.create("release") 并配 keystore。
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    // 单测进程默认只有 512MB 堆。测试类变多后 worker 会以
    // 「non-zero exit value 1」整体崩掉（不是断言失败，看不出是哪个测试）。
    // ⚠️ AGP 的 unit test 任务是 AndroidUnitTest，**不是** org.gradle.api.tasks.Test，
    //   写 `tasks.withType<Test>` 完全不生效（踩过），必须走 unitTests.all。
    testOptions {
        unitTests.all {
            it.maxHeapSize = "1g"
        }
    }
}

dependencies {
    // 框架在运行时提供实现类，绝不能用 implementation 打进 APK
    compileOnly("de.robv.android.xposed:api:82")

    // M0 暂不调用，M1 接入 DexKit 时直接开写，不用再改依赖
    implementation("org.luckypray:dexkit:2.2.0")
    implementation("com.google.code.gson:gson:2.11.0")

    // 纯 JVM 单测：只覆盖不依赖 Android 的逻辑（备份 JSON 编解码）。
    // 版本兼容这种「写错了要等换机才发现」的逻辑，必须能在没连手机时验证。
    testImplementation("junit:junit:4.13.2")
}
