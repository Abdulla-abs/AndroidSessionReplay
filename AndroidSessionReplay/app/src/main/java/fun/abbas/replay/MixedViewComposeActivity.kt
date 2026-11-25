package `fun`.abbas.replay

import android.os.Bundle
import android.widget.TextView
import androidx.compose.ui.platform.ComposeView
import `fun`.abbas.replay.recorder.DemoReplayDestinations
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.api.setReplayPrivacy

class MixedViewComposeActivity : ComposeReplayActivity() {
    override val pageLayout get() = R.layout.activity_mixed_view_compose
    override val outputSubdirectory get() = "mixed-view-compose-v3"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        findViewById<TextView>(R.id.viewSidePublic).setReplayPrivacy(ReplayPrivacyMode.Unmask)
        findViewById<ComposeView>(R.id.composeHost).setContent { MixedComposeSection(capture) }
    }

    companion object {
        const val EXTRA_USE_EXTERNAL_FILES = "use_external_files"
        const val EXTRA_REPLAY_SUBDIR = "replay_subdir"
        const val EXTRA_REPLAY_FILE_NAME = "replay_file_name"
        const val EXTRA_PLAINTEXT_RECORDING = DemoReplayDestinations.EXTRA_PLAINTEXT_RECORDING
    }
}
