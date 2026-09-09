pluginManagement {
    repositories {
        // Unfiltered google() — AGP plugin markers (com.android.library) resolve here.
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "ASR"
include(":app")
include(":session-replay-api")
include(":session-replay-core")
include(":session-replay-file")
include(":session-replay-consumer-fixture")
