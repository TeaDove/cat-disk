import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val releaseKeystore = providers.environmentVariable("CAT_DISK_KEYSTORE")
val releaseStorePassword = providers.environmentVariable("CAT_DISK_STORE_PASSWORD")
val releaseKeyAlias = providers.environmentVariable("CAT_DISK_KEY_ALIAS")
val releaseKeyPassword = providers.environmentVariable("CAT_DISK_KEY_PASSWORD")

android {
    namespace = "app.catdisk"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.catdisk"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        ndk.abiFilters += providers.gradleProperty("catDiskEmulatorAbi").orElse("arm64-v8a").get()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        if (releaseKeystore.isPresent) {
            create("release") {
                storeFile = file(releaseKeystore.get())
                storePassword = releaseStorePassword.get()
                keyAlias = releaseKeyAlias.get()
                keyPassword = releaseKeyPassword.get()
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
        }
    }
}

kotlin {
    compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
}

dependencies {
    implementation(project(":app"))
    implementation("androidx.activity:activity-compose:1.11.0")
}
