plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.dokka)
    alias(libs.plugins.dokka.javadoc)
    `maven-publish`
    signing
}

android {
    namespace = "fun.abbas.replay.recorder.fragment"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 24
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
    api(project(":session-replay-api"))
    // Runtime backend registration; not re-exported so hosts stay on the API contract.
    implementation(project(":session-replay-core"))
    implementation(libs.androidx.fragment)
}

apply(from = rootProject.file("gradle/session-replay-publishing.gradle.kts"))
apply(from = rootProject.file("gradle/session-replay-dokka.gradle.kts"))
