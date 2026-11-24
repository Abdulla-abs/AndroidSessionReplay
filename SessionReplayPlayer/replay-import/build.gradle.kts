plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    application
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":replay-format"))
    implementation(project(":replay-crypto"))
    implementation(compose.desktop.currentOs)
    implementation(libs.androidx.lifecycle.runtimeCompose)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
}

application {
    mainClass.set("fun.abbas.replay.importer.MainKt")
}

distributions {
    main {
        // The shared and desktop variants both resolve the same Compose runtime jars.
        contents { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
    }
}
