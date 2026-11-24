plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
}

layout.buildDirectory.set(rootProject.layout.buildDirectory.dir("replay-crypto"))

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

kotlin {
    compilerOptions.jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8
}

dependencies {
    api(project(":replay-format"))
    testImplementation("junit:junit:${libs.versions.junit.get()}")
}
