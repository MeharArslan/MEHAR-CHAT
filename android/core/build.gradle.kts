import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { alias(libs.plugins.kotlin.jvm) }

java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    api(libs.coroutines.core)
    api(libs.serialization.json)
    testImplementation(kotlin("test-junit"))
    testImplementation(project(":olm"))
}

// The native library for this computer: cd android/olm/native && cargo build --release
tasks.test { systemProperty("java.library.path", rootDir.resolve("olm/native/target/release").path) }
