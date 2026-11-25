package `fun`.abbas.replay

import android.os.Bundle
import android.widget.Button
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.ComposeView
import `fun`.abbas.replay.recorder.DemoReplayDestinations

class ComposeControlsActivity : ComposeReplayActivity() {
    override val pageLayout get() = R.layout.activity_compose_controls
    override val outputSubdirectory get() = "compose-controls-v3"
    private val bumpTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bumpTick.intValue = savedInstanceState?.getInt("tick") ?: 0
        findViewById<Button>(R.id.btnBumpComposeText).setOnClickListener {
            bumpTick.intValue++
            session.event("action:bump-compose-text")
        }
        findViewById<ComposeView>(R.id.composeHost).setContent {
            val seed = intent.getBooleanExtra(EXTRA_SEED_SECRETS, false)
            var plain by rememberSaveable { mutableStateOf(if (seed) ComposeDemoSecrets.EDIT_SECRET else "") }
            var password by remember { mutableStateOf(if (seed) ComposeDemoSecrets.PASSWORD_SECRET else "") }
            ComposeControlsDemo(capture, plain, { plain = it }, password, { password = it },
                "${ComposeDemoSecrets.DYNAMIC_PREFIX} ${bumpTick.intValue}")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("tick", bumpTick.intValue)
        super.onSaveInstanceState(outState)
    }

    companion object {
        const val EXTRA_USE_EXTERNAL_FILES = "use_external_files"
        const val EXTRA_REPLAY_SUBDIR = "replay_subdir"
        const val EXTRA_REPLAY_FILE_NAME = "replay_file_name"
        const val EXTRA_SEED_SECRETS = "seed_secrets"
        const val EXTRA_PLAINTEXT_RECORDING = DemoReplayDestinations.EXTRA_PLAINTEXT_RECORDING
    }
}
