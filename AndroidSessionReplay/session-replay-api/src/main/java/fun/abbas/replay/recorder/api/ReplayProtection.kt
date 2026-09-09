package `fun`.abbas.replay.recorder.api

enum class ReplayProtection {
    /** Legacy / test plaintext `.replay` file. */
    Plaintext,

    /** Portable-key encrypted `.replay.enc` envelope. */
    EncryptedPortable,
}
