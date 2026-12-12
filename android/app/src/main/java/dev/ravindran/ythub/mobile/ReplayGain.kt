package dev.ravindran.ythub.mobile

import kotlin.math.pow

/**
 * Attenuate-only ReplayGain. Player volume cannot exceed 1.0, so quiet tracks are never boosted and
 * clipping is impossible; loud tracks are turned down to the tagged reference level.
 */
internal object ReplayGain {
    /** [tags] maps upper-cased tag names (REPLAYGAIN_TRACK_GAIN, R128_TRACK_GAIN, ...) to values. */
    fun volume(tags: Map<String, String>): Float {
        val db = decibels(tags["REPLAYGAIN_TRACK_GAIN"]) ?: decibels(tags["REPLAYGAIN_ALBUM_GAIN"])
            // Opus R128 gains are Q7.8 integers relative to -23 LUFS; ReplayGain's reference is 5 dB louder.
            ?: tags["R128_TRACK_GAIN"]?.trim()?.toIntOrNull()?.let { it / 256f + 5f }
            ?: return 1f
        return 10f.pow(db / 20f).coerceIn(.05f, 1f)
    }

    private fun decibels(value: String?): Float? =
        value?.trim()?.removeSuffix("dB")?.removeSuffix("db")?.removeSuffix("DB")?.trim()?.toFloatOrNull()?.takeIf { it in -51f..51f }
}
