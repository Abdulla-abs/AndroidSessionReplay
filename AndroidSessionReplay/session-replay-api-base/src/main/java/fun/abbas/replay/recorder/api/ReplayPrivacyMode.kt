package `fun`.abbas.replay.recorder.api

/**
 * Per-view privacy mode for structured View capture.
 *
 * Modes are stored only under [fun.abbas.replay.recorder.apibase.R.id.replay_privacy_mode];
 * the generic [android.view.View.getTag] is never consulted.
 */
enum class ReplayPrivacyMode {
    /** Use Recorder default policy for this node. */
    Default,

    /** Keep structure; force fixed placeholder / empty text; no image resources. */
    Mask,

    /** Allow non-password text; passwords remain forced mask. */
    Unmask,

    /** Emit a content-free placeholder node and do not traverse children. */
    Block,
}
