plugins {
    `java-platform`
    `maven-publish`
    signing
}

group = rootProject.group
version = rootProject.version

// Aligns SDK artifact versions. Mutual exclusion of modern vs legacy lines is
// enforced by patched Gradle Module Metadata capabilities on *-legacy modules.
javaPlatform {
    allowDependencies()
}

dependencies {
    constraints {
        val g = rootProject.group.toString()
        val v = rootProject.version.toString()
        api("$g:session-replay-api-base:$v")
        api("$g:session-replay-api:$v")
        api("$g:session-replay-core:$v")
        api("$g:session-replay-file:$v")
        api("$g:session-replay-fragment:$v")
        api("$g:session-replay-protocol:$v")
        api("$g:session-replay-api-legacy:$v")
        api("$g:session-replay-core-legacy:$v")
        api("$g:session-replay-file-legacy:$v")
    }
}

publishing {
    publications {
        register<MavenPublication>("release") {
            groupId = rootProject.group.toString()
            artifactId = "session-replay-bom"
            version = rootProject.version.toString()
            from(components["javaPlatform"])
            pom {
                name.set("session-replay-bom")
                description.set("Bill of Materials for Android Session Replay SDK artifacts")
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

apply(from = rootProject.file("gradle/session-replay-signing.gradle.kts"))
