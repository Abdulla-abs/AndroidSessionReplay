plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "fun.abbas.replay.legacy.smoke"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "fun.abbas.replay.legacy.smoke"
        minSdk = 19
        targetSdk = 36
        versionCode = 1
        versionName = "1.0-legacy"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":session-replay-core-legacy"))
}
