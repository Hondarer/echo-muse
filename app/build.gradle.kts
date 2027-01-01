plugins {
    id("com.android.application")
}

val museGadgetSdkVersion = "v0.5.1"
// That version with UserSpeechListener, until a release of nuitsjp/muse-gadget-android has it.
val museGadgetSdkCommit = "f085f7784574dfd3794d503d1fccc8a232dae84a"

android {
    namespace = "jp.nuits.echomuse"
    compileSdk = 35

    defaultConfig {
        applicationId = "jp.nuits.echomuse"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        buildConfigField("String", "MUSE_GADGET_SDK_VERSION", "\"$museGadgetSdkVersion\"")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // The views in the unit tests have texts and pictures of the app.
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.github.Hondarer.muse-gadget-android:media-rtc:$museGadgetSdkCommit")
    implementation("com.github.Hondarer.muse-gadget-android:wakeword:$museGadgetSdkCommit")

    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("com.google.code.gson:gson:2.15.0")

    testImplementation("junit:junit:4.13.2")
    // Runs the bundled wake-word models on the PC during unit tests.
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
    testImplementation("org.json:json:20240303")
    // Runs animations and views on the PC during unit tests.
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
