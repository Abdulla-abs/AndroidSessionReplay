package `fun`.abbas.replay.recorder.api

/**
 * ImageView appearance observation; does not intercept image loader requests.
 * Configured at initialization, with the same supported views/drawables and privacy
 * restrictions as pixel capture. Popup roots without a Window are not observed.
 *
 * OBSERVE_ONLY and CAPTURE emit best-effort `imageAppearanceChanged` events with
 * `windowId`, `nodeId` and `change`: `appeared`, `changed`, `cleared`, or `unavailable`.
 * Unavailable includes removed/hidden/unsupported/protected content; it does not
 * report a load failure. Events contain no URLs, drawable contents or pixel data.
 * Observation uses the existing image polling cadence (250 ms while drawing,
 * 1 s while idle), so intermediate changes between polls may be missed.
 */
enum class ReplayImageMode {
    /** No image-specific observation or pixel sampling. */
    OFF,
    /** Record appearance changes without allocating or storing image pixels. */
    OBSERVE_ONLY,
    /** Observe appearance changes and sample supported image pixels. */
    CAPTURE,
}
