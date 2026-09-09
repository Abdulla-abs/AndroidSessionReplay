plugins.withId("maven-publish") {
    extensions.configure<org.gradle.api.publish.PublishingExtension> {
        publications {
            register<org.gradle.api.publish.maven.MavenPublication>("release") {
                groupId = rootProject.group.toString()
                artifactId = project.name
                version = rootProject.version.toString()
                afterEvaluate {
                    from(components["release"])
                }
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
                url = uri(rootProject.layout.buildDirectory.dir("maven-local"))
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
}

plugins.withId("signing") {
    extensions.configure<org.gradle.plugins.signing.SigningExtension> {
        useGpgCmd()
        sign(extensions.getByType<org.gradle.api.publish.PublishingExtension>().publications["release"])
    }
}
