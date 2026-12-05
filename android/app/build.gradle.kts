plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// 打包发布到正式环境时，可在 gradle.properties 或命令行传入 -PvrtimeCloudUrl=https://your-domain.com
val configuredCloudUrl = (project.findProperty("vrtimeCloudUrl") as String?)
    ?.trim()
    ?.trimEnd('/')
    ?.takeIf { it.isNotEmpty() }

android {
    namespace = "com.vrtime.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.vrtime.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "1.1.0"

        buildConfigField(
            "String",
            "GITHUB_REPO_URL",
            "\"https://github.com/zhanghan-13/vr-time\""
        )
    }

    buildTypes {
        debug {
            val debugUrl = configuredCloudUrl ?: "http://10.0.2.2:8787"
            buildConfigField("String", "CLOUD_API_BASE_URL", "\"$debugUrl\"")
            resValue("string", "app_name", "VR Time")
        }
        release {
            val releaseUrl = configuredCloudUrl ?: "https://api.vrtime.app"
            buildConfigField("String", "CLOUD_API_BASE_URL", "\"$releaseUrl\"")
            isMinifyEnabled = false
            resValue("string", "app_name", "VR Time")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        resValues = true
        buildConfig = true
    }
}

ksp {
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.sqlite)

    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
}
