plugins {
    kotlin("multiplatform") version "2.5.0"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
    id("org.jetbrains.compose") version "1.13.0"
}

kotlin {
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "VRTimeKit"
            isStatic = true
            binaryOption("bundleId", "com.vrtime.mobile.kit")
        }
    }
    sourceSets {
        commonMain {
            kotlin.srcDir("../src/commonMain/kotlin")
            dependencies {
                implementation("org.jetbrains.compose.ui:ui:1.13.0")
                implementation("org.jetbrains.compose.foundation:foundation:1.13.0")
                implementation("org.jetbrains.compose.material3:material3:1.13.0")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
            }
        }
        iosMain.dependencies {
            // Native bitmap interop lives in ui-skiko, separate from ui-graphics.
            implementation("org.jetbrains.compose.ui:ui-skiko:1.13.0")
        }
    }
}
