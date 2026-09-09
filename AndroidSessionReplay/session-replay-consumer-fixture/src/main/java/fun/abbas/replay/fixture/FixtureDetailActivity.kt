package `fun`.abbas.replay.fixture

import android.os.Bundle
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import `fun`.abbas.replay.recorder.api.SessionReplay

class FixtureDetailActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_fixture_detail)
        findViewById<Button>(R.id.btnBack).setOnClickListener { finish() }
    }

    override fun onResume() {
        super.onResume()
        SessionReplay.setScreen("FixtureDetail")
    }
}
