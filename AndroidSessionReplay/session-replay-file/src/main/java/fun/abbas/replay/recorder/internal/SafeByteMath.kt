package `fun`.abbas.replay.recorder.internal

/**
 * Overflow-safe non-negative long addition.
 * Returns null when [a] + [b] would exceed [Long.MAX_VALUE].
 */
fun safeAdd(a: Long, b: Long): Long? {
    require(a >= 0L) { "a must be >= 0" }
    require(b >= 0L) { "b must be >= 0" }
    return if (a > Long.MAX_VALUE - b) null else a + b
}

/**
 * Required bytes that must be available on disk, or null if the sum overflows
 * (treated as insufficient / impossible to satisfy).
 */
fun safeRequiredBytes(a: Long, b: Long): Long? = safeAdd(a, b)
