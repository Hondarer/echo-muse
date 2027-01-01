pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "echo-muse"

// The SDK is a Git submodule. Its projects take the place of the com.github.nuitsjp.muse-gadget-android libraries.
val sdk = file("muse-gadget-android")
require(sdk.resolve("settings.gradle.kts").exists()) {
    "The SDK is missing. Run: git submodule update --init"
}
// An included build only reads a local.properties of its own.
file("local.properties").let { if (it.exists()) it.copyTo(sdk.resolve("local.properties"), overwrite = true) }
includeBuild(sdk)

include(":app")
include(":bt-cover-art-overlay")
include(":phone-calls:bluetooth-overlay")
include(":phone-calls:android-overlay")
include(":phone-calls:data-overlay")
include(":phone-calls:contacts-helper")
