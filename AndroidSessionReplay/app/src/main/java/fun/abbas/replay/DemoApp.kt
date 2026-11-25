package `fun`.abbas.replay

import android.app.Application
import android.content.Context
import `fun`.abbas.replay.recorder.DemoPortableKeySession
import `fun`.abbas.replay.recorder.DemoReplayArtifacts
import `fun`.abbas.replay.recorder.SessionReplayCoreBootstrap
import `fun`.abbas.replay.recorder.api.ReplayEncoding
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.ReplayImageMode
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import java.io.File

/**
 * Process scope for independent native VSC3, Glide, and historical demo sessions.
 * Native home/detail recording uses [nativeReplay]. The old facade remains initialized
 * for performance comparisons and debug-only historical fixtures. Compose pages share VSC3.
 */
class DemoApp : Application() {
    val portableKeySession = DemoPortableKeySession()
    val replayArtifacts = DemoReplayArtifacts()
    val glideReplayArtifacts = DemoReplayArtifacts()
    val nativeReplay by lazy { NativeReplaySession(this) }
    val composeCapture = `fun`.abbas.replay.compose.VisualComposeCapture()

    override fun onCreate() {
        super.onCreate()
        SessionReplayCoreBootstrap.ensureLoaded()
        SessionReplay.initialize(
            application = this,
            config = SessionReplayConfig(
                sampleIntervalMs = 100L,
                fullSnapshotIntervalMs = 1_000L,
                outputDirectory = File(cacheDir, "replays").also { it.mkdirs() },
                encoding = ReplayEncoding.PROTOBUF_V1,
                imageMode = ReplayImageMode.CAPTURE,
            ),
        )
    }
}

fun Context.demoPortableKeySession(): DemoPortableKeySession =
    (applicationContext as DemoApp).portableKeySession

fun Context.demoReplayArtifacts(): DemoReplayArtifacts =
    (applicationContext as DemoApp).replayArtifacts
