import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
}

// Local release credentials are deliberately outside the tracked build configuration. A public
// checkout can still build an unsigned release, while scripts/build-release.sh refuses to publish
// unless this local-only configuration is complete and the resulting APK verifies as signed.
val localReleasePropertiesFile = rootProject.file("local-release/release.properties")
val localReleaseKeystoreFile = rootProject.file("local-release/release.jks")
val localReleaseProperties = Properties().apply {
    if (localReleasePropertiesFile.isFile) {
        FileInputStream(localReleasePropertiesFile).use(::load)
    }
}
val localReleaseSigningConfigured = localReleaseKeystoreFile.isFile &&
    listOf("RELEASE_STORE_PASSWORD", "RELEASE_KEY_ALIAS", "RELEASE_KEY_PASSWORD")
        .all { !localReleaseProperties.getProperty(it).isNullOrBlank() }

android {
    namespace = "com.leapsea.aibrowser"
    compileSdk = 37

    defaultConfig {
        // 对外安装身份；Kotlin 源码 namespace 保持不变，避免无必要的包迁移。
        applicationId = "com.leapsea.aibrowser"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        // The platform's deprecated android.test test cases are no longer exposed by API 36.
        // AndroidJUnitRunner is only the JUnit discovery bridge; UI interaction remains platform
        // Instrumentation/ActivityMonitor with no Espresso or Compose test dependency.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    androidResources {
        localeFilters += listOf("zh", "en")
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = false
        }
    }

    // 应用内可运行时切换语言，AAB 必须同时交付全部内置语言资源。
    bundle {
        language {
            enableSplit = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    if (localReleaseSigningConfigured) {
        signingConfigs {
            create("localRelease") {
                storeFile = localReleaseKeystoreFile
                storePassword = localReleaseProperties.getProperty("RELEASE_STORE_PASSWORD")
                keyAlias = localReleaseProperties.getProperty("RELEASE_KEY_ALIAS")
                keyPassword = localReleaseProperties.getProperty("RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (localReleaseSigningConfigured) {
                signingConfig = signingConfigs.getByName("localRelease")
            }
        }
    }

    installation {
        installOptions.addAll(listOf("--user", "0"))
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.0")
    // ComponentActivity 与 ViewModel 为各功能页提供统一的 MVVM 生命周期边界。
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-livedata-ktx:2.11.0")
    implementation("androidx.webkit:webkit:1.17.0")
    // 浏览页下拉刷新使用官方刷新容器；网页手势判定由 BackgroundPlayableWebView 经嵌套滚动转交。
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    // 二维码与常见条码在设备上直接解码，不依赖在线识别服务或动态模型下载。
    implementation("com.google.zxing:core:3.5.4")
    // 扫码主识别器：随 APK 打包的条码模型，离线识别侧拍、倾斜、透视变形与局部破损的二维码；
    // 只在独立的 :scan 进程初始化，ZXing 保留为 ML Kit 不可用时的兜底。
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    // 翻译模型仍由用户显式下载；语言识别器随 APK 交付，首次识别不依赖额外网络请求。
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:language-id:17.0.6")
    // 普通 WorkManager 任务承载可延迟的公开 HTTPS 下载，不声明前台 dataSync 服务。
    implementation("androidx.work:work-runtime:2.11.2")
    // OkHttp 的可注入 DNS 与禁用自动重定向能力用于阻断私网和重定向绕过。
    implementation("com.squareup.okhttp3:okhttp:5.5.0")
    // 内置播放器：直链 mp4 / HLS 由 ExoPlayer 播放；MediaSessionService 提供熄屏、后台播放与通知栏控制，
    // 网页视频的后台播放也复用同一媒体会话。
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("androidx.media3:media3-session:1.8.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    // Android's org.json is a stub in local JVM tests; production continues to use the platform API.
    testImplementation("org.json:json:20260814")
}
