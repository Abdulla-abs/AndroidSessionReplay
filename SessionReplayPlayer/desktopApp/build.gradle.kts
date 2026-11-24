import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":replay-format"))
    implementation(project(":replay-crypto"))

    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.foundation)
    implementation(compose.ui)
    implementation(libs.kotlinx.coroutinesSwing)
    implementation(libs.androidx.lifecycle.viewmodelCompose)
    implementation(libs.androidx.lifecycle.runtimeCompose)

    implementation(libs.compose.uiToolingPreview)

    testImplementation(compose.desktop.uiTestJUnit4)
    testImplementation(compose.desktop.currentOs)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.kotlinx.serialization.json)
    testImplementation(project(":replay-import"))
}

// Reuse shared v1 fixtures (device + synthetic) for desktop Compose UI tests.
sourceSets {
    named("test") {
        resources.srcDir(project(":shared").file("src/commonTest/resources"))
        resources.srcDir(project(":shared").file("src/jvmTest/resources/fixtures/protobuf"))
    }
}

compose.desktop {
    application {
        mainClass = "fun.abbas.session_replay_player.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "fun.abbas.session_replay_player"
            packageVersion = "1.0.0"
        }
    }
}
