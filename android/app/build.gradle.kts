import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

fun prop(name: String) = "\"" + (providers.gradleProperty(name).orNull ?: "").replace("\"", "") + "\""

android {
    namespace = "com.mehar.chat.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.mehar.chat"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "0.4.0"
        ndk { abiFilters += setOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        buildConfigField("String", "SERVER_URL", prop("mehar.serverUrl"))
        buildConfigField("String", "FCM_PROJECT", prop("mehar.fcm.projectId"))
        buildConfigField("String", "FCM_APP", prop("mehar.fcm.appId"))
        buildConfigField("String", "FCM_KEY", prop("mehar.fcm.apiKey"))
        buildConfigField("String", "FCM_SENDER", prop("mehar.fcm.senderId"))
    }
    // One fixed key for test builds, so that a new test APK installs over the old one. Not a secret and never used for the release.
    signingConfigs { create("test") { storeFile = file("test-signing.p12"); storeType = "PKCS12"; storePassword = "android"; keyAlias = "test"; keyPassword = "android" } }
    buildTypes {
        debug { applicationIdSuffix = ".debug"; signingConfig = signingConfigs.getByName("test") }
        release { isMinifyEnabled = true; isShrinkResources = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt")) }
        // Same optimised code as release plus a test screen with generated data in its own database. Never published.
        create("perf") {
            initWith(getByName("release"))
            applicationIdSuffix = ".perf"
            signingConfig = signingConfigs.getByName("test")
            matchingFallbacks += "release"
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    packaging { resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF") }
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":ui"))
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.compose)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    implementation(libs.paging.compose)
}
