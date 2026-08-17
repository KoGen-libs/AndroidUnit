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
        // TEMPORARY, for local verification of an unreleased androidArc fix - see the androidArc
        // version override in gradle/libs.versions.toml. Revert both together.
        mavenLocal()
        google()
        mavenCentral()
    }
}

rootProject.name = "AndroidUnit"
include(":app")
include(":AndroidUnit-common")
include(":AndroidUnit")
include(":AndroidUnit-compiler")
include(":AndroidUnit-gradle-plugin")
