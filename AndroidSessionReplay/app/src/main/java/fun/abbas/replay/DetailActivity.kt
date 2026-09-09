package `fun`.abbas.replay

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import `fun`.abbas.replay.recorder.DemoRecordingBridge

/**
 * Second screen for `screen-navigation` fixtures.
 * Reattaches the shared recorder so Full Snapshots carry `screenId=DetailActivity`.
 */
class DetailActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_detail)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.detailRoot)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        findViewById<TextView>(R.id.detailTitle).text = TITLE
        findViewById<Button>(R.id.btnBackHome).setOnClickListener { finish() }
    }

    override fun onResume() {
        super.onResume()
        DemoRecordingBridge.active?.reattach(this)
    }

    companion object {
        const val TITLE = "Screen: Detail"
    }
}
