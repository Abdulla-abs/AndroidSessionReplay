package `fun`.abbas.replay

import android.app.Application
import android.content.Context
import `fun`.abbas.replay.recorder.DemoPortableKeySession
import `fun`.abbas.replay.recorder.DemoReplayArtifacts

/**
 * Demo process scope. Holds the portable-key session across Activity recreation
 * (rotation, dark mode, etc.) so an already-written `.replay.enc` can still export PAK.
 *
 * Destroy happens only on new recording [DemoPortableKeySession.begin], explicit clear,
 * or process death — never on Activity [android.app.Activity.onDestroy].
 *
 * [replayArtifacts] remembers the last finished file path for Save as… / Share…
 * (release APKs cannot `run-as` into private cache).
 */
class DemoApp : Application() {
    val portableKeySession = DemoPortableKeySession()
    val replayArtifacts = DemoReplayArtifacts()
}

fun Context.demoPortableKeySession(): DemoPortableKeySession =
    (applicationContext as DemoApp).portableKeySession

fun Context.demoReplayArtifacts(): DemoReplayArtifacts =
    (applicationContext as DemoApp).replayArtifacts
