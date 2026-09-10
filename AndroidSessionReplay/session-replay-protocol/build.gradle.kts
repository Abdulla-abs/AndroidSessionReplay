plugins {
    id("org.jetbrains.kotlin.jvm")
    id("java-library")
    id("com.google.protobuf")
    `maven-publish`
    signing
}

group = "io.github.abdulla-abs"
version = "0.1.3"

// This module is included from both AndroidSessionReplay and SessionReplayPlayer
// via the same projectDir. Isolate build outputs so the two Gradle hosts do not
// lock/clobber each other's jars on Windows.
layout.buildDirectory.set(layout.projectDirectory.dir("build-${rootProject.name}"))

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(11))
    }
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
        }
    }
    repositories {
        maven {
            name = "LocalBuild"
            url = rootProject.layout.buildDirectory.dir("maven-local").get().asFile.toURI()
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

signing {
    useGpgCmd()
    sign(publishing.publications["release"])
}

// Keep consumer R8 hints for Android apps that depend on this JVM jar transitively.
tasks.named<Jar>("jar") {
    from("consumer-rules.pro") {
        into("META-INF/proguard")
        rename { "session-replay-protocol.pro" }
    }
}
