rootProject.name = "SessionReplayPlayer"

pluginManagement {
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google {
            mavenContent {
                includeGroupAndSubgroups("androidx")
                includeGroupAndSubgroups("com.android")
                includeGroupAndSubgroups("com.google")
            }
        }
        mavenCentral()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

include(":androidApp")
include(":desktopApp")
include(":shared")
include(":replay-import")

// Same source tree as AndroidSessionReplay — single .proto / framed IO implementation.
include(":session-replay-protocol")
project(":session-replay-protocol").projectDir =
    file("../AndroidSessionReplay/session-replay-protocol")

include(":replay-format", ":replay-crypto")
project(":replay-format").projectDir = file("../AndroidSessionReplay/replay-format")
project(":replay-crypto").projectDir = file("../AndroidSessionReplay/replay-crypto")
