pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        exclusiveContent {
            forRepository {
                maven {
                    name = "Vsc3Candidate"
                    url = uri(providers.gradleProperty("fixtureRepository").get())
                    if (providers.gradleProperty("fixturePomOnly").orNull == "true") {
                        metadataSources { mavenPom(); artifact(); ignoreGradleMetadataRedirection() }
                    }
                }
            }
            filter { includeGroup(providers.gradleProperty("fixtureGroup").get()) }
        }
        google()
        mavenCentral()
    }
    versionCatalogs {
        create("libs") { from(files("../../AndroidSessionReplay/gradle/libs.versions.toml")) }
    }
}

rootProject.name = "Vsc3ExternalConsumer"
include(":base", ":encrypted", ":compose")
