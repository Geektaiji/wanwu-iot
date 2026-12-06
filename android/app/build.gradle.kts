import java.util.Properties

plugins {
    id("com.android.application")
}

// 签名口令不进仓库：优先读 local.properties，其次读环境变量
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val storePass = localProps.getProperty("xingji.storePassword")
        ?: System.getenv("XINGJI_STORE_PASSWORD") ?: ""
val keyPass = localProps.getProperty("xingji.keyPassword")
        ?: System.getenv("XINGJI_KEY_PASSWORD") ?: ""

android {
    namespace = "com.geektaiji.c3hub"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.geektaiji.c3hub"
        minSdk = 24
        targetSdk = 35
        versionCode = 10
        versionName = "1.6.3"
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        create("fixed") {
            storeFile = file(localProps.getProperty("xingji.storeFile")
                    ?: System.getenv("XINGJI_KEYSTORE") ?: "release.jks")
            storePassword = storePass
            keyAlias = "xingji"
            keyPassword = keyPass
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("fixed")
        }
        debug {
            signingConfig = signingConfigs.getByName("fixed")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
