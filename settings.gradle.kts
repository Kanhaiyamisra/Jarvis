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

rootProject.name = "Jarvis"
include(":app")
include(":core-hardware")
include(":core-engine")
include(":core-runtime")
include(":core-common")
include(":feature-store")
include(":feature-settings")
include(":feature-workspace")
include(":feature-device-tools")
include(":feature-assistant")
