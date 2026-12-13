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
        // sqlite-android publishes its Android AAR through JitPack.
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "LayaOmni"
include(":app", ":cognition-core", ":safety-core")
