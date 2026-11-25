import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier

val g = providers.gradleProperty("fixtureGroup").get()
val v = providers.gradleProperty("fixtureVersion").get()
dependencies {
    add("implementation", platform("$g:replay-bom:$v"))
    add("implementation", "$g:replay-sdk")
}

tasks.register("verifyPublishedDependencies") {
    group = "verification"
    doLast {
        val resolution = configurations.getByName("releaseRuntimeClasspath").incoming.resolutionResult
        val components = resolution.allComponents
        val root = resolution.rootComponent.get().id
        check(components.none { it.id is ProjectComponentIdentifier && it.id != root }) {
            "External fixture must not substitute library project dependencies"
        }
        val modules = components.mapNotNull { it.id as? ModuleComponentIdentifier }
        val coords = modules.map { "${it.group}:${it.module}:${it.version}" }.sorted()
        val sdk = modules.filter { it.group == g }
        check(sdk.first { it.module == "replay-sdk" }.version == v)
        check(sdk.first { it.module == "replay-format" }.version == v)
        check(sdk.first { it.module == "session-replay-api-base" }.version == v)
        check(sdk.none { it.module in setOf("session-replay-core", "session-replay-core-legacy", "session-replay-file", "session-replay-api", "session-replay-protocol") })
        if (project.name != "compose") {
            check(modules.none { it.group.startsWith("androidx.") || it.group.startsWith("com.google.protobuf") ||
                it.module.startsWith("kotlinx-coroutines") || it.module.startsWith("kotlinx-serialization") }) {
                "Base/encrypted fixtures unexpectedly resolve UI or historical runtime libraries"
            }
        }
        if (project.name == "base") check(sdk.none { it.module == "replay-crypto" || it.module == "replay-compose" })
        if (project.name == "encrypted") check(sdk.first { it.module == "replay-crypto" }.version == v)
        if (project.name == "compose") check(sdk.first { it.module == "replay-compose" }.version == v)
        val mode = if (providers.gradleProperty("fixturePomOnly").orNull == "true") "pom" else "module"
        val report = layout.buildDirectory.file("reports/published-dependencies-$mode.txt").get().asFile
        report.parentFile.mkdirs()
        report.writeText(coords.joinToString("\n", postfix = "\n"))
        logger.lifecycle("Verified ${project.name} external dependencies using $mode metadata")
    }
}
