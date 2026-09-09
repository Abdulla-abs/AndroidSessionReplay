package `fun`.abbas.replay.recorder.api

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import `fun`.abbas.replay.recorder.capture.compose.replayCaptureImpl
import `fun`.abbas.replay.recorder.capture.compose.replayLazyListCaptureImpl

/**
 * Marks this layout node for structured Compose capture within [scope].
 * Only explicitly marked nodes enter the Replay tree.
 */
fun Modifier.replayCapture(
    scope: ReplayComposeCaptureScope,
    key: String,
    parentKey: String? = null,
    kind: ReplayComposeNodeKind,
    privacy: ReplayPrivacyMode = ReplayPrivacyMode.Default,
    text: (() -> CharSequence?)? = null,
    inputKind: ReplayComposeInputKind = ReplayComposeInputKind.None,
): Modifier = this.then(
    replayCaptureImpl(
        scope = scope,
        key = key,
        parentKey = parentKey,
        kind = kind,
        privacy = privacy,
        text = text,
        inputKind = inputKind,
    ),
)

/**
 * Marks a Lazy list for structured capture and scroll Dirty Hints.
 * Visible item nodes must still call [replayCapture] with stable item keys.
 */
fun Modifier.replayLazyListCapture(
    scope: ReplayComposeCaptureScope,
    key: String,
    parentKey: String? = null,
    state: LazyListState,
    privacy: ReplayPrivacyMode = ReplayPrivacyMode.Default,
): Modifier = this.then(
    replayLazyListCaptureImpl(
        scope = scope,
        key = key,
        parentKey = parentKey,
        state = state,
        privacy = privacy,
    ),
)
