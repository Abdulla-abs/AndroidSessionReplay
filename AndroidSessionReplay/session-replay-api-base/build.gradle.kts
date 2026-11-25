plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.dokka)
    alias(libs.plugins.dokka.javadoc)
    `maven-publish`
    signing
}

// VSC3 uses the privacy revision API added after the already-published 0.2.0 artifact.
group = rootProject.group
version = providers.gradleProperty("replayV3.version").get()

android {
    // Distinct from api / api-legacy (`fun.abbas.replay.recorder`) so R/BuildConfig
    // do not collide when both runtime lines resolve api-base.
    namespace = "fun.abbas.replay.recorder.apibase"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 19
        consumerProguardFiles("consumer-rules.pro")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
    // Pure shared contract: no AndroidX / Compose / crypto.
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.core)
    // Pulls androidx.test:runner (AndroidJUnitRunner) into the androidTest APK.
    androidTestImplementation(libs.androidx.espresso.core)
}

apply(from = rootProject.file("gradle/session-replay-publishing.gradle.kts"))
apply(from = rootProject.file("gradle/session-replay-dokka.gradle.kts"))
