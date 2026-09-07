package `fun`.abbas.session_replay_player.ui

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import `fun`.abbas.session_replay_player.replay.resource.ReplayImage
import java.awt.image.BufferedImage

fun ReplayImage.toComposeImageBitmap(): ImageBitmap {
    val buffered = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    buffered.setRGB(0, 0, width, height, argb8888, 0, width)
    return buffered.toComposeImageBitmap()
}
