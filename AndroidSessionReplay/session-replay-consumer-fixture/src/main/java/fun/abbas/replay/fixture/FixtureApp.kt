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
