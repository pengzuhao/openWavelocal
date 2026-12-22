package io.wavelocal.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EqualizerAndReplayGainTest {

    @Test
    fun `equalizer provides 10 standard bands, 6 built-in presets, clamping, and custom presets`() {
        val engine = EqualizerEngine()
        assertEquals(
            listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000),
            engine.state.bands.map { it.centerFrequencyHz }
        )
        assertEquals(
            setOf("Flat", "Studio", "Bass Boost", "Vocal", "Acoustic", "Late Night"),
            engine.state.builtInPresets.map { it.name }.toSet()
        )

        // Apply Bass Boost preset
        engine.applyPreset("bass_boost")
        assertEquals("bass_boost", engine.state.activePresetId)
        assertEquals(6.0f, engine.state.bands[0].gainDb, 0.001f)
        // Auto-preamp headroom subtracts max boost (+6 dB) from preamp (-2 dB) = -8 dB
        assertEquals(-8.0f, engine.state.effectivePreampDb, 0.001f)

        // Clamping extreme & non-finite gains
        engine.setBandGain(0, 99.0f)
        assertEquals(12.0f, engine.state.bands[0].gainDb, 0.001f)
        engine.setBandGain(9, -42.0f)
        assertEquals(-12.0f, engine.state.bands[9].gainDb, 0.001f)
        engine.setBandGain(5, Float.NaN)
        assertEquals(0.0f, engine.state.bands[5].gainDb, 0.001f)

        // Save, re-apply, and delete custom preset
        val custom = engine.saveCustomPreset("Open Back Hi-Fi")
        assertEquals(1, engine.state.customPresets.size)
        engine.applyPreset("flat")
        assertEquals(0.0f, engine.state.bands[0].gainDb, 0.001f)
        engine.applyPreset(custom.id)
        assertEquals(12.0f, engine.state.bands[0].gainDb, 0.001f)
        engine.deleteCustomPreset(custom.id)
        assertTrue(engine.state.customPresets.isEmpty())
    }

    @Test
    fun `maps 10-band curve onto arbitrary Android hardware bands via log interpolation`() {
        val engine = EqualizerEngine()
        engine.setBandGain(0, 6.0f)  // 31 Hz = +6 dB
        engine.setBandGain(5, 0.0f)  // 1000 Hz = 0 dB
        engine.setBandGain(9, -4.0f) // 16000 Hz = -4 dB

        val deviceBandsHz = listOf(60, 230, 910, 3600, 14000)
        val mapped = engine.mapToDeviceBands(deviceBandsHz, minLevelMb = -1500, maxLevelMb = 1500)
        assertEquals(5, mapped.size)
        assertTrue(mapped[0] > 0) // 60 Hz close to 62 Hz (0 dB) / 31 Hz (+6 dB)
        assertTrue(mapped[4] < 0) // 14000 Hz interpolating towards -4 dB

        // Disabled EQ maps all bands to 0 mB
        engine.setEnabled(false)
        assertEquals(listOf<Short>(0, 0, 0, 0, 0), engine.mapToDeviceBands(deviceBandsHz))
    }

    @Test
    fun `ReplayGainCalculator applies dB-to-linear clamping and anti-clipping peak limiter`() {
        // Basic dB <-> linear identity
        assertEquals(1.0f, ReplayGainCalculator.dbToLinear(0.0f), 0.0001f)
        assertEquals(0.501187f, ReplayGainCalculator.dbToLinear(-6.0f), 0.001f)
        assertEquals(1.995262f, ReplayGainCalculator.dbToLinear(6.0f), 0.001f)
        assertEquals(-6.0f, ReplayGainCalculator.linearToDb(ReplayGainCalculator.dbToLinear(-6.0f)), 0.01f)

        // Positive ReplayGain (+6 dB => ~2.0x linear) with high peak (0.8) would clip (1.6 > 1.0)
        val tags = ReplayGainTags(
            trackGainDb = 6.0f,
            trackPeak = 0.8f,
            albumGainDb = -3.5f,
            albumPeak = 0.95f
        )
        val trackResult = ReplayGainCalculator.calculate(
            tags = tags,
            settings = ReplayGainSettings(mode = ReplayGainMode.TRACK, preventClipping = true, ceilingLinear = 1.0f)
        )
        assertTrue(trackResult.clippingPrevented)
        assertEquals(ReplayGainSource.TRACK_TAG, trackResult.source)
        // Peak * linearGain must not exceed 1.0
        assertTrue(trackResult.linearGain * 0.8f <= 1.0001f)
        assertEquals(1.25f, trackResult.linearGain, 0.005f)

        // Without clipping protection, full +6 dB gain is applied
        val unlimited = ReplayGainCalculator.calculate(
            tags = tags,
            settings = ReplayGainSettings(mode = ReplayGainMode.TRACK, preventClipping = false)
        )
        assertFalse(unlimited.clippingPrevented)
        assertEquals(6.0f, unlimited.appliedGainDb, 0.001f)

        // AUTO mode selects ALBUM when sequential and TRACK when shuffled
        val autoAlbum = ReplayGainCalculator.calculate(
            tags = tags,
            settings = ReplayGainSettings(mode = ReplayGainMode.AUTO),
            isShuffled = false
        )
        assertEquals(ReplayGainSource.ALBUM_TAG, autoAlbum.source)
        assertEquals(-3.5f, autoAlbum.appliedGainDb, 0.001f)

        val autoTrack = ReplayGainCalculator.calculate(
            tags = tags,
            settings = ReplayGainSettings(mode = ReplayGainMode.AUTO),
            isShuffled = true
        )
        assertEquals(ReplayGainSource.TRACK_TAG, autoTrack.source)

        // Clamping extreme negative/positive gain
        val extreme = ReplayGainCalculator.calculate(
            tags = ReplayGainTags(trackGainDb = -40.0f, trackPeak = 0.5f),
            settings = ReplayGainSettings(mode = ReplayGainMode.TRACK, minGainDb = -18.0f, maxGainDb = 12.0f)
        )
        assertEquals(-18.0f, extreme.appliedGainDb, 0.001f)

        // OFF mode returns unity (or headroom)
        val off = ReplayGainCalculator.calculate(
            tags = tags,
            settings = ReplayGainSettings(mode = ReplayGainMode.OFF)
        )
        assertEquals(ReplayGainSource.NONE, off.source)
        assertEquals(1.0f, off.linearGain, 0.0001f)
    }
}
