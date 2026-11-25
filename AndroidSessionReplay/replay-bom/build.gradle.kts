plugins {
    `java-platform`
    `maven-publish`
    signing
}

apply(from = rootProject.file("gradle/replay-v3-publishing.gradle.kts"))

dependencies {
    constraints {
        val g = project.group.toString()
        val v = project.version.toString()
        listOf("replay-sdk", "replay-format", "replay-crypto", "replay-compose", "session-replay-api-base").forEach {
            api("$g:$it:$v")
        }
    }
}
