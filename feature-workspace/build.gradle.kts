plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}
android {
    namespace = "io.github.kanhaiyamisra.jarvis.workspace"
    compileSdk = 36
    defaultConfig { minSdk = 28; consumerProguardFiles("consumer-rules.pro") }
    buildFeatures { compose = true }
    androidResources { noCompress += listOf("gz", "tar") }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    testOptions { unitTests.isReturnDefaultValues = true }
}
dependencies {
    api(project(":core-common"))
    api(project(":core-engine"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.okhttp)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
