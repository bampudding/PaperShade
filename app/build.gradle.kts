plugins {
    id("com.android.application")
}

android {
    namespace = "com.heart.papershade"
    compileSdk = 36

    // 일부 Linux 환경에서는 XDG_CONFIG_HOME에 의해 디버그 서명 키 위치가 달라진다.
    // 최초 기기 설치에 사용한 ~/.android 키가 있으면 재설치 시 서명이 바뀌지 않게 고정한다.
    signingConfigs.getByName("debug").apply {
        val originalKey = file("${System.getProperty("user.home")}/.android/debug.keystore")
        if (originalKey.isFile) storeFile = originalKey
    }

    defaultConfig {
        applicationId = "com.heart.papershade"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // 개인 설치용으로 디버그 키 서명. 배포할 때는 별도 서명 설정으로 바꾼다.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
