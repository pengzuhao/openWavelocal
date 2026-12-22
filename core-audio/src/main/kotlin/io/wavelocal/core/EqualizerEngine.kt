package io.wavelocal.core

import kotlin.math.ln
import kotlin.math.roundToInt

data class EqualizerBand(
    val index: Int,
    val centerFrequencyHz: Int,
    val label: String,
    val gainDb: Float
)

data class EqualizerPreset(
    val id: String,
    val name: String,
    val bandGainsDb: List<Float>,
    val preampDb: Float = 0f,
    val isBuiltIn: Boolean = false
)

data class EqualizerState(
    val enabled: Boolean = true,
    val preampDb: Float = 0f,
    val autoPreampHeadroom: Boolean = true,
    val bands: List<EqualizerBand> = EqualizerEngine.defaultBands(),
    val activePresetId: String? = "flat",
    val builtInPresets: List<EqualizerPreset> = EqualizerEngine.BUILT_IN_PRESETS,
    val customPresets: List<EqualizerPreset> = emptyList()
) {
    val allPresets: List<EqualizerPreset>
        get() = builtInPresets + customPresets

    /**
     * Effective preamp in dB. When [autoPreampHeadroom] is enabled and any band
     * boosts above 0 dB, automatically subtracts the maximum positive band boost
     * to prevent digital EQ clipping.
     */
    val effectivePreampDb: Float
        get() {
            if (!enabled) return 0f
            val maxBoost = bands.maxOfOrNull { it.gainDb }?.coerceAtLeast(0f) ?: 0f
            val raw = if (autoPreampHeadroom) preampDb - maxBoost else preampDb
            return raw.coerceIn(EqualizerEngine.MIN_GAIN_DB, EqualizerEngine.MAX_GAIN_DB)
        }
}

/**
 * 10-Band Parametric Equalizer Engine (31 Hz to 16 kHz) with built-in and custom presets,
 * gain clamping, auto-headroom preamp calculation, and Android hardware Equalizer band mapping.
 */
class EqualizerEngine(initialState: EqualizerState = EqualizerState()) {

    private var _state: EqualizerState = initialState
    val state: EqualizerState
        get() = _state

    fun setEnabled(enabled: Boolean): EqualizerState {
        _state = _state.copy(enabled = enabled)
        return _state
    }

    fun setAutoPreampHeadroom(enabled: Boolean): EqualizerState {
        _state = _state.copy(autoPreampHeadroom = enabled)
        return _state
    }

    fun setPreampDb(gainDb: Float): EqualizerState {
        val clamped = clampGain(gainDb)
        _state = _state.copy(preampDb = clamped, activePresetId = null)
        return _state
    }

    fun setBandGain(bandIndex: Int, gainDb: Float): EqualizerState {
        if (bandIndex !in _state.bands.indices) return _state
        val clamped = clampGain(gainDb)
        val updated = _state.bands.map { band ->
            if (band.index == bandIndex) band.copy(gainDb = clamped) else band
        }
        _state = _state.copy(bands = updated, activePresetId = null)
        return _state
    }

    fun applyPreset(presetId: String): EqualizerState {
        val preset = _state.allPresets.firstOrNull { it.id == presetId } ?: return _state
        val updatedBands = _state.bands.mapIndexed { idx, band ->
            val targetGain = preset.bandGainsDb.getOrElse(idx) { 0f }
            band.copy(gainDb = clampGain(targetGain))
        }
        _state = _state.copy(
            bands = updatedBands,
            preampDb = clampGain(preset.preampDb),
            activePresetId = preset.id
        )
        return _state
    }

    fun saveCustomPreset(name: String, id: String? = null): EqualizerPreset {
        val cleanName = name.trim().ifEmpty { "Custom ${_state.customPresets.size + 1}" }
        val resolvedId = id ?: "custom-${cleanName.lowercase().replace(Regex("[^a-z0-9]+"), "-")}"
        val preset = EqualizerPreset(
            id = resolvedId,
            name = cleanName,
            bandGainsDb = _state.bands.map { it.gainDb },
            preampDb = _state.preampDb,
            isBuiltIn = false
        )
        val updatedCustom = _state.customPresets.filterNot { it.id == resolvedId } + preset
        _state = _state.copy(
            customPresets = updatedCustom,
            activePresetId = preset.id
        )
        return preset
    }

    fun deleteCustomPreset(presetId: String): EqualizerState {
        val filtered = _state.customPresets.filterNot { it.id == presetId }
        val active = if (_state.activePresetId == presetId) null else _state.activePresetId
        _state = _state.copy(customPresets = filtered, activePresetId = active)
        return _state
    }

    /**
     * Maps this 10-band EQ curve to an Android hardware Equalizer's arbitrary
     * band center frequencies (e.g. 5-band or 10-band device DSP) using
     * logarithmic-frequency interpolation, returning millibel (100 mB = 1 dB) levels.
     */
    fun mapToDeviceBands(
        deviceCenterFreqsHz: List<Int>,
        minLevelMb: Int = -1500,
        maxLevelMb: Int = 1500
    ): List<Short> {
        if (!_state.enabled) {
            return List(deviceCenterFreqsHz.size) { 0.toShort() }
        }
        return deviceCenterFreqsHz.map { targetHz ->
            val interpolatedDb = interpolateGainDbAtFrequency(targetHz)
            val mb = (interpolatedDb * 100f).roundToInt().coerceIn(minLevelMb, maxLevelMb)
            mb.toShort()
        }
    }

    fun interpolateGainDbAtFrequency(frequencyHz: Int): Float {
        if (frequencyHz <= STANDARD_FREQUENCIES_HZ.first()) {
            return _state.bands.first().gainDb
        }
        if (frequencyHz >= STANDARD_FREQUENCIES_HZ.last()) {
            return _state.bands.last().gainDb
        }
        val targetLog = ln(frequencyHz.toDouble())
        for (i in 0 until _state.bands.lastIndex) {
            val low = _state.bands[i]
            val high = _state.bands[i + 1]
            if (frequencyHz in low.centerFrequencyHz..high.centerFrequencyHz) {
                val lowLog = ln(low.centerFrequencyHz.toDouble())
                val highLog = ln(high.centerFrequencyHz.toDouble())
                val ratio = ((targetLog - lowLog) / (highLog - lowLog)).toFloat()
                return low.gainDb + (high.gainDb - low.gainDb) * ratio
            }
        }
        return 0f
    }

    companion object {
        const val MIN_GAIN_DB = -12.0f
        const val MAX_GAIN_DB = 12.0f

        val STANDARD_FREQUENCIES_HZ: List<Int> = listOf(
            31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000
        )

        val BAND_LABELS: List<String> = listOf(
            "31", "62", "125", "250", "500", "1K", "2K", "4K", "8K", "16K"
        )

        fun clampGain(gainDb: Float): Float {
            if (!gainDb.isFinite()) return 0f
            return gainDb.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
        }

        fun defaultBands(gains: List<Float> = List(10) { 0f }): List<EqualizerBand> {
            return STANDARD_FREQUENCIES_HZ.mapIndexed { idx, freq ->
                EqualizerBand(
                    index = idx,
                    centerFrequencyHz = freq,
                    label = BAND_LABELS[idx],
                    gainDb = clampGain(gains.getOrElse(idx) { 0f })
                )
            }
        }

        val BUILT_IN_PRESETS: List<EqualizerPreset> = listOf(
            EqualizerPreset(
                id = "flat",
                name = "Flat",
                bandGainsDb = listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
                preampDb = 0f,
                isBuiltIn = true
            ),
            EqualizerPreset(
                id = "studio",
                name = "Studio",
                bandGainsDb = listOf(1.0f, 0.5f, 0.0f, -0.5f, 0.0f, 0.5f, 1.0f, 1.5f, 1.0f, 0.5f),
                preampDb = 0f,
                isBuiltIn = true
            ),
            EqualizerPreset(
                id = "bass_boost",
                name = "Bass Boost",
                bandGainsDb = listOf(6.0f, 5.0f, 3.5f, 1.5f, 0.0f, -0.5f, 0.0f, 0.5f, 1.0f, 1.0f),
                preampDb = -2.0f,
                isBuiltIn = true
            ),
            EqualizerPreset(
                id = "vocal",
                name = "Vocal",
                bandGainsDb = listOf(-2.0f, -1.5f, -0.5f, 1.5f, 3.5f, 4.0f, 3.0f, 1.5f, 0.0f, -1.0f),
                preampDb = -1.0f,
                isBuiltIn = true
            ),
            EqualizerPreset(
                id = "acoustic",
                name = "Acoustic",
                bandGainsDb = listOf(2.0f, 1.5f, 1.0f, 0.5f, 1.5f, 1.5f, 2.5f, 3.0f, 2.0f, 1.5f),
                preampDb = -1.0f,
                isBuiltIn = true
            ),
            EqualizerPreset(
                id = "late_night",
                name = "Late Night",
                bandGainsDb = listOf(-3.0f, -1.5f, 0.5f, 1.5f, 2.0f, 1.5f, 0.5f, -0.5f, -1.5f, -2.5f),
                preampDb = -2.0f,
                isBuiltIn = true
            )
        )
    }
}
