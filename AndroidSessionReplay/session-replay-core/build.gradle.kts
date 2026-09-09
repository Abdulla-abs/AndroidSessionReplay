plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    `maven-publish`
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
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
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
}

publishing {
    publications {
        register<MavenPublication>("release") {
            groupId = (findProperty("sessionReplay.groupId") as? String) ?: "fun.abbas.replay"
            artifactId = "session-replay-core"
            version = (findProperty("sessionReplay.version") as? String) ?: "0.1.0-SNAPSHOT"
            afterEvaluate {
                from(components["release"])
            }
            pom {
                name.set("session-replay-core")
                description.set("Android Session Replay capture and SessionReplay facade")
            }
        }
    }
    repositories {
        maven {
            name = "LocalBuild"
            url = uri(rootProject.layout.buildDirectory.dir("maven-local"))
        }
    }
}
