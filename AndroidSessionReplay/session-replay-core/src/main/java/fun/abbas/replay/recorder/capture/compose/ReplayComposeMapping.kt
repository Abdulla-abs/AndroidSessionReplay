package `fun`.abbas.replay.recorder.capture.compose

import `fun`.abbas.replay.recorder.api.ReplayComposeInputKind
import `fun`.abbas.replay.recorder.api.ReplayComposeNodeKind
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.capture.PrivacySanitizer
import `fun`.abbas.replay.recorder.capture.TextCaptureRole

internal fun ReplayComposeNodeKind.toTextRole(
    inputKind: ReplayComposeInputKind,
): TextCaptureRole = when (this) {
    ReplayComposeNodeKind.Text,
    ReplayComposeNodeKind.Button,
    -> TextCaptureRole.Label

    ReplayComposeNodeKind.Input -> when (inputKind) {
        ReplayComposeInputKind.Password -> TextCaptureRole.Password
        ReplayComposeInputKind.PlainText,
        ReplayComposeInputKind.None,
        -> TextCaptureRole.PlainInput
    }

    ReplayComposeNodeKind.Container,
    ReplayComposeNodeKind.Image,
    ReplayComposeNodeKind.LazyList,
    ReplayComposeNodeKind.Custom,
    -> TextCaptureRole.None
}

internal fun ReplayComposeNodeKind.toStructuralType(
    mode: ReplayPrivacyMode,
): String {
    if (mode == ReplayPrivacyMode.Block) return PrivacySanitizer.BLOCKED_TYPE
    return when (this) {
        ReplayComposeNodeKind.Container -> "container"
        ReplayComposeNodeKind.Text -> "text"
        ReplayComposeNodeKind.Button -> "button"
        ReplayComposeNodeKind.Input -> "editText"
        ReplayComposeNodeKind.Image -> "image"
        ReplayComposeNodeKind.LazyList -> "recyclerView"
        ReplayComposeNodeKind.Custom -> "view"
    }
}
