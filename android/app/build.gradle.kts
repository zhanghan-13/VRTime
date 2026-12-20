plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// 本机调试或自建服务可用 -PvrtimeCloudUrl=... 覆盖默认地址。
val configuredCloudUrl = (project.findProperty("vrtimeCloudUrl") as String?)
    ?.trim()
    ?.trimEnd('/')
    ?.takeIf { it.isNotEmpty() }
    ?: "https://vrtime.bugdesigner.cn"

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
        versionCode = 20
        versionName = "1.5.4"

        buildConfigField("String", "CLOUD_API_BASE_URL", "\"$configuredCloudUrl\"")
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
            if (testSync) {
                applicationIdSuffix = ".synctest"
                buildConfigField("String", "CLOUD_API_BASE_URL", "\"http://127.0.0.1:18965\"")
            }
            resValue("string", "app_name", if (verifyHeadset) "VRTime 验证" else "VRTime")
        }
        release {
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
