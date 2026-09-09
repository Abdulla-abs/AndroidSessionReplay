/**
 * Dokka 2.x Javadoc jar for Session Replay library modules.
 *
 * Requires plugins:
 * - org.jetbrains.dokka
 * - org.jetbrains.dokka-javadoc
 *
 * Does NOT use AGP withJavadocJar() (pulls Dokka 1.4.32).
 */
plugins.withId("org.jetbrains.dokka-javadoc") {
    val dokkaJavadocJar by tasks.registering(Jar::class) {
        description = "Javadoc JAR containing Dokka Javadoc"
        val generation = tasks.named("dokkaGeneratePublicationJavadoc")
        dependsOn(generation)
        // Official wiring uses generation.flatMap { outputDirectory }; path is stable in DGP v2.
        from(layout.buildDirectory.dir("dokka/javadoc"))
        archiveClassifier.set("javadoc")
    }

    plugins.withId("maven-publish") {
        extensions.configure<org.gradle.api.publish.PublishingExtension> {
            publications.withType<org.gradle.api.publish.maven.MavenPublication>().configureEach {
                if (name == "release") {
                    artifact(dokkaJavadocJar)
                }
            }
        }
    }
}
