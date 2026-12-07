import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    jvmToolchain(25)

    android {
        namespace = "app.catdisk.shared"
        compileSdk = 36
        minSdk = 30
        withHostTest {}
        compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
    }

    jvm("desktop")

    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains.compose.foundation:foundation:1.10.3")
            implementation("org.jetbrains.compose.material3:material3:1.9.0")
            implementation("org.jetbrains.compose.components:components-resources:1.10.3")
            implementation("androidx.sqlite:sqlite-bundled:2.7.1")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
        }

        commonTest.dependencies {
            implementation(kotlin("test"))
        }

        androidMain {
            kotlin.srcDir("src/jvmShared/kotlin")
            dependencies {
                implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1")
                implementation("androidx.exifinterface:exifinterface:1.4.1")
            }
        }

        val desktopMain by getting {
            kotlin.srcDir("src/jvmShared/kotlin")
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
                implementation("com.google.ai.edge.litertlm:litertlm-jvm:0.20.1")
                implementation("com.drewnoakes:metadata-extractor:2.19.0")
                implementation("com.twelvemonkeys.imageio:imageio-webp:3.13.1")
            }
        }
    }
}

compose.desktop {
    application {
        mainClass = "app.catdisk.DesktopMainKt"
        jvmArgs += "--enable-native-access=ALL-UNNAMED"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi)
            packageName = "Cat Disk"
            packageVersion = "1.0.0"
            modules("java.desktop", "java.logging", "java.management", "java.naming", "jdk.crypto.ec",
                "jdk.unsupported")
            macOS {
                bundleID = "app.catdisk"
            }
            windows {
                menuGroup = "Cat Disk"
                upgradeUuid = "d844e14e-8126-40cf-9f35-0fa5bd330f4f"
            }
        }
    }
}
