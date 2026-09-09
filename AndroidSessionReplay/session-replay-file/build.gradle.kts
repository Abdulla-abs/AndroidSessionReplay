plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    `maven-publish`
}

android {
    namespace = "fun.abbas.replay.recorder.file"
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
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

dependencies {
    api(project(":session-replay-api"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}

publishing {
    publications {
        register<MavenPublication>("release") {
            groupId = (findProperty("sessionReplay.groupId") as? String) ?: "fun.abbas.replay"
            artifactId = "session-replay-file"
            version = (findProperty("sessionReplay.version") as? String) ?: "0.1.0-SNAPSHOT"
            afterEvaluate {
                from(components["release"])
            }
            pom {
                name.set("session-replay-file")
                description.set("Android Session Replay file writer and encryption")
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
