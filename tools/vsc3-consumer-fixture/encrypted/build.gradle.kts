plugins { alias(libs.plugins.android.application) }
apply(from = rootProject.file("consumer-android.gradle.kts"))
dependencies {
    implementation("${providers.gradleProperty("fixtureGroup").get()}:replay-crypto")
}
