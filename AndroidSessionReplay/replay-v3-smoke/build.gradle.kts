plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "fun.abbas.replay.v3.smoke"
    compileSdk {
        version = release(36) { minorApiLevel = 1 }
    }
    defaultConfig {
        applicationId = "fun.abbas.replay.v3.smoke"
        minSdk = 19
        targetSdk = 36
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":replay-sdk"))
    implementation(project(":replay-crypto"))
}
