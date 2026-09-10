package `fun`.abbas.replay.legacy.smoke

import android.app.Application
import `fun`.abbas.replay.recorder.SessionReplayCoreBootstrap
import `fun`.abbas.replay.recorder.api.PendingReplayRecoveryResult
import `fun`.abbas.replay.recorder.api.SessionReplay
import `fun`.abbas.replay.recorder.api.SessionReplayConfig
import java.io.File
import java.util.concurrent.atomic.AtomicReference

class LegacySmokeApp : Application() {
    /** Canonical API 19 output dir: filesDir/replays (not cacheDir). */
    val replayDirectory: File by lazy {
        File(filesDir, "replays").also { it.mkdirs() }
    }

    private val lastRecovery = AtomicReference<List<PendingReplayRecoveryResult>>(emptyList())

    override fun onCreate() {
        super.onCreate()
        SessionReplayCoreBootstrap.ensureLoaded()
        SessionReplay.initialize(
            application = this,
            config = SessionReplayConfig(
                outputDirectory = replayDirectory,
            ),
        )
        // Process-death / corrupt-temp recovery must run against filesDir, not cache.
        scheduleRecovery()
    }

    fun scheduleRecovery(onComplete: ((List<PendingReplayRecoveryResult>) -> Unit)? = null) {
        SessionReplay.scheduleRecoverPending(replayDirectory) { results ->
            lastRecovery.set(results)
            onComplete?.invoke(results)
        }
    }

    fun lastRecoveryResults(): List<PendingReplayRecoveryResult> = lastRecovery.get()
}
