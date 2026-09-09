plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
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
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
}

publishing {
    publications {
        register<MavenPublication>("release") {
            groupId = (findProperty("sessionReplay.groupId") as? String) ?: "fun.abbas.replay"
            artifactId = "session-replay-api"
            version = (findProperty("sessionReplay.version") as? String) ?: "0.1.0-SNAPSHOT"
            afterEvaluate {
                from(components["release"])
            }
            pom {
                name.set("session-replay-api")
                description.set("Android Session Replay public API")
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
