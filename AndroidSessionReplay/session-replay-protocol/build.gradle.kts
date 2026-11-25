plugins {
    id("org.jetbrains.kotlin.jvm")
    id("java-library")
    id("com.google.protobuf")
    `maven-publish`
    signing
}

group = "io.github.abdulla-abs"
version = "0.2.0"

// This module is included from both AndroidSessionReplay and SessionReplayPlayer
// via the same projectDir. Isolate build outputs so the two Gradle hosts do not
// lock/clobber each other's jars on Windows.
layout.buildDirectory.set(layout.projectDirectory.dir("build-${rootProject.name}"))

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(11))
    }
    withSourcesJar()
    withJavadocJar()
}

kotlin {
    jvmToolchain(11)
}

dependencies {
    api("com.google.protobuf:protobuf-kotlin-lite:4.29.3")
    testImplementation("junit:junit:4.13.2")
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:4.29.3"
    }

    generateProtoTasks {
        all().configureEach {
            builtins {
                // "java" is registered by the plugin; only add lite + kotlin.
                getByName("java") {
                    option("lite")
                }
                register("kotlin") {
                    option("lite")
                }
            }
        }
    }
}

publishing {
    publications {
        create<MavenPublication>("release") {
            from(components["java"])
            groupId = project.group.toString()
            artifactId = project.name
            version = project.version.toString()
            pom {
                name.set(project.name)
                description.set("Android Session Replay ${project.name} library")
                url.set("https://github.com/Abdulla-abs/AndroidSessionReplay")
                licenses {
                    license {
                        name.set("The Apache Software License, Version 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                        distribution.set("repo")
                    }
                }
                developers {
                    developer {
                        id.set("abdulla-abs")
                        name.set("Abdulla Abs")
                    }
                }
                scm {
                    connection.set("scm:git:git://github.com/Abdulla-abs/AndroidSessionReplay.git")
                    developerConnection.set("scm:git:ssh://github.com/Abdulla-abs/AndroidSessionReplay.git")
                    url.set("https://github.com/Abdulla-abs/AndroidSessionReplay")
                }
            }
        }
    }
    repositories {
        maven {
            name = "LocalBuild"
            url = uri(providers.gradleProperty("sessionReplay.localRepository").orNull
                ?: rootProject.layout.buildDirectory.dir("maven-local").get().asFile)
        }
        maven {
            name = "CentralPortal"
            url = uri("https://ossrh-staging-api.central.sonatype.com/service/local/staging/deploy/maven2/")
            credentials {
                username = System.getenv("MAVEN_CENTRAL_USERNAME")
                password = System.getenv("MAVEN_CENTRAL_PASSWORD")
            }
        }
    }
}

// This project is also included by the desktop host; resolve shared scripts from its source directory.
apply(from = project.file("../gradle/session-replay-signing.gradle.kts"))

// Keep consumer R8 hints for Android apps that depend on this JVM jar transitively.
tasks.named<Jar>("jar") {
    from("consumer-rules.pro") {
        into("META-INF/proguard")
        rename { "session-replay-protocol.pro" }
    }
}
