plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "io.talkbridge.core"
    compileSdk = 35
    defaultConfig { minSdk = 19 }          // 워치(가장 낮은 쪽)에 맞춘다
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions { jvmTarget = "1.8" }
    lint { abortOnError = true }
}
dependencies {
    // 런타임 의존성 없음: JSON 은 플랫폼의 org.json, 암호화는 javax.crypto 를 쓴다.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
