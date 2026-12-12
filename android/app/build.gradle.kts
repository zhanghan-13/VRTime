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

val verifyHeadset = providers.gradleProperty("vrtimeVerify").orNull == "true"
val testSync = providers.gradleProperty("vrtimeSyncTest").orNull == "true"
require(!verifyHeadset || !testSync) { "离线验证和同步联调必须分开构建" }

android {
    namespace = "com.vrtime.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.vrtime.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 15
        versionName = "1.4.0"

        buildConfigField(
            "String",
            "GITHUB_REPO_URL",
            "\"https://github.com/zhanghan-13/VRTime\""
        )
    }

    if (verifyHeadset || testSync) {
        val testSource = if (verifyHeadset) "verify" else "syncTest"
        sourceSets.getByName("debug") {
            manifest.srcFile("src/$testSource/AndroidManifest.xml")
            kotlin.directories.add("src/$testSource/java")
        }
    }

    buildTypes {
        debug {
            if (verifyHeadset) applicationIdSuffix = ".verify"
            if (testSync) applicationIdSuffix = ".synctest"
            val debugUrl = if (testSync) "http://127.0.0.1:18965" else configuredCloudUrl ?: "http://10.0.2.2:8787"
            buildConfigField("String", "CLOUD_API_BASE_URL", "\"$debugUrl\"")
            resValue("string", "app_name", if (verifyHeadset) "VRTime 验证" else "VRTime")
        }
        release {
            val releaseUrl = configuredCloudUrl ?: "https://api.vrtime.app"
            buildConfigField("String", "CLOUD_API_BASE_URL", "\"$releaseUrl\"")
            isMinifyEnabled = false
            resValue("string", "app_name", "VRTime")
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
