package `fun`.abbas.replay.recorder.writer.protobuf

import `fun`.abbas.replay.protocol.ProtoWireException
import `fun`.abbas.replay.protocol.ResourceContentHash
import `fun`.abbas.replay.recorder.writer.ReplaySha256
import `fun`.abbas.replay.recorder.writer.model.ReplayResource

/**
 * Writer/reader helpers for file-level RESOURCE chunk deduplication.
 */
internal object ProtoResourceDeduper {

    sealed class WritePlan {
        data class Full(val resource: ReplayResource) : WritePlan()
        /** Metadata-only chunk; [resource.data] is null, sha256/byteSize retained. */
        data class Alias(val resource: ReplayResource) : WritePlan()
        data object Skip : WritePlan()
    }

    fun planWrite(
        resource: ReplayResource,
        bytesByHash: HashMap<String, ByteArray>,
        writtenIds: MutableSet<String>,
    ): WritePlan {
        if (!writtenIds.add(resource.id)) {
            return WritePlan.Skip
        }
        val bytes = ResourceContentHash.decodeBase64OrNull(resource.data)
            ?: ByteArray(0)
        val sha = resource.sha256?.takeIf { ReplaySha256.isValidHex(it) }?.lowercase()
            ?: ResourceContentHash.sha256Hex(bytes)

        return if (ResourceContentHash.registerOrSkip(sha, bytes, bytesByHash)) {
            WritePlan.Full(resource)
        } else {
            WritePlan.Alias(resource.copy(sha256 = sha, data = null))
        }
    }

    /** @return true when a chunk should be written (full or alias). */
    fun shouldWrite(
        resource: ReplayResource,
        bytesByHash: HashMap<String, ByteArray>,
        writtenIds: MutableSet<String> = HashSet(),
    ): Boolean = planWrite(resource, bytesByHash, writtenIds) !is WritePlan.Skip

    fun contentSha256Hex(resource: ReplayResource): String {
        val bytes = ResourceContentHash.decodeBase64OrNull(resource.data) ?: ByteArray(0)
        return resource.sha256?.takeIf { ReplaySha256.isValidHex(it) }
            ?: ResourceContentHash.sha256Hex(bytes)
    }

    fun verifyAndIndex(
        resource: ReplayResource,
        resourcesByHash: HashMap<String, ReplayResource>,
    ): ReplayResource {
        // Alias chunks omit `data` but keep byteSize > 0 + sha256.
        // Format v1 also allows data=null with byteSize=0 (no payload).
        if (resource.data == null && resource.byteSize > 0L) {
            val sha = resource.sha256
                ?: throw ProtoWireException.InvalidChunk(
                    "resource ${resource.id} alias is missing sha256",
                )
            val prior = resourcesByHash[sha.lowercase()]
                ?: throw ProtoWireException.InvalidChunk(
                    "resource ${resource.id} alias sha256 has no prior payload",
                )
            require(prior.byteSize == resource.byteSize) {
                "resource ${resource.id} alias byteSize mismatch"
            }
            val hydrated = resource.copy(data = prior.data, sha256 = resource.sha256)
            resourcesByHash[sha.lowercase()] = hydrated
            return hydrated
        }

        if (resource.data == null) {
            return resource
        }

        val bytes = ResourceContentHash.decodeBase64OrNull(resource.data)
            ?: throw ProtoWireException.InvalidChunk(
                "resource ${resource.id} data is not valid Base64",
            )
        val actualSha = ResourceContentHash.sha256Hex(bytes)
        val declared = resource.sha256
        if (declared != null && !ReplaySha256.matches(declared, actualSha)) {
            throw ProtoWireException.InvalidChunk(
                "resource ${resource.id} sha256 mismatch",
            )
        }
        val previous = resourcesByHash[actualSha]
        if (previous != null) {
            val prevBytes = ResourceContentHash.decodeBase64OrNull(previous.data) ?: ByteArray(0)
            require(prevBytes.contentEquals(bytes)) {
                "resource SHA-256 collision"
            }
        } else {
            resourcesByHash[actualSha] = resource
        }
        return resource
    }
}
