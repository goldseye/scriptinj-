plugins {
    id("com.android.application") version "8.6.1"
    id("org.jetbrains.kotlin.android") version "1.9.24"
}

val geStore = System.getenv("GE_STORE_FILE")

android {
    namespace = "ai.venice.goldeneyes"
    compileSdk = 35
    defaultConfig {
        applicationId = "golds.script.inj"
        minSdk = 29
        targetSdk = 34
        versionCode = 10
        versionName = "1.9"
    }
    base {
        archivesName.set("GoldeneyesScriptClient")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
    packaging {
        resources.excludes += "META-INF/DEPENDENCIES"
        resources.excludes += "META-INF/LICENSE*"
    }
    signingConfigs {
        if (geStore != null) {
            create("ge") {
                storeFile = file(geStore)
                storePassword = System.getenv("GE_STORE_PASSWORD")
                keyAlias = System.getenv("GE_KEY_ALIAS")
                keyPassword = System.getenv("GE_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (geStore != null) signingConfig = signingConfigs.getByName("ge")
        }
    }
    lint { abortOnError = false }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.smali:dexlib2:2.5.2") { exclude(group = "com.google.guava") }
    implementation("com.google.guava:guava:33.2.1-android")
    implementation("com.android.tools.build:apksig:8.1.0")
    implementation("dev.mobile:dadb:1.2.10")
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.conscrypt:conscrypt-android:2.5.2")
}
