package `fun`.abbas.session_replay_player

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import `fun`.abbas.session_replay_player.ui.ReplayPlayerScreen

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        title = "Session Replay Player",
    ) {
        MaterialTheme(colorScheme = darkColorScheme()) {
            ReplayPlayerScreen()
        }
    }
}
