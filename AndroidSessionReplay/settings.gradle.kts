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
        // SDK artifacts published by :session-replay-*:publish*ToLocalBuildRepository
        maven {
            name = "LocalBuild"
            url = uri(rootDir.resolve("build/maven-local"))
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "ASR"
include(":app")
include(":session-replay-api-base")
include(":session-replay-api")
include(":session-replay-core")
include(":session-replay-file")
include(":session-replay-protocol")
include(":session-replay-fragment")
include(":session-replay-consumer-fixture")
include(":session-replay-conflict-fixture")
include(":session-replay-bom")
include(":session-replay-api-legacy")
include(":session-replay-file-legacy")
include(":session-replay-core-legacy")
include(":session-replay-legacy-smoke")
include(":replay-format", ":replay-crypto", ":replay-sdk", ":replay-v3-smoke")
include(":replay-compose")
include(":replay-bom")
