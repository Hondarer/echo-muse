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
        maven("https://jitpack.io") {
            content { includeGroup("com.github.Hondarer.muse-gadget-android") }
        }
    }
}

rootProject.name = "echo-muse"
include(":app")
include(":bt-cover-art-overlay")
include(":phone-calls:bluetooth-overlay")
include(":phone-calls:android-overlay")
include(":phone-calls:data-overlay")
include(":phone-calls:contacts-helper")
