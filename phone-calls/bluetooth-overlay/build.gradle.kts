plugins {
    id("com.android.application")
}

// A settings-only APK for LineageOS 18.1. See docs/phone-calls.md.
android {
    namespace = "jp.nuits.echomuse.overlay.phonebluetooth"
    compileSdk = 35
    enableKotlin = false // The APK holds only a setting, so leave out the Kotlin library.

    defaultConfig {
        applicationId = "jp.nuits.echomuse.overlay.phonebluetooth"
        minSdk = 30
        targetSdk = 30
        versionCode = 1
        versionName = "1.0"
    }

    lint {
        // The APK is for Android 11 only and is never published on Google Play.
        disable += "ExpiredTargetSdkVersion"
    }
}
