package com.earshot.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor

/**
 * The player's audio processing, in order:
 * 1. Smart Speed (silence shortening), on the original audio, so quiet room noise is still
 *    recognised as silence.
 * 2. Speed change (Sonic).
 * 3. Voice Boost, whose soft limiter is the last thing that changes the level (row 28, B7), so
 *    nothing after it can make new peaks, and Sonic gets the unboosted audio, which makes Media3's
 *    loud-audio flutter (issue #3565, not fixed in a stable Media3 release yet) much rarer.
 * 4. A 40 ms fade-in after every jump (row 28, B10), see [FadeInProcessor].
 *
 * Smart Speed has three strengths (row 28, B11), each in a normal and a high-speed variant (keeps
 * more of each pause, see [SmartSpeedTuning]). Media3's silence processor takes its settings only
 * when it is made, so there is one per variant and only the chosen one is enabled. The choice is
 * applied when the player reconfigures its audio (a speed change or Smart Speed switched on/off),
 * which is when Media3 calls [applySkipSilenceEnabled].
 */
@OptIn(UnstableApi::class)
class SmartAudioChain : AudioProcessorChain {
    private val silences: List<SilenceSkippingAudioProcessor> = SmartSpeedTuning.variants.map {
        SilenceSkippingAudioProcessor(
            /* minimumSilenceDurationUs = */ it.minimumSilenceUs,
            /* silenceRetentionRatio = */ it.retentionRatio,
            /* maxSilenceToKeepDurationUs = */ it.maxKeepUs,
            /* minVolumeToKeepPercentageWhenMuting = */ SilenceSkippingAudioProcessor.DEFAULT_MIN_VOLUME_TO_KEEP_PERCENTAGE,
            /* silenceThresholdLevel = */ SilenceSkippingAudioProcessor.DEFAULT_SILENCE_THRESHOLD_LEVEL,
        )
    }
    private val sonic = SonicAudioProcessor()
    val voiceBoost = VoiceBoostProcessor()
    val fadeIn = FadeInProcessor()
    private val processors = arrayOf<AudioProcessor>(*silences.toTypedArray(), sonic, voiceBoost, fadeIn)

    /** Smart Speed's strength, set from the main thread; takes effect at the next audio reconfigure. */
    @Volatile
    var strength: SmartSpeedStrength = SmartSpeedStrength.DEFAULT

    // Touched only on the playback thread (Media3 calls the apply methods there).
    private var speed = 1f
    private var skipSilence = false

    override fun getAudioProcessors(): Array<AudioProcessor> = processors

    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
        sonic.setSpeed(playbackParameters.speed)
        sonic.setPitch(playbackParameters.pitch)
        speed = playbackParameters.speed
        selectSilence()
        return playbackParameters
    }

    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean): Boolean {
        skipSilence = skipSilenceEnabled
        selectSilence()
        return skipSilenceEnabled
    }

    /** Enables only the silence processor for the current strength and speed (none when Smart Speed is off). */
    private fun selectSilence() {
        val chosen = if (skipSilence) SmartSpeedTuning.index(strength, speed) else -1
        silences.forEachIndexed { i, p -> p.setEnabled(i == chosen) }
    }

    override fun getMediaDuration(playoutDuration: Long): Long =
        if (sonic.isActive) sonic.getMediaDuration(playoutDuration) else playoutDuration

    /** Frames Smart Speed skipped since the last flush (only one variant runs at a time; the others count 0). */
    override fun getSkippedOutputFrameCount(): Long = silences.sumOf { it.skippedFrames }
}
