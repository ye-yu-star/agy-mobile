plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.agymobile"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.agymobile"
        minSdk = 26
        targetSdk = 34
        versionCode = 15
        versionName = "1.2.1-s25"

        ndk {
            // Official agy-android binary targets ARM64 Bionic (arm64-v8a)
            abiFilters += listOf("arm64-v8a")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    val resolveReleaseProp: (String) -> String? = { propName ->
        providers.gradleProperty(propName).orNull?.takeIf { it.isNotBlank() }
            ?: providers.environmentVariable(propName).orNull?.takeIf { it.isNotBlank() }
    }
    val releaseStoreFilePath = resolveReleaseProp("AGY_RELEASE_STORE_FILE")
    val releaseStorePassword = resolveReleaseProp("AGY_RELEASE_STORE_PASSWORD")
    val releaseKeyAlias = resolveReleaseProp("AGY_RELEASE_KEY_ALIAS")
    val releaseKeyPassword = resolveReleaseProp("AGY_RELEASE_KEY_PASSWORD")
    val releaseStoreFileCandidate = releaseStoreFilePath?.let { path ->
        rootProject.file(path).takeIf { it.isFile } ?: file(path).takeIf { it.isFile }
    }
    val hasReleaseSigning = releaseStoreFileCandidate != null &&
        releaseStorePassword != null &&
        releaseKeyAlias != null &&
        releaseKeyPassword != null

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = releaseStoreFileCandidate
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Ensure libagy.so is extracted to nativeLibraryDir so ProcessBuilder can execve it under Android 10+ W^X
            useLegacyPackaging = true
            keepDebugSymbols += "**/libagy.so"
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)

    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.jsch)

    // Official Termux prebuilt terminal libraries: native PTY JNI (libtermux.so) + xterm-256color TerminalView.
    implementation("com.github.termux.termux-app:terminal-emulator:v0.118.1")
    implementation("com.github.termux.termux-app:terminal-view:v0.118.1")

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
