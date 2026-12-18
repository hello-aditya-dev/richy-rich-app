// Richy Rich — application development repository.
// Module layout per the blueprint (richy-rich-ledger → APPLICATION_STRUCTURE.md);
// modules appear here as they come online — Track 0 starts with core:domain,
// the pure-Kotlin accounting heart with zero Android dependencies.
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

rootProject.name = "richy-rich-app"

include(":app")
include(":core:domain")
include(":core:database")
include(":core:designsystem")
include(":core:backup")
