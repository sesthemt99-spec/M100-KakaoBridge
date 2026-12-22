plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "io.talkbridge.phone"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.talkbridge.phone"
        minSdk = 26
        targetSdk = 35
        versionCode = property("bridge.versionCode").toString().toInt()
        versionName = property("bridge.versionName").toString()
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
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions { jvmTarget = "1.8" }
    testOptions { unitTests.isIncludeAndroidResources = true }
}
dependencies {
    implementation(project(":core"))
    implementation("androidx.core:core:1.13.1")     // NotificationCompat.MessagingStyle 파싱용
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
