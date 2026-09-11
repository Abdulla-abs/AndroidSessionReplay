plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.dokka)
    alias(libs.plugins.dokka.javadoc)
    `maven-publish`
    signing
}

android {
    namespace = "fun.abbas.replay.recorder"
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
    api(project(":session-replay-api-base"))
    implementation(libs.androidx.core.ktx)
}

apply(from = rootProject.file("gradle/session-replay-publishing.gradle.kts"))
apply(from = rootProject.file("gradle/session-replay-dokka.gradle.kts"))
