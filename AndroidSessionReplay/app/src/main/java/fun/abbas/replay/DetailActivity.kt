package `fun`.abbas.replay

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.view.MotionEvent

/**
 * Second screen for `screen-navigation` fixtures.
 * Shares the process-owned VSC3 session with the native home screen.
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
        findViewById<Button>(R.id.btnBackHome).setOnClickListener {
            (application as DemoApp).nativeReplay.event("action:back-home")
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        (application as DemoApp).nativeReplay.show(this)
    }

    override fun onStop() {
        (application as DemoApp).nativeReplay.hide(this)
        super.onStop()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        (application as DemoApp).nativeReplay.recordTouch(event)
        return super.dispatchTouchEvent(event)
    }

    companion object {
        const val TITLE = "Screen: Detail"
    }
}
