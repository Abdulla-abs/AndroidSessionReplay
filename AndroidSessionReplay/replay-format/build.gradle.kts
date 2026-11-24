plugins {
    id("org.jetbrains.kotlin.jvm")
}

// Both applications include this source directory and use different Kotlin toolchains.
layout.buildDirectory.set(rootProject.layout.buildDirectory.dir("replay-format"))

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

kotlin {
    compilerOptions.jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8
}

dependencies {
    testImplementation("junit:junit:${libs.versions.junit.get()}")
}
