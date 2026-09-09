package `fun`.abbas.session_replay_player.fixture

import `fun`.abbas.session_replay_player.replay.crypto.ReplayPortableKey
import java.nio.file.Path

/**
 * Input for [CrossProjectFixtureRunner] plaintext / encrypted replay loading.
 *
 * - Plaintext `.replay` (JSON magic): [portableKey] optional / ignored.
 * - Encrypted `.replay.enc` (`ASRENC01`): [portableKey] required; missing key yields
 *   [fun.abbas.session_replay_player.replay.crypto.ReplayEnvelopeError.PortableKeyRequired].
 */
data class FixtureReplayInput(
    val replayFile: Path,
    val portableKey: ReplayPortableKey? = null,
)
