plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.dokka)
    alias(libs.plugins.dokka.javadoc)
    `maven-publish`
    signing
}

android {
    namespace = "fun.abbas.replay.recorder.core"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 19
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    publishing {
        singleVariant("release") { withSourcesJar() }
    }
}

dependencies {
    api(project(":session-replay-api-legacy"))
    api(project(":session-replay-file-legacy"))

    // No kotlinx-coroutines: legacy core uses Handler/Thread/Executor only (API 19 safe).
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}

apply(from = rootProject.file("gradle/session-replay-publishing.gradle.kts"))
apply(from = rootProject.file("gradle/session-replay-dokka.gradle.kts"))
apply(from = rootProject.file("gradle/session-replay-runtime-capability.gradle.kts"))
