plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
}

if (rootProject.name == "ASR") {
    apply(plugin = "maven-publish")
    apply(plugin = "signing")
    apply(plugin = "org.jetbrains.dokka")
    apply(plugin = "org.jetbrains.dokka-javadoc")
    java.withSourcesJar()
    apply(from = rootProject.file("gradle/replay-v3-publishing.gradle.kts"))
    apply(from = rootProject.file("gradle/session-replay-dokka.gradle.kts"))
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
