plugins {
    id("com.android.application")
}

// A settings-only APK for the Bluetooth app of LineageOS 18.1. See docs/bluetooth-cover-art.md.
android {
    namespace = "jp.nuits.echomuse.overlay.btcoverart"
    compileSdk = 35
    enableKotlin = false // The APK holds only a setting, so leave out the Kotlin library.

    defaultConfig {
        applicationId = "jp.nuits.echomuse.overlay.btcoverart"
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
