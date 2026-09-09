package `fun`.abbas.replay.recorder

import android.app.Activity
import android.os.Bundle
import android.widget.FrameLayout

/** Minimal host Activity for `:session-replay-core` instrumented whitebox tests. */
class CoreTestActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(FrameLayout(this))
    }
}
