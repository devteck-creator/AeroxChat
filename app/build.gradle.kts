plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "de.devteck.aeroxchat"
    compileSdk {
        version = release(37) { minorApiLevel = 2 } // verlangt von tor-android
    }
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "de.devteck.aeroxchat"
        minSdk = 26
        targetSdk = 37
        versionCode = 48
        versionName = "2.14.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // libsignal bringt je Prozessortyp rund 10 MB mit. x86_64 nur für Tests im Emulator: -PemulatorAbi
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            if (project.hasProperty("emulatorAbi")) abiFilters += "x86_64"
        }
    }

    buildTypes {
        release {
            optimization {
                enable = true
                keepRules {
                    files.add(getDefaultProguardFile("proguard-android-optimize.txt"))
                    files.add(file("proguard-rules.pro"))
                }
            }
            isShrinkResources = true
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    packaging {
        resources { excludes += setOf("libsignal_jni*.dylib", "signal_jni*.dll", "libsignal_jni*.so") }
        jniLibs {
            excludes += setOf("**/libsignal_jni_testing.so")
            // Gepackt in der APK: kleinerer Download von der Webseite.
            useLegacyPackaging = true
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform(libs.androidx.compose.bom)
    //noinspection MultipleDeclarations
    implementation(composeBom)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.material.icons.extended)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.zxing.core)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.libsignal.android)
    implementation(libs.libsignal.client)
    implementation(libs.tor.android)
    implementation(libs.ipt.proxy)
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")
    //noinspection MultipleDeclarations
    androidTestImplementation(composeBom)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    //noinspection MultipleDeclarations
    debugImplementation(composeBom)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
