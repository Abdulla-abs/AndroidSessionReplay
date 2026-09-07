package `fun`.abbas.session_replay_player.replay.source

import java.io.File

fun ReplaySource.Companion.fromFile(file: File): ReplaySource =
    ReplaySource { file.readText(Charsets.UTF_8) }

fun ReplaySource.Companion.fromPath(path: String): ReplaySource =
    fromFile(File(path))
