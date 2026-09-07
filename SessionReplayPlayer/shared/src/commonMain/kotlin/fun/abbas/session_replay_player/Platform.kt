package `fun`.abbas.session_replay_player

interface Platform {
    val name: String
}

expect fun getPlatform(): Platform