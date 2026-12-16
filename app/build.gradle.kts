plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.mangi.vivoime"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "io.github.mangi.vivoime"
        minSdk = 31
        targetSdk = 36
        versionCode = 107
        versionName = "0.107.0"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // 签名信息从 local.properties / 环境变量读取，仓库里不放 keystore 与密码
    val ksPath = (project.findProperty("RELEASE_STORE_FILE") as String?)
        ?: System.getenv("RELEASE_STORE_FILE") ?: "keystore.jks"
    val ksPass = (project.findProperty("RELEASE_STORE_PASSWORD") as String?)
        ?: System.getenv("RELEASE_STORE_PASSWORD") ?: ""
    val ksAlias = (project.findProperty("RELEASE_KEY_ALIAS") as String?)
        ?: System.getenv("RELEASE_KEY_ALIAS") ?: "gw"
    val ksKeyPass = (project.findProperty("RELEASE_KEY_PASSWORD") as String?)
        ?: System.getenv("RELEASE_KEY_PASSWORD") ?: ksPass
    signingConfigs {
        create("release") {
            storeFile = rootProject.file(ksPath)
            storePassword = ksPass
            keyAlias = ksAlias
            keyPassword = ksKeyPass
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (ksPass.isNotEmpty()) signingConfigs.getByName("release") else null
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            isMinifyEnabled = false
            signingConfig = if (ksPass.isNotEmpty()) signingConfigs.getByName("release") else null
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    packaging {
        resources {
            excludes += "META-INF/*.version"
        }
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("io.github.itoseo:coui:17.0.0")
    implementation("io.github.itoseo:coui-material3:17.0.0")
    implementation("io.github.itoseo:coui-icons:17.0.0")
}
