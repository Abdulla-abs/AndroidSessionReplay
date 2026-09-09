package `fun`.abbas.replay.recorder.capture.compose

import `fun`.abbas.replay.recorder.api.ReplayComposeCaptureScope
import `fun`.abbas.replay.recorder.api.ReplayComposeDirtyReason
import `fun`.abbas.replay.recorder.api.ReplayComposeInputKind
import `fun`.abbas.replay.recorder.api.ReplayComposeNodeKind
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.capture.PrivacyPolicyResolver
import `fun`.abbas.replay.recorder.capture.PrivacySanitizer
import `fun`.abbas.replay.recorder.capture.ResolvedPrivacy
import `fun`.abbas.replay.recorder.capture.TextCaptureRole
import `fun`.abbas.replay.recorder.capture.TextPrivacyPolicy
import `fun`.abbas.replay.recorder.capture.ViewIdentityMap
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import java.lang.ref.WeakReference

/** Window-space axis-aligned bounds used by the Compose registry. */
data class ComposeCaptureBounds(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
) {
    init {
        require(left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite())
    }
}

/** Content-free rejection reasons for Compose capture registration. */
enum class ReplayComposeRejectReason {
    DuplicateKey,
    HostConflict,
}

/**
 * Per-session Compose node registry. Main-thread only.
 *
 * Holds only structural metadata and optional text suppliers; never keeps
 * LayoutCoordinates, Composable instances, or Activity references after [clear].
 */
class ReplayComposeRegistry(
    private val identityMap: ViewIdentityMap,
    private val textPolicy: TextPrivacyPolicy,
    private val onDirty: (ReplayComposeDirtyReason) -> Unit = {},
    private val onRejected: (ReplayComposeRejectReason) -> Unit = {},
) : ReplayComposeCaptureScope {
    private val nodes = LinkedHashMap<String, ComposeNodeRecord>()
    /** Nodes whose [ComposeNodeRecord.parentKey] is not yet registered. */
    private val orphans = LinkedHashMap<String, ComposeNodeRecord>()
    private var active = true
    private var dirtyRevision = 0L
    private var nextOrder = 0L

    override val isActive: Boolean get() = active

    override fun markDirty(reason: ReplayComposeDirtyReason) {
        if (!active) return
        dirtyRevision++
        onDirty(reason)
    }

    override fun unregister(key: String) {
        unregister(key, owner = null)
    }

    /**
     * Unregisters [key] when [owner] is null or matches the recorded owner.
     * Prevents a conflicting node from clearing another marker's registration.
     */
    fun unregister(key: String, owner: Any?) {
        val record = nodes[key] ?: orphans[key] ?: return
        val currentOwner = record.owner.get()
        if (owner != null && currentOwner != null && currentOwner !== owner) {
            return
        }
        val removed = nodes.remove(key) != null || orphans.remove(key) != null
        if (removed) {
            // Drop dependents that pointed at this key back to orphan staging, or remove them.
            restageChildrenOf(key)
            markDirty(ReplayComposeDirtyReason.Structure)
        }
    }

    /**
     * Registers or updates a marked Compose node.
     * @param owner stable identity of the Modifier.Node instance; duplicate keys from a
     * different owner are rejected with a content-free diagnostic.
     * @return false when the node is rejected (unsafe key, cycle, blocked ancestor,
     * host conflict, or duplicate-key conflict).
     */
    fun register(
        key: String,
        parentKey: String?,
        host: Any,
        owner: Any,
        kind: ReplayComposeNodeKind,
        privacy: ReplayPrivacyMode,
        inputKind: ReplayComposeInputKind,
        boundsInWindow: ComposeCaptureBounds,
        visibility: String,
        alpha: Float,
        textSupplier: (() -> CharSequence?)?,
    ): Boolean {
        if (!active) return false
        if (!ReplayComposeKeys.isSafe(key)) return false
        if (parentKey != null && !ReplayComposeKeys.isSafe(parentKey)) return false
        if (wouldCreateCycle(key, parentKey)) return false
        if (isUnderBlockedAncestor(parentKey)) return false

        val existing = nodes[key] ?: orphans[key]
        if (existing != null) {
            val existingOwner = existing.owner.get()
            if (existingOwner != null && existingOwner !== owner) {
                onRejected(ReplayComposeRejectReason.DuplicateKey)
                return false
            }
            val existingHost = existing.host.get()
            if (existingHost != null && existingHost !== host) {
                onRejected(ReplayComposeRejectReason.HostConflict)
                return false
            }
        }

        val id = existing?.id ?: identityMap.allocateId()
        val order = existing?.order ?: nextOrder++
        val record = ComposeNodeRecord(
            id = id,
            key = key,
            parentKey = parentKey,
            host = WeakReference(host),
            owner = WeakReference(owner),
            kind = kind,
            privacy = privacy,
            inputKind = inputKind,
            left = boundsInWindow.left,
            top = boundsInWindow.top,
            right = boundsInWindow.right,
            bottom = boundsInWindow.bottom,
            visibility = visibility,
            alpha = alpha.toDouble().coerceIn(0.0, 1.0),
            textSupplier = textSupplier,
            order = order,
        )

        val parentMissing = parentKey != null && parentKey !in nodes
        if (parentMissing) {
            nodes.remove(key)
            orphans[key] = record
            // Keep the subtree out of capture until the ancestor chain is restored;
            // otherwise descendants would emit as roots without Mask/Block inheritance.
            restageChildrenOf(key)
            markDirty(ReplayComposeDirtyReason.Structure)
            return true
        }

        orphans.remove(key)
        val wasAttached = nodes.containsKey(key)
        nodes[key] = record
        markDirty(
            when {
                !wasAttached -> ReplayComposeDirtyReason.Structure
                existing != null && existing.privacy != privacy -> ReplayComposeDirtyReason.Privacy
                existing != null &&
                    (existing.kind != kind || existing.parentKey != parentKey) -> {
                    ReplayComposeDirtyReason.Structure
                }
                else -> ReplayComposeDirtyReason.Bounds
            },
        )
        promoteOrphansWaitingFor(key)
        return true
    }

    fun dirtyRevision(): Long = dirtyRevision

    fun clear() {
        active = false
        nodes.clear()
        orphans.clear()
        dirtyRevision++
    }

    /** Content-agnostic fingerprint of sanitized Compose nodes for the given host. */
    fun signatureForHost(host: Any): Long {
        var hash = 1L
        fun mix(value: Long) {
            hash = 31L * hash + value
        }
        for (record in nodes.values) {
            if (record.host.get() !== host) continue
            if (isUnderBlockedAncestor(record.parentKey)) continue
            val resolved = resolvePrivacy(record)
            val content = sanitize(record, resolved)
            mix(record.id)
            mix((record.parentKey?.hashCode() ?: 0).toLong())
            mix(resolved.mode.ordinal.toLong())
            mix(if (resolved.isPassword) 1L else 0L)
            mix(record.visibility.hashCode().toLong())
            mix(java.lang.Double.doubleToLongBits(record.alpha))
            mix(java.lang.Double.doubleToLongBits(record.left))
            mix(java.lang.Double.doubleToLongBits(record.top))
            mix(java.lang.Double.doubleToLongBits(record.right))
            mix(java.lang.Double.doubleToLongBits(record.bottom))
            mix(content.type.hashCode().toLong())
            mix((content.text?.hashCode() ?: 0).toLong())
            if (!content.traverseChildren) {
                mix(0L)
            }
        }
        return hash
    }

    /**
     * Emits sanitized Compose [ReplayNode]s under [host], converting window
     * bounds into decor-relative source coordinates.
     */
    fun captureUnderHost(
        host: Any,
        hostNodeId: Long,
        decorOriginX: Double,
        decorOriginY: Double,
    ): List<ReplayNode> {
        val hostNodes = nodes.values
            .filter { it.host.get() === host }
            .sortedBy { it.order }
        if (hostNodes.isEmpty()) return emptyList()

        val emitted = ArrayList<ReplayNode>(hostNodes.size)
        val originX = decorOriginX
        val originY = decorOriginY

        fun emit(record: ComposeNodeRecord, parentId: Long) {
            if (isUnderBlockedAncestor(record.parentKey)) return

            val resolved = resolvePrivacy(record)
            val content = sanitize(record, resolved)
            val geometry = geometryOf(record, originX, originY) ?: return
            if (!geometry.emittable) return

            val childRecords = hostNodes.filter { it.parentKey == record.key }.sortedBy { it.order }
            val emittableChildren = if (!content.traverseChildren) {
                emptyList()
            } else {
                childRecords.filter { child ->
                    !isUnderBlockedAncestor(child.parentKey) &&
                        geometryOf(child, originX, originY)?.emittable == true
                }
            }

            emitted += ReplayNode(
                id = record.id,
                parentId = parentId,
                type = content.type,
                left = geometry.left,
                top = geometry.top,
                right = geometry.right,
                bottom = geometry.bottom,
                visibility = record.visibility,
                alpha = record.alpha,
                text = content.text,
                children = emittableChildren.map { it.id },
                resourceId = content.resourceId,
            )

            for (child in emittableChildren) {
                emit(child, record.id)
            }
        }

        for (candidate in hostNodes) {
            // Only true roots (no parentKey). Nodes whose parent is missing must not
            // be promoted to host roots — that would drop Mask/Block inheritance.
            if (candidate.parentKey != null) continue
            emit(candidate, hostNodeId)
        }
        return emitted
    }

    fun hasNodesForHost(host: Any): Boolean =
        nodes.values.any { it.host.get() === host }

    /** Test/helper: stable id assigned to [key], or null. */
    fun idOf(key: String): Long? = nodes[key]?.id ?: orphans[key]?.id

    /** Test/helper: whether [key] is currently registered (attached to a parent or root). */
    fun contains(key: String): Boolean = key in nodes

    /** Test/helper: whether [key] is waiting for its parent. */
    fun isOrphan(key: String): Boolean = key in orphans

    /** Test/helper: number of attached registrations (excludes orphans). */
    fun size(): Int = nodes.size

    /** Test/helper: number of staged orphans. */
    fun orphanCount(): Int = orphans.size

    private fun promoteOrphansWaitingFor(parentKey: String) {
        val waiting = orphans.entries.filter { it.value.parentKey == parentKey }
        if (waiting.isEmpty()) return
        for ((childKey, record) in waiting) {
            if (isUnderBlockedAncestor(record.parentKey) || wouldCreateCycle(childKey, record.parentKey)) {
                orphans.remove(childKey)
                continue
            }
            orphans.remove(childKey)
            nodes[childKey] = record
            markDirty(ReplayComposeDirtyReason.Structure)
            promoteOrphansWaitingFor(childKey)
        }
    }

    private fun restageChildrenOf(removedKey: String) {
        val dependents = nodes.values.filter { it.parentKey == removedKey }
        for (child in dependents) {
            nodes.remove(child.key)
            orphans[child.key] = child
            restageChildrenOf(child.key)
        }
    }

    private fun resolvePrivacy(record: ComposeNodeRecord): ResolvedPrivacy {
        val ancestors = ArrayList<ComposeNodeRecord>()
        var cursor = record.parentKey
        val visited = HashSet<String>()
        while (cursor != null && cursor !in visited) {
            visited += cursor
            val parent = nodes[cursor] ?: break
            ancestors += parent
            cursor = parent.parentKey
        }
        ancestors.reverse()

        var inherited = ReplayPrivacyMode.Default
        for (ancestor in ancestors) {
            val resolved = ResolvedPrivacy(
                mode = PrivacyPolicyResolver.combine(ancestor.privacy, inherited),
                isPassword = false,
            )
            inherited = PrivacyPolicyResolver.childInherited(resolved)
            if (inherited == ReplayPrivacyMode.Block) break
        }

        val mode = PrivacyPolicyResolver.combine(record.privacy, inherited)
        val role = record.kind.toTextRole(record.inputKind)
        return ResolvedPrivacy(
            mode = mode,
            isPassword = role == TextCaptureRole.Password,
        )
    }

    private fun sanitize(
        record: ComposeNodeRecord,
        resolved: ResolvedPrivacy,
    ): SanitizedComposeContent {
        if (resolved.mode == ReplayPrivacyMode.Block) {
            return SanitizedComposeContent(
                type = PrivacySanitizer.BLOCKED_TYPE,
                text = null,
                resourceId = null,
                traverseChildren = false,
            )
        }
        val role = record.kind.toTextRole(record.inputKind)
        val effectiveRole = if (resolved.isPassword) TextCaptureRole.Password else role
        val text = textPolicy.textForSupplier(
            role = effectiveRole,
            mode = resolved.mode,
            supplier = record.textSupplier,
        )
        return SanitizedComposeContent(
            type = record.kind.toStructuralType(resolved.mode),
            text = text,
            resourceId = null,
            traverseChildren = true,
        )
    }

    private fun isUnderBlockedAncestor(parentKey: String?): Boolean {
        var cursor = parentKey
        val visited = HashSet<String>()
        while (cursor != null && cursor !in visited) {
            visited += cursor
            val parent = nodes[cursor] ?: return false
            if (parent.privacy == ReplayPrivacyMode.Block) return true
            cursor = parent.parentKey
        }
        return false
    }

    private fun wouldCreateCycle(key: String, parentKey: String?): Boolean {
        if (parentKey == null) return false
        if (parentKey == key) return true
        var cursor: String? = parentKey
        val visited = HashSet<String>()
        while (cursor != null && cursor !in visited) {
            if (cursor == key) return true
            visited += cursor
            cursor = nodes[cursor]?.parentKey ?: orphans[cursor]?.parentKey
        }
        return false
    }

    private fun geometryOf(
        record: ComposeNodeRecord,
        originX: Double,
        originY: Double,
    ): NodeGeometry? {
        val left = record.left - originX
        val top = record.top - originY
        val right = record.right - originX
        val bottom = record.bottom - originY
        if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) {
            return null
        }
        if (right < left || bottom < top) return null
        val emittable = record.visibility != "gone" && right > left && bottom > top
        return NodeGeometry(left, top, right, bottom, emittable)
    }

    private class ComposeNodeRecord(
        val id: Long,
        val key: String,
        val parentKey: String?,
        val host: WeakReference<Any>,
        val owner: WeakReference<Any>,
        val kind: ReplayComposeNodeKind,
        val privacy: ReplayPrivacyMode,
        val inputKind: ReplayComposeInputKind,
        var left: Double,
        var top: Double,
        var right: Double,
        var bottom: Double,
        var visibility: String,
        var alpha: Double,
        val textSupplier: (() -> CharSequence?)?,
        val order: Long,
    )

    private data class SanitizedComposeContent(
        val type: String,
        val text: String?,
        val resourceId: String?,
        val traverseChildren: Boolean,
    )

    private data class NodeGeometry(
        val left: Double,
        val top: Double,
        val right: Double,
        val bottom: Double,
        val emittable: Boolean,
    )
}
