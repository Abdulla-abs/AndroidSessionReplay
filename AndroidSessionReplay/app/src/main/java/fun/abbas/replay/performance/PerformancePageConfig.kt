package `fun`.abbas.replay.performance

/**
 * Reproducible page load configuration for recorder performance tests.
 */
data class PerformancePageConfig(
    val profile: String = "medium",
    val seed: Long = 42L,
    val targetNodeCount: Int = 300,
    val recyclerItemCount: Int = 80,
    val staticExtraViews: Int = 40,
    val churnIntervalMs: Long = 750L,
    val autoScroll: Boolean = true,
    val scrollStepPx: Int = 120,
) {
    companion object {
        fun forProfile(profile: String, seed: Long = 42L): PerformancePageConfig {
            return when (profile.lowercase()) {
                "small" -> PerformancePageConfig(
                    profile = "small",
                    seed = seed,
                    targetNodeCount = 50,
                    recyclerItemCount = 12,
                    staticExtraViews = 8,
                    churnIntervalMs = 1_000L,
                    autoScroll = false,
                )
                "large" -> PerformancePageConfig(
                    profile = "large",
                    seed = seed,
                    targetNodeCount = 1_000,
                    recyclerItemCount = 220,
                    staticExtraViews = 120,
                    churnIntervalMs = 500L,
                    autoScroll = true,
                )
                "churn" -> PerformancePageConfig(
                    profile = "churn",
                    seed = seed,
                    targetNodeCount = 300,
                    recyclerItemCount = 80,
                    staticExtraViews = 40,
                    churnIntervalMs = 75L,
                    autoScroll = true,
                    scrollStepPx = 180,
                )
                else -> PerformancePageConfig(
                    profile = "medium",
                    seed = seed,
                    targetNodeCount = 300,
                    recyclerItemCount = 80,
                    staticExtraViews = 40,
                    churnIntervalMs = 750L,
                    autoScroll = true,
                )
            }
        }
    }
}
