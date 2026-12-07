pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Official Termux prebuilt terminal-emulator / terminal-view AARs (native libtermux.so PTY JNI).
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "agy-mobile"
include(":app")
