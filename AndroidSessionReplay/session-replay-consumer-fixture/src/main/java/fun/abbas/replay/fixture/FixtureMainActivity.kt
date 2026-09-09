package `fun`.abbas.replay.fixture

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplaySession
import `fun`.abbas.replay.recorder.api.ReplayStartResult
import `fun`.abbas.replay.recorder.api.ReplayStopResult
import `fun`.abbas.replay.recorder.api.SessionReplay
import java.io.File

/**
 * Minimal host that only uses the public SessionReplay facade.
 * Must not reference DefaultReplayRecorder, WindowRegistry, or Demo bridges.
 */
class FixtureMainActivity : AppCompatActivity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_fixture_main)
        status = findViewById(R.id.status)

        findViewById<Button>(R.id.btnStart).setOnClickListener {
            val dir = File(cacheDir, "fixture-replays").also { it.mkdirs() }
            SessionReplay.setScreen("FixtureMain")
            SessionReplay.start(
                output = ReplayOutput(dir, "consumer-fixture.replay"),
                session = ReplaySession(screenName = "FixtureMain", fileName = "consumer-fixture.replay"),
            ) { result ->
                status.text = when (result) {
                    is ReplayStartResult.Success -> "Recording"
                    is ReplayStartResult.Failure -> "Start failed: ${result.error.message}"
                }
            }
        }

        findViewById<Button>(R.id.btnStop).setOnClickListener {
            SessionReplay.stop { result ->
                status.text = when (result) {
                    is ReplayStopResult.Success -> "Stopped → ${result.file.file.name}"
                    is ReplayStopResult.Failure -> "Stop failed: ${result.error.message}"
                }
            }
        }

        findViewById<Button>(R.id.btnOpenDetail).setOnClickListener {
            startActivity(Intent(this, FixtureDetailActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        SessionReplay.setScreen("FixtureMain")
    }
}
