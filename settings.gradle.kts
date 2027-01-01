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
    }
}

rootProject.name = "enpguard-android"

include(":core-model")
include(":core-parser")
include(":core-configgen")
include(":core-storage")
include(":core-ipc")
include(":worker-xray")
include(":worker-mihomo")
include(":vpn-service")
include(":core-diagnostics")
include(":app")
