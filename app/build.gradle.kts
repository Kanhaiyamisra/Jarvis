plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "io.github.kanhaiyamisra.jarvis"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.kanhaiyamisra.jarvis"
        minSdk = 28
        targetSdk = 36
        versionCode = 102
        versionName = "1.0.2"

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    flavorDimensions += "edition"
    productFlavors {
        create("standard") {
            dimension = "edition"
            isDefault = true
            buildConfigField("boolean", "HAS_ACCESSIBILITY_SERVICE", "false")
            buildConfigField("String", "EDITION_LABEL", "\"Standard (Play-Protect Ready)\"")
        }
        create("handsfree") {
            dimension = "edition"
            buildConfigField("boolean", "HAS_ACCESSIBILITY_SERVICE", "true")
            buildConfigField("String", "EDITION_LABEL", "\"Hands-Free (Accessibility)\"")
        }
    }

    signingConfigs {
        val ksPath = System.getenv("JARVIS_KEYSTORE_PATH")
        val ksPass = System.getenv("JARVIS_KEYSTORE_PASSWORD")
        val keyAlias = System.getenv("JARVIS_KEY_ALIAS")
        val keyPass = System.getenv("JARVIS_KEY_PASSWORD")
        if (!ksPath.isNullOrBlank() && !ksPass.isNullOrBlank() && !keyAlias.isNullOrBlank() && !keyPass.isNullOrBlank()) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = ksPass
                this.keyAlias = keyAlias
                this.keyPassword = keyPass
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        debug {
            isDebuggable = true
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        noCompress += listOf("gz", "tar")
    }

    packaging {
        jniLibs {
            // REQUIRED for Android 10–16 W^X compliance: extracts lib*.so into
            // nativeLibraryDir with executable bits so libllama-server.so, libnode.so,
            // libbusybox.so, librg.so, libgit.so, and libsherpa-onnx-jni.so run cleanly.
            useLegacyPackaging = true
            pickFirsts += "**/libc++_shared.so"
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":core-hardware"))
    implementation(project(":core-engine"))
    implementation(project(":core-runtime"))
    implementation(project(":core-common"))
    implementation(project(":feature-store"))
    implementation(project(":feature-settings"))
    implementation(project(":feature-workspace"))
    implementation(project(":feature-device-tools"))
    implementation(project(":feature-assistant"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
}
