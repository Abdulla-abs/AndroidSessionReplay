package `fun`.abbas.session_replay_player.file

import java.io.File
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

object DesktopReplayFilePicker {
    data class PickedPath(
        val name: String,
        val file: File,
    )

    fun pickReplayFile(): PickedPath? {
        val chooser = JFileChooser().apply {
            dialogTitle = "Open Session Replay"
            fileFilter = FileNameExtensionFilter(
                "Replay files (*.replay, *.replay.pb, *.replay.vsc, *.vsc3, *.replay.enc, *.json, *.bin)",
                "replay",
                "pb",
                "vsc",
                "vsc3",
                "enc",
                "json",
                "bin", // Some Android document providers export octet-stream recordings as .bin.
            )
            isAcceptAllFileFilterUsed = true
        }
        val result = chooser.showOpenDialog(null)
        if (result != JFileChooser.APPROVE_OPTION) return null
        val file = chooser.selectedFile ?: return null
        return PickedPath(name = file.name, file = file)
    }
}
