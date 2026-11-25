// Applied only by the Android Gradle host. The desktop host keeps consuming JVM source projects.
group = rootProject.group
version = providers.gradleProperty("replayV3.version").get()
apply(from = rootProject.file("gradle/session-replay-publishing.gradle.kts"))
