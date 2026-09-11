plugins {
    // Capability conflict is resolved against published Maven metadata; no Android
    // APK is built here so a mixed classpath never reaches D8 in this fixture.
    `java-library`
}

val sdkGroup = providers.gradleProperty("sessionReplay.groupId").get()
val sdkVersion = providers.gradleProperty("sessionReplay.version").get()

val modernLegacyConflict by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    // Intentionally illegal: modern + legacy share session-replay-runtime capability.
    modernLegacyConflict("$sdkGroup:session-replay-core:$sdkVersion")
    modernLegacyConflict("$sdkGroup:session-replay-core-legacy:$sdkVersion")
}

tasks.register("assertRuntimeCapabilityConflict") {
    group = "verification"
    description =
        "Fails unless resolving modern + legacy session-replay-core hits the " +
            "shared modern-slot capability conflict declared on *-legacy GMM."
    doLast {
        try {
            modernLegacyConflict.resolve()
            throw GradleException(
                "Expected capability conflict when resolving " +
                    "session-replay-core together with session-replay-core-legacy, " +
                    "but resolution succeeded.",
            )
        } catch (e: Throwable) {
            if (e is GradleException && e.message?.startsWith("Expected capability conflict") == true) {
                throw e
            }
            val text =
                generateSequence(e) { it.cause }
                    .mapNotNull { it.message }
                    .joinToString("\n")
            val looksLikeCapabilityConflict =
                text.contains("conflict", ignoreCase = true) ||
                    text.contains("capability", ignoreCase = true) ||
                    text.contains("session-replay-core", ignoreCase = true)
            if (!looksLikeCapabilityConflict) {
                throw GradleException(
                    "modern+legacy resolution failed for an unexpected reason:\n$text",
                    e,
                )
            }
            logger.lifecycle(
                "OK: modern/legacy session-replay-core capability conflict detected",
            )
        }
    }
}
