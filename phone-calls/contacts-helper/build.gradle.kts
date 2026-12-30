plugins {
    id("com.android.application")
}

// Asks the Bluetooth app for the contacts of the connected phone. Only a system app may do that, and this one is
// separate so that Echo Muse itself stays an ordinary app. See docs/phone-calls.md.
android {
    namespace = "jp.nuits.echomuse.phonebook"
    compileSdk = 35

    defaultConfig {
        applicationId = "jp.nuits.echomuse.phonebook"
        minSdk = 30
        targetSdk = 30
        versionCode = 2
        versionName = "1.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // The APK is for Android 11 only and is never published on Google Play.
        disable += "ExpiredTargetSdkVersion"
    }
}
