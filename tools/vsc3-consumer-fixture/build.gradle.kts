plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

subprojects {
    val consumerName = name
    plugins.withId("com.android.application") {
        extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
            namespace = "fun.abbas.replay.publishedfixture.$consumerName"
            compileSdk { version = release(36) { minorApiLevel = 1 } }
            defaultConfig {
                applicationId = "fun.abbas.replay.publishedfixture.$consumerName"
                minSdk = if (consumerName == "base") 19 else 24
                targetSdk = 36
                versionCode = 1
                versionName = "1"
            }
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_11
                targetCompatibility = JavaVersion.VERSION_11
            }
            buildTypes.named("release") {
                isMinifyEnabled = true
                isShrinkResources = true
                proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }
}
