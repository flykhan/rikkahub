pluginManagement {
    includeBuild("build-logic")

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
        maven("https://repo.itextsupport.com/android")
    }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "io.objectbox") {
                useModule("io.objectbox:objectbox-gradle-plugin:${requested.version}")
            }
        }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
        mavenLocal()
    }
}

rootProject.name = "rikkahub"
include(":app")
include(":ai")
include(":ai-core")
include(":search")
include(":speech")
include(":common")
include(":common-android")
include(":document")
include(":web")
include(":material3")
include(":ui")
include(":workspace")
include(":workspace-core")
include(":data-model")
include(":db")
include(":provider-settings")
include(":data-store")
include(":desktop")
include(":terminal")
include(":app:baselineprofile")
include(":mediagen")
include(":oauth")
