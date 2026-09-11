import groovy.json.JsonOutput
import groovy.json.JsonSlurper

/**
 * After AGP generates Gradle Module Metadata for a *-legacy publication, declare
 * that each variant also provides the corresponding modern module capability.
 * Maven consumers that resolve both lines then fail at dependency resolution.
 *
 * Patches publications/release/module.json only — Configuration.outgoing.capability()
 * on AGP library variants breaks Android attribute matching for project deps.
 */
afterEvaluate {
    require(project.name.endsWith("-legacy")) {
        "session-replay-runtime-capability.gradle.kts is only for *-legacy modules " +
            "(was applied to ${project.name})"
    }
    val modernSlot = project.name.removeSuffix("-legacy")
    val capabilityGroup = rootProject.group.toString()
    val capabilityVersion = rootProject.version.toString()
    val legacySlot = project.name

    tasks.matching { it.name == "generateMetadataFileForReleasePublication" }.configureEach {
        doLast {
            val moduleFile =
                layout.buildDirectory
                    .file("publications/release/module.json")
                    .get()
                    .asFile
            check(moduleFile.isFile) {
                "Expected ${moduleFile.path} after $path"
            }

            @Suppress("UNCHECKED_CAST")
            val root = JsonSlurper().parse(moduleFile) as MutableMap<String, Any?>
            val variants = root["variants"] as? List<*>
            check(!variants.isNullOrEmpty()) {
                "No variants in ${moduleFile.name}"
            }

            val legacyCapability =
                mapOf(
                    "group" to capabilityGroup,
                    "name" to legacySlot,
                    "version" to capabilityVersion,
                )
            val modernCapability =
                mapOf(
                    "group" to capabilityGroup,
                    "name" to modernSlot,
                    "version" to capabilityVersion,
                )

            var changed = false
            variants.forEach { variantObj ->
                val variant = variantObj as MutableMap<String, Any?>
                @Suppress("UNCHECKED_CAST")
                val existing =
                    (variant["capabilities"] as? MutableList<MutableMap<String, Any?>>)
                        ?: mutableListOf<MutableMap<String, Any?>>().also {
                            // Once capabilities are explicit, include the legacy GAV default.
                            it.add(legacyCapability.toMutableMap())
                            variant["capabilities"] = it
                            changed = true
                        }
                val alreadyHasModern =
                    existing.any {
                        it["group"] == modernCapability["group"] &&
                            it["name"] == modernCapability["name"]
                    }
                if (!alreadyHasModern) {
                    existing.add(modernCapability.toMutableMap())
                    changed = true
                }
            }

            if (changed) {
                moduleFile.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(root)))
                logger.lifecycle(
                    "Patched {} with capability {}:{}:{}",
                    moduleFile.name,
                    capabilityGroup,
                    modernSlot,
                    capabilityVersion,
                )
            }
        }
    }
}
