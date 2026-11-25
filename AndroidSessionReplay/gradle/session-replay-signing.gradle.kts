import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.tasks.PublishToMavenRepository
import org.gradle.plugins.signing.Sign
import org.gradle.plugins.signing.SigningExtension

// LocalBuild is an unsigned, reproducible preflight repository. CentralPortal always signs.
plugins.withId("signing") {
    val remotePublication = {
        gradle.taskGraph.allTasks.any { it is PublishToMavenRepository && it.repository.name == "CentralPortal" }
    }
    val release = extensions.getByType<PublishingExtension>().publications["release"]
    extensions.configure<SigningExtension> {
        useGpgCmd()
        setRequired(remotePublication)
        sign(release)
    }
    tasks.withType<Sign>().configureEach {
        onlyIf("Signing is reserved for CentralPortal publication") { remotePublication() }
    }
}
