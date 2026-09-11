package `fun`.abbas.replay.recorder.api

/**
 * Recording-scoped portable access key (PAK) material used when preparing an
 * encrypted recording session.
 *
 * Implementations must wipe key bytes on [destroy]. The recorder acquires a
 * short-lived instance via [ReplayPortableKeyProvider], copies what it needs,
 * then always destroys the acquired instance.
 *
 * Concrete construction (generate / decode / Android Keystore wrapping) lives
 * in `:session-replay-file` (`ReplayPortableKey`).
 */
interface ReplayPortableKeyMaterial : AutoCloseable {
    /** Defensive copy of raw key bytes; caller must wipe the result. */
    fun copyBytes(): ByteArray

    fun destroy()

    override fun close() {
        destroy()
    }
}

/**
 * Supplies a recording-scoped [ReplayPortableKeyMaterial] for encrypted start.
 *
 * Typical host usage (with `:session-replay-file`):
 * `ReplayPortableKeyProvider { longLivedPak.copyForUse() }`.
 */
fun interface ReplayPortableKeyProvider {
    fun acquire(): ReplayPortableKeyMaterial
}

/**
 * Acquires a key from [provider], runs [block], then always [ReplayPortableKeyMaterial.destroy]s
 * the acquired instance so provider copies cannot linger until GC.
 */
inline fun <T> withAcquiredPortableKey(
    provider: ReplayPortableKeyProvider,
    block: (ReplayPortableKeyMaterial) -> T,
): T {
    val key = provider.acquire()
    try {
        return block(key)
    } finally {
        key.destroy()
    }
}
