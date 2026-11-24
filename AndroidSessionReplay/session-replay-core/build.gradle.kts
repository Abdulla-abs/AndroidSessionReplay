plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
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
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "VSC3_BASELINE_PNG", "false")
    }

    buildTypes {
        debug {
            val baseline = providers.gradleProperty("vsc3BaselinePng").map { it == "true" }.orElse(false)
            buildConfigField("boolean", "VSC3_BASELINE_PNG", baseline.get().toString())
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    publishing {
        singleVariant("release") { withSourcesJar() }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

}

dependencies {
    api(project(":session-replay-api"))
    api(project(":session-replay-file"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.recyclerview)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.runtime)

    testImplementation(libs.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.core)
    // Pulls androidx.test:runner (AndroidJUnitRunner) into the androidTest APK.
    androidTestImplementation(libs.androidx.espresso.core)
}

apply(from = rootProject.file("gradle/session-replay-publishing.gradle.kts"))
apply(from = rootProject.file("gradle/session-replay-dokka.gradle.kts"))
