package `fun`.abbas.replay

import android.app.Application
import android.content.Context
import `fun`.abbas.replay.recorder.DemoPortableKeySession
import `fun`.abbas.replay.recorder.DemoReplayArtifacts
import `fun`.abbas.replay.recorder.SessionReplayCoreBootstrap
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import java.io.File

/**
 * Demo process scope. Holds the portable-key session across Activity recreation
 * (rotation, dark mode, etc.) so an already-written `.replay.enc` can still export PAK.
 *
 * Recording is owned by [SessionReplay] (process-scoped). Activities must not create
 * their own [fun.abbas.replay.recorder.DefaultReplayRecorder] for the main Demo path.
 */
class DemoApp : Application() {
    val portableKeySession = DemoPortableKeySession()
    val replayArtifacts = DemoReplayArtifacts()

    override fun onCreate() {
        super.onCreate()
        SessionReplayCoreBootstrap.ensureLoaded()
        SessionReplay.initialize(
            application = this,
            config = SessionReplayConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 1_000L,
                outputDirectory = File(cacheDir, "replays").also { it.mkdirs() },
            ),
        )
    }
}

fun Context.demoPortableKeySession(): DemoPortableKeySession =
    (applicationContext as DemoApp).portableKeySession

fun Context.demoReplayArtifacts(): DemoReplayArtifacts =
    (applicationContext as DemoApp).replayArtifacts
