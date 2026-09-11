package `fun`.abbas.session_replay_player.ui

/**
 * Stable semantics tags for Compose UI automation.
 * Keep values short and stable — tests depend on them.
 */
object PlayerUiTags {
    const val OPEN = "player.open"
    const val PLAY = "player.play"
    const val PAUSE = "player.pause"
    const val STOP = "player.stop"
    const val PREV_FRAME = "player.prevFrame"
    const val NEXT_FRAME = "player.nextFrame"
    const val SPEED = "player.speed"
    const val SPEED_OPTION_PREFIX = "player.speed."
    const val FRAME_STATUS = "player.frameStatus"
    const val APP_BACKGROUND = "player.appBackground"
    const val SOURCE_NAME = "player.sourceName"
    const val PROTECTION_STATUS = "player.protectionStatus"
    const val PORTABLE_KEY_FIELD = "player.portableKey.field"
    const val PORTABLE_KEY_CONFIRM = "player.portableKey.confirm"
    const val PORTABLE_KEY_CANCEL = "player.portableKey.cancel"
    const val RECOVERY_BANNER = "player.recoveryBanner"
    const val RECOVERY_DISMISS = "player.recoveryDismiss"
    const val SKIPPED_INVALID_BANNER = "player.skippedInvalidBanner"
    const val CANVAS = "player.canvas"
    const val TIMELINE = "player.timeline"
    const val TIMELINE_POSITION = "player.timeline.position"
    const val TIMELINE_DURATION = "player.timeline.duration"
    const val TIMELINE_LEGEND = "player.timeline.legend"
    const val ANALYSIS_PANEL = "player.analysis"
    const val INSPECTOR = "player.inspector"
    const val INSPECTOR_ID = "player.inspector.id"
    const val INSPECTOR_TYPE = "player.inspector.type"
    const val INSPECTOR_TEXT = "player.inspector.text"
    const val INSPECTOR_FRAME = "player.inspector.frame"
    const val INSPECTOR_FIRST_SEEN = "player.inspector.firstSeen"
    const val INSPECTOR_LAST_SEEN = "player.inspector.lastSeen"
    const val COPY_FRAME_JSON = "player.copyFrameJson"
    const val EVENT_LIST = "player.eventList"
    const val EVENT_ROW_PREFIX = "player.event."

    fun speedOption(speed: Float): String = SPEED_OPTION_PREFIX + formatSpeedTag(speed)

    fun eventRow(index: Int): String = EVENT_ROW_PREFIX + index

    private fun formatSpeedTag(speed: Float): String =
        if (speed == speed.toLong().toFloat()) {
            "${speed.toLong()}x"
        } else {
            "${speed}x"
        }
}
