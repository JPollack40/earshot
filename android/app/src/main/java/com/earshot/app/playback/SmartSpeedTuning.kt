package com.earshot.app.playback

/**
 * Row 28 (B11): how hard Smart Speed shortens pauses. Stored as [key] (app-wide in Settings, per show
 * in `podcasts.smartSpeedStrength`, where null means "use the app-wide one").
 */
enum class SmartSpeedStrength(val key: String, val label: String, val blurb: String) {
    GENTLE("gentle", "Gentle", "Only long pauses, and keeps half of each"),
    NORMAL("normal", "Normal", "Pauses cut to a quarter (as before)"),
    STRONG("strong", "Strong", "Shorter pauses cut harder"),
    ;

    companion object {
        val DEFAULT = NORMAL

        /** Unknown or missing keys read as [DEFAULT], so an older or newer device's value never breaks playback. */
        fun of(key: String?): SmartSpeedStrength = entries.firstOrNull { it.key == key } ?: DEFAULT

        /** A stored per-show value: null stays null ("use the default"). */
        fun ofOrNull(key: String?): SmartSpeedStrength? = entries.firstOrNull { it.key == key }
    }
}

/** The numbers handed to Media3's SilenceSkippingAudioProcessor for one variant. */
data class SilenceParams(
    /** A quiet stretch must last this long before it counts as a pause. */
    val minimumSilenceUs: Long,
    /** Share of each pause that is kept (0..1). */
    val retentionRatio: Float,
    /** A kept pause is never longer than this. */
    val maxKeepUs: Long,
)

/**
 * Smart Speed's settings for each strength, at normal and at high speed. The speed change runs after
 * the silence trimming, so a kept pause is shortened again by the speed itself: a 40 ms pause becomes
 * 20 ms at 2x and speech runs together. At [FAST_SPEED] and above each strength keeps a larger share
 * of every pause (and allows a longer one), giving back part of what the speed takes away.
 */
object SmartSpeedTuning {
    /** From this speed on, the "fast" variant applies. */
    const val FAST_SPEED = 1.5f

    /** How much more of each pause the fast variant keeps. */
    const val FAST_KEEP_FACTOR = 1.8f

    fun isFast(speed: Float): Boolean = speed >= FAST_SPEED - 0.001f

    fun params(strength: SmartSpeedStrength, fast: Boolean): SilenceParams {
        val base = when (strength) {
            SmartSpeedStrength.GENTLE -> SilenceParams(minimumSilenceUs = 250_000, retentionRatio = 0.5f, maxKeepUs = 800_000)
            // The setting Earshot always used (phase 4): pauses over 0.15 s cut to a quarter, at most 0.5 s.
            SmartSpeedStrength.NORMAL -> SilenceParams(minimumSilenceUs = 150_000, retentionRatio = 0.25f, maxKeepUs = 500_000)
            SmartSpeedStrength.STRONG -> SilenceParams(minimumSilenceUs = 100_000, retentionRatio = 0.12f, maxKeepUs = 300_000)
        }
        if (!fast) return base
        return base.copy(
            retentionRatio = (base.retentionRatio * FAST_KEEP_FACTOR).coerceAtMost(0.9f),
            maxKeepUs = (base.maxKeepUs * FAST_KEEP_FACTOR).toLong(),
        )
    }

    /** Index into [variants] for a strength and speed: strengths in enum order, normal then fast. */
    fun index(strength: SmartSpeedStrength, speed: Float): Int = strength.ordinal * 2 + if (isFast(speed)) 1 else 0

    /** Every variant, in [index] order. */
    val variants: List<SilenceParams> =
        SmartSpeedStrength.entries.flatMap { listOf(params(it, fast = false), params(it, fast = true)) }
}
