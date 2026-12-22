plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "io.talkbridge.watch"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.talkbridge.watch"
        minSdk = 19        // Android 4.4 부터. 구형 MTK 펌웨어 워치 포함
        targetSdk = 28     // 9.0. 커스텀 펌웨어에서 백그라운드 연결/팝업 제약이 가장 적고, Android 14+ 에도 ADB 설치 가능
        versionCode = property("bridge.versionCode").toString().toInt()
        versionName = property("bridge.versionName").toString()
        // 지금은 네이티브 라이브러리(.so)가 없어 모든 CPU 에서 설치된다.
        // 나중에 .so 가 든 라이브러리를 넣어도 워치용 ARM 두 종류만 포함되도록 못 박아 둔다.
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }
    // CI(release.yml)가 Secrets 에서 복원한 고정 키. 없으면 디버그 키로 빌드만 확인한다(Release 에는 올리지 않음).
    val releaseKeystore = System.getenv("ANDROID_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
    if (releaseKeystore != null) signingConfigs.create("release") {
        storeFile = file(releaseKeystore)
        storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
        keyAlias = System.getenv("ANDROID_KEY_ALIAS")
        keyPassword = System.getenv("ANDROID_KEY_PASSWORD")?.takeIf { it.isNotEmpty() } ?: storePassword
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName(if (releaseKeystore != null) "release" else "debug")
        }
    }
    signingConfigs.configureEach {
        enableV1Signing = true      // Android 6 이하는 v1 서명이 필요하다
        enableV2Signing = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions { jvmTarget = "1.8" }
    lint { disable += "ExpiredTargetSdkVersion" }   // Play 스토어에 올리지 않는다
    testOptions { unitTests.isIncludeAndroidResources = true }
}
dependencies {
    implementation(project(":core"))    // AndroidX, Compose 의존성 없음
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
