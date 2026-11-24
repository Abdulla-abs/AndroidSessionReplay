plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "fun.abbas.replay.sdk"
    compileSdk {
        version = release(36) { minorApiLevel = 1 }
    }
    defaultConfig {
        minSdk = 19
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    api(project(":session-replay-api-base"))
    api(project(":replay-format"))
    testImplementation("junit:junit:${libs.versions.junit.get()}")
    testImplementation(project(":replay-crypto"))
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.espresso.core)
}
