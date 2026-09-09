package `fun`.abbas.replay.recorder.capture.compose

import android.view.View
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalView
import `fun`.abbas.replay.recorder.api.ReplayComposeCaptureScope
import `fun`.abbas.replay.recorder.api.ReplayComposeDirtyReason
import `fun`.abbas.replay.recorder.api.ReplayComposeInputKind
import `fun`.abbas.replay.recorder.api.ReplayComposeNodeKind
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

internal fun replayCaptureImpl(
    scope: ReplayComposeCaptureScope,
    key: String,
    parentKey: String?,
    kind: ReplayComposeNodeKind,
    privacy: ReplayPrivacyMode,
    text: (() -> CharSequence?)?,
    inputKind: ReplayComposeInputKind,
): Modifier = ReplayCaptureElement(
    scope = scope,
    key = key,
    parentKey = parentKey,
    kind = kind,
    privacy = privacy,
    text = text,
    inputKind = inputKind,
)

internal fun replayLazyListCaptureImpl(
    scope: ReplayComposeCaptureScope,
    key: String,
    parentKey: String?,
    state: LazyListState,
    privacy: ReplayPrivacyMode,
): Modifier = ReplayLazyListCaptureElement(
    scope = scope,
    key = key,
    parentKey = parentKey,
    state = state,
    privacy = privacy,
)

private data class ReplayCaptureElement(
    val scope: ReplayComposeCaptureScope,
    val key: String,
    val parentKey: String?,
    val kind: ReplayComposeNodeKind,
    val privacy: ReplayPrivacyMode,
    val text: (() -> CharSequence?)?,
    val inputKind: ReplayComposeInputKind,
) : ModifierNodeElement<ReplayCaptureNode>() {
    override fun create(): ReplayCaptureNode = ReplayCaptureNode(
        scope = scope,
        key = key,
        parentKey = parentKey,
        kind = kind,
        privacy = privacy,
        text = text,
        inputKind = inputKind,
    )

    override fun update(node: ReplayCaptureNode) {
        node.update(
            scope = scope,
            key = key,
            parentKey = parentKey,
            kind = kind,
            privacy = privacy,
            text = text,
            inputKind = inputKind,
        )
    }
}

private class ReplayCaptureNode(
    scope: ReplayComposeCaptureScope,
    key: String,
    parentKey: String?,
    kind: ReplayComposeNodeKind,
    privacy: ReplayPrivacyMode,
    text: (() -> CharSequence?)?,
    inputKind: ReplayComposeInputKind,
) : Modifier.Node(),
    GlobalPositionAwareModifierNode,
    CompositionLocalConsumerModifierNode {

    private var scope = scope
    private var key = key
    private var parentKey = parentKey
    private var kind = kind
    private var privacy = privacy
    private var text = text
    private var inputKind = inputKind
    private var registeredKey: String? = null
    private var lastHost: Any? = null
    private var lastBounds: ComposeCaptureBounds? = null
    private var lastVisibility: String = "visible"
    private var lastAlpha: Float = 1f

    fun update(
        scope: ReplayComposeCaptureScope,
        key: String,
        parentKey: String?,
        kind: ReplayComposeNodeKind,
        privacy: ReplayPrivacyMode,
        text: (() -> CharSequence?)?,
        inputKind: ReplayComposeInputKind,
    ) {
        val keyChanged = registeredKey != null && registeredKey != key
        if (keyChanged) {
            unregisterOwned(registeredKey!!)
            registeredKey = null
        }
        this.scope = scope
        this.key = key
        this.parentKey = parentKey
        this.kind = kind
        this.privacy = privacy
        this.text = text
        this.inputKind = inputKind
        if (isAttached) {
            // Recomposition may change text/privacy without a new layout pass.
            syncRegistry()
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!isAttached || !scope.isActive) return
        lastHost = resolveComposeHost(currentValueOf(LocalView))
        val bounds = coordinates.boundsInWindow()
        lastBounds = ComposeCaptureBounds(
            left = bounds.left.toDouble(),
            top = bounds.top.toDouble(),
            right = bounds.right.toDouble(),
            bottom = bounds.bottom.toDouble(),
        )
        lastVisibility = if (coordinates.isAttached) "visible" else "gone"
        lastAlpha = 1f
        syncRegistry()
    }

    override fun onDetach() {
        registeredKey?.let { unregisterOwned(it) }
        registeredKey = null
        lastHost = null
        lastBounds = null
        super.onDetach()
    }

    private fun syncRegistry() {
        val registry = scope as? ReplayComposeRegistry ?: return
        val host = lastHost ?: return
        val bounds = lastBounds ?: return
        val ok = registry.register(
            key = key,
            parentKey = parentKey,
            host = host,
            owner = this,
            kind = kind,
            privacy = privacy,
            inputKind = inputKind,
            boundsInWindow = bounds,
            visibility = lastVisibility,
            alpha = lastAlpha,
            textSupplier = text,
        )
        registeredKey = if (ok) key else null
    }

    private fun unregisterOwned(key: String) {
        val registry = scope as? ReplayComposeRegistry
        if (registry != null) {
            registry.unregister(key, owner = this)
        } else {
            scope.unregister(key)
        }
    }
}

private data class ReplayLazyListCaptureElement(
    val scope: ReplayComposeCaptureScope,
    val key: String,
    val parentKey: String?,
    val state: LazyListState,
    val privacy: ReplayPrivacyMode,
) : ModifierNodeElement<ReplayLazyListCaptureNode>() {
    override fun create(): ReplayLazyListCaptureNode = ReplayLazyListCaptureNode(
        scope = scope,
        key = key,
        parentKey = parentKey,
        state = state,
        privacy = privacy,
    )

    override fun update(node: ReplayLazyListCaptureNode) {
        node.update(scope, key, parentKey, state, privacy)
    }
}

private class ReplayLazyListCaptureNode(
    scope: ReplayComposeCaptureScope,
    key: String,
    parentKey: String?,
    state: LazyListState,
    privacy: ReplayPrivacyMode,
) : Modifier.Node(),
    GlobalPositionAwareModifierNode,
    CompositionLocalConsumerModifierNode {

    private var scope = scope
    private var key = key
    private var parentKey = parentKey
    private var state = state
    private var privacy = privacy
    private var registeredKey: String? = null
    private var scrollJob: Job? = null
    private var lastHost: Any? = null
    private var lastBounds: ComposeCaptureBounds? = null
    private var lastVisibility: String = "visible"
    private var lastAlpha: Float = 1f

    fun update(
        scope: ReplayComposeCaptureScope,
        key: String,
        parentKey: String?,
        state: LazyListState,
        privacy: ReplayPrivacyMode,
    ) {
        val keyChanged = registeredKey != null && registeredKey != key
        val stateChanged = this.state !== state
        if (keyChanged) {
            unregisterOwned(registeredKey!!)
            registeredKey = null
        }
        this.scope = scope
        this.key = key
        this.parentKey = parentKey
        this.state = state
        this.privacy = privacy
        if (isAttached) {
            // Privacy / parentKey can change without layout; keep registry in sync.
            syncRegistry()
            if (stateChanged || keyChanged) {
                restartScrollCollector()
            }
        }
    }

    override fun onAttach() {
        super.onAttach()
        restartScrollCollector()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!isAttached || !scope.isActive) return
        lastHost = resolveComposeHost(currentValueOf(LocalView))
        val bounds = coordinates.boundsInWindow()
        lastBounds = ComposeCaptureBounds(
            left = bounds.left.toDouble(),
            top = bounds.top.toDouble(),
            right = bounds.right.toDouble(),
            bottom = bounds.bottom.toDouble(),
        )
        lastVisibility = if (coordinates.isAttached) "visible" else "gone"
        lastAlpha = 1f
        syncRegistry()
    }

    override fun onDetach() {
        scrollJob?.cancel()
        scrollJob = null
        registeredKey?.let { unregisterOwned(it) }
        registeredKey = null
        lastHost = null
        lastBounds = null
        super.onDetach()
    }

    private fun syncRegistry() {
        val registry = scope as? ReplayComposeRegistry ?: return
        val host = lastHost ?: return
        val bounds = lastBounds ?: return
        val ok = registry.register(
            key = key,
            parentKey = parentKey,
            host = host,
            owner = this,
            kind = ReplayComposeNodeKind.LazyList,
            privacy = privacy,
            inputKind = ReplayComposeInputKind.None,
            boundsInWindow = bounds,
            visibility = lastVisibility,
            alpha = lastAlpha,
            textSupplier = null,
        )
        registeredKey = if (ok) key else null
    }

    private fun unregisterOwned(key: String) {
        val registry = scope as? ReplayComposeRegistry
        if (registry != null) {
            registry.unregister(key, owner = this)
        } else {
            scope.unregister(key)
        }
    }

    private fun restartScrollCollector() {
        scrollJob?.cancel()
        if (!isAttached || !scope.isActive) return
        scrollJob = coroutineScope.launch {
            snapshotFlow {
                state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset
            }
                .distinctUntilChanged()
                .collect {
                    scope.markDirty(ReplayComposeDirtyReason.LazyScroll)
                }
        }
    }
}

/**
 * Walks up from [LocalView] to the outermost [AbstractComposeView] (typically ComposeView)
 * so Compose nodes hang under that container in the View Replay tree.
 */
internal fun resolveComposeHost(localView: View): View {
    var current: View? = localView
    var found: View? = null
    while (current != null) {
        if (current is AbstractComposeView) {
            found = current
        }
        current = current.parent as? View
    }
    return found ?: localView
}
