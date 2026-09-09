package `fun`.abbas.replay.recorder.api

/** Structural kind for an explicitly marked Compose capture node. */
enum class ReplayComposeNodeKind {
    Container,
    Text,
    Button,
    Input,
    Image,
    LazyList,
    Custom,
}

/** Input classification for [ReplayComposeNodeKind.Input] nodes. */
enum class ReplayComposeInputKind {
    None,
    PlainText,
    Password,
}

/** Reasons a Compose registry marks the session dirty for the next OnPreDraw sample. */
enum class ReplayComposeDirtyReason {
    Structure,
    Bounds,
    Text,
    Privacy,
    LazyScroll,
    HostLifecycle,
}
