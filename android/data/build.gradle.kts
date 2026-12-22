import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

android {
    namespace = "com.mehar.chat.data"
    compileSdk = 36
    defaultConfig { minSdk = 26; consumerProguardFiles("consumer-rules.pro") }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    // Built by android/olm/build-native.sh from the pinned vodozemac source.
    sourceSets["main"].jniLibs.srcDir("../olm/jniLibs")
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
room { schemaDirectory("$projectDir/schemas") }

dependencies {
    api(project(":core"))
    api(project(":olm"))
    api(libs.paging.runtime)
    implementation(libs.coroutines.android)
    api(libs.room.runtime) // ChatDatabase is part of the public API
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.work)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.process)
    implementation(libs.okhttp)
    implementation(libs.socketio) { exclude(group = "org.json", module = "json") } // Android has its own org.json
    implementation(libs.messaging)
}
