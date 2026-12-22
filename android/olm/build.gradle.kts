import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Plain Kotlin: the same class runs on the phone and in tests on the build machine. The .so files are packaged by :data.
plugins { alias(libs.plugins.kotlin.jvm) }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
dependencies { api(project(":core")) }
