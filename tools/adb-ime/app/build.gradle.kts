plugins {
    id("com.android.application")
}

android {
    namespace = "com.wangzan101.adbime"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.wangzan101.adbime"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
