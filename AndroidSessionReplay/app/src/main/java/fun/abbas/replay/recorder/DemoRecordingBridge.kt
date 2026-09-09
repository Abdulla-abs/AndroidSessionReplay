package `fun`.abbas.replay.recorder

/**
 * Demo-app bridge so MainActivity / DetailActivity can share one active recorder
 * across in-process Activity navigation while a fixture is recording.
 */
object DemoRecordingBridge {
    @Volatile
    var active: DefaultReplayRecorder? = null
}
