plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}
apply(from = rootProject.file("consumer-android.gradle.kts"))
android { buildFeatures { compose = true } }
dependencies {
    implementation("${providers.gradleProperty("fixtureGroup").get()}:replay-compose")
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.activity.compose)
}
