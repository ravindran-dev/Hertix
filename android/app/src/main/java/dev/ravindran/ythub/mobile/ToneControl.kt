package dev.ravindran.ythub.mobile

import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import androidx.annotation.RequiresApi

/** Ten-band presets, in millibels. */
internal object EqBands {
    val centersHz = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    const val LIMIT = 1200
    val builtIn: Map<String, List<Int>> = linkedMapOf(
        "Bass boost" to listOf(600, 500, 400, 200, 0, 0, 0, 0, 0, 0),
        "Treble boost" to listOf(0, 0, 0, 0, 0, 100, 200, 400, 500, 600),
        "Vocal" to listOf(-200, -150, -100, 100, 300, 400, 300, 100, 0, -100),
        "Rock" to listOf(400, 300, 200, 0, -100, -100, 100, 200, 300, 400),
        "Pop" to listOf(-100, 0, 100, 300, 400, 300, 100, 0, -100, -100),
        "Classical" to listOf(300, 200, 100, 0, 0, 0, -100, 0, 200, 300),
    )

    /** Stretches a curve saved with another band count (for example the old five bands). */
    fun resample(levels: List<Int>, count: Int): List<Int> = when {
        count <= 0 -> emptyList()
        levels.isEmpty() -> List(count) { 0 }
        levels.size == count -> levels
        else -> List(count) { levels[it * levels.size / count] }
    }
}

/** One equalizer per audio session, whatever Android offers underneath. */
internal interface ToneControl {
    val bandsHz: List<Int>
    val range: Pair<Int, Int>
    val presetNames: List<String>
    fun levels(): List<Int>
    fun apply(settings: PlayerPreferences)
    fun release()

    companion object {
        fun create(session: Int): ToneControl? =
            (if (Build.VERSION.SDK_INT >= 28) runCatching { TenBand(session) }.getOrNull() else null)
                ?: runCatching { DeviceBands(session) }.getOrNull()
    }
}

private fun requireSuccess(result: Int) = check(result == AudioEffect.SUCCESS) { "Equalizer could not be enabled on this output" }

@RequiresApi(28)
private class TenBand(session: Int) : ToneControl {
    private val edgesHz = floatArrayOf(44f, 88f, 177f, 355f, 710f, 1420f, 2840f, 5680f, 11360f, 20000f)
    private val effect = DynamicsProcessing(0, session, DynamicsProcessing.Config.Builder(
        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, true, edgesHz.size, false, 0, false, 0, true,
    ).build())
    private var current = List(edgesHz.size) { 0 }
    override val bandsHz = EqBands.centersHz
    override val range = -EqBands.LIMIT to EqBands.LIMIT
    override val presetNames get() = EqBands.builtIn.keys.toList()
    override fun levels() = current
    override fun apply(settings: PlayerPreferences) {
        current = when (val name = settings.preset) {
            "Flat" -> List(edgesHz.size) { 0 }
            "Custom" -> EqBands.resample(settings.bands, edgesHz.size)
            else -> EqBands.resample(settings.eqPresets[name] ?: EqBands.builtIn[name] ?: current, edgesHz.size)
        }.map { it.coerceIn(range.first, range.second) }
        current.forEachIndexed { i, level -> effect.setPreEqBandAllChannelsTo(i, DynamicsProcessing.EqBand(true, edgesHz[i], level / 100f)) }
        // Catches the peaks that boosting would otherwise clip.
        effect.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, 0f))
        requireSuccess(effect.setEnabled(settings.equalizer))
    }
    override fun release() = effect.release()
}

private class DeviceBands(session: Int) : ToneControl {
    private val effect = Equalizer(0, session)
    private val count = effect.numberOfBands.toInt()
    private val devicePresets = (0 until effect.numberOfPresets.toInt()).map { effect.getPresetName(it.toShort()) }
    override val bandsHz = (0 until count).map { effect.getCenterFreq(it.toShort()) / 1000 }
    override val range = effect.bandLevelRange.let { it[0].toInt() to it[1].toInt() }
    override val presetNames = devicePresets
    override fun levels() = (0 until count).map { effect.getBandLevel(it.toShort()).toInt() }
    override fun apply(settings: PlayerPreferences) {
        requireSuccess(effect.setEnabled(settings.equalizer))
        val preset = devicePresets.indexOfFirst { it.equals(settings.preset, true) }
        val curve = if (settings.preset == "Custom") settings.bands else settings.eqPresets[settings.preset]
        when {
            settings.preset == "Flat" -> (0 until count).forEach { effect.setBandLevel(it.toShort(), 0) }
            preset >= 0 -> effect.usePreset(preset.toShort())
            curve != null -> EqBands.resample(curve, count).forEachIndexed { i, level -> effect.setBandLevel(i.toShort(), level.coerceIn(range.first, range.second).toShort()) }
        }
    }
    override fun release() = effect.release()
}
