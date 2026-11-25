package `fun`.abbas.replay.recorder.api

enum class ReplayProtection {
    /** Unencrypted recording; the recorder determines the container format. */
    Plaintext,

    /** Portable-key encrypted recording, with no plaintext fallback when unsupported. */
    EncryptedPortable,
}
