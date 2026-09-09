package `fun`.abbas.replay.fixture

import android.app.Application
import `fun`.abbas.replay.recorder.SessionReplayCoreBootstrap
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import java.io.File

class FixtureApp : Application() {
    override fun onCreate() {
        super.onCreate()
        SessionReplayCoreBootstrap.ensureLoaded()
        // R8 smoke: consumer-rules must keep the Compose modifier JVM facade even when
        // this app does not call Modifier.replayCapture at compile time.
        Class.forName("fun.abbas.replay.recorder.api.ReplayComposeModifiersKt")
        SessionReplay.initialize(
            application = this,
            config = SessionReplayConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 1_000L,
                outputDirectory = File(cacheDir, "fixture-replays").also { it.mkdirs() },
            ),
        )
    }
}
