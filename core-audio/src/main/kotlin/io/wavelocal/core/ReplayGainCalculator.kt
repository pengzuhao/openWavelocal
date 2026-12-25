package io.wavelocal.core

import kotlin.math.log10
import kotlin.math.pow

enum class ReplayGainMode(val label: String) {
    OFF("Off"),
    TRACK("Track"),
    ALBUM("Album"),
    AUTO("Auto")
}

enum class ReplayGainSource {
    NONE,
    TRACK_TAG,
    ALBUM_TAG,
    FALLBACK_PREAMP
}

data class ReplayGainSettings(
    val mode: ReplayGainMode = ReplayGainMode.TRACK,
    val preampWithRgDb: Float = 0.0f,
    val preampWithoutRgDb: Float = -3.0f,
    val minGainDb: Float = -18.0f,
    val maxGainDb: Float = 12.0f,
    val preventClipping: Boolean = true,
    val ceilingLinear: Float = 1.0f
)

data class ReplayGainResult(
    val appliedGainDb: Float,
    val linearGain: Float,
    val source: ReplayGainSource,
    val clippingPrevented: Boolean,
    val rawGainDb: Float?,
    val peak: Float?
)

/**
 * ReplayGain dB-to-linear gain calculator with configurable clamping and
 * anti-clipping peak limiter (appliedLinear <= ceilingLinear / peak).
 */
object ReplayGainCalculator {

    fun calculate(
        tags: ReplayGainTags,
        settings: ReplayGainSettings,
        isShuffled: Boolean = false,
        additionalHeadroomDb: Float = 0.0f
    ): ReplayGainResult {
        val safeHeadroom = if (additionalHeadroomDb.isFinite()) additionalHeadroomDb else 0.0f
        val safeMinDb = if (settings.minGainDb.isFinite()) settings.minGainDb else -18.0f
        val safeMaxDb = if (settings.maxGainDb.isFinite()) settings.maxGainDb else 12.0f
        val minDb = minOf(safeMinDb, safeMaxDb)
        val maxDb = maxOf(safeMinDb, safeMaxDb)

        if (settings.mode == ReplayGainMode.OFF) {
            val baseDb = safeHeadroom.coerceIn(minDb, maxDb)
            return ReplayGainResult(
                appliedGainDb = baseDb,
                linearGain = dbToLinear(baseDb),
                source = ReplayGainSource.NONE,
                clippingPrevented = false,
                rawGainDb = null,
                peak = null
            )
        }

        val preferAlbum = when (settings.mode) {
            ReplayGainMode.ALBUM -> true
            ReplayGainMode.TRACK -> false
            ReplayGainMode.AUTO -> !isShuffled
            ReplayGainMode.OFF -> false
        }

        val (selectedGain, selectedPeak, source) = selectTag(tags, preferAlbum)
        val safePreampWith = if (settings.preampWithRgDb.isFinite()) settings.preampWithRgDb else 0f
        val safePreampWithout = if (settings.preampWithoutRgDb.isFinite()) settings.preampWithoutRgDb else -3f
        val safeSelectedGain = selectedGain?.takeIf { it.isFinite() }

        val desiredDb = when (source) {
            ReplayGainSource.TRACK_TAG, ReplayGainSource.ALBUM_TAG -> {
                (safeSelectedGain ?: 0f) + safePreampWith + safeHeadroom
            }
            ReplayGainSource.FALLBACK_PREAMP, ReplayGainSource.NONE -> {
                safePreampWithout + safeHeadroom
            }
        }

        val clampedDb = desiredDb
            .takeIf { it.isFinite() }
            ?.coerceIn(minDb, maxDb)
            ?: 0f

        var linear = dbToLinear(clampedDb)
        var appliedDb = clampedDb
        var clippingPrevented = false

        val ceiling = if (settings.ceilingLinear.isFinite()) settings.ceilingLinear.coerceIn(0.1f, 1.0f) else 1.0f
        if (settings.preventClipping && selectedPeak != null && selectedPeak.isFinite() && selectedPeak > 0f) {
            val maxSafeLinear = ceiling / selectedPeak
            if (linear > maxSafeLinear) {
                // Never clamp upward above maxSafeLinear, otherwise clipping protection is defeated
                val safeLinear = maxSafeLinear.coerceAtMost(dbToLinear(maxDb))
                appliedDb = linearToDb(safeLinear).coerceAtMost(maxDb)
                linear = dbToLinear(appliedDb).coerceAtMost(maxSafeLinear)
                clippingPrevented = true
            }
        }

        return ReplayGainResult(
            appliedGainDb = appliedDb,
            linearGain = linear,
            source = source,
            clippingPrevented = clippingPrevented,
            rawGainDb = selectedGain,
            peak = selectedPeak
        )
    }

    private fun selectTag(
        tags: ReplayGainTags,
        preferAlbum: Boolean
    ): Triple<Float?, Float?, ReplayGainSource> {
        return if (preferAlbum) {
            when {
                tags.albumGainDb != null -> Triple(tags.albumGainDb, tags.albumPeak ?: tags.trackPeak, ReplayGainSource.ALBUM_TAG)
                tags.trackGainDb != null -> Triple(tags.trackGainDb, tags.trackPeak, ReplayGainSource.TRACK_TAG)
                else -> Triple(null, tags.albumPeak ?: tags.trackPeak, ReplayGainSource.FALLBACK_PREAMP)
            }
        } else {
            when {
                tags.trackGainDb != null -> Triple(tags.trackGainDb, tags.trackPeak, ReplayGainSource.TRACK_TAG)
                tags.albumGainDb != null -> Triple(tags.albumGainDb, tags.albumPeak, ReplayGainSource.ALBUM_TAG)
                else -> Triple(null, tags.trackPeak ?: tags.albumPeak, ReplayGainSource.FALLBACK_PREAMP)
            }
        }
    }

    fun dbToLinear(db: Float): Float {
        if (!db.isFinite()) return 1.0f
        return 10.0.pow(db.toDouble() / 20.0).toFloat()
    }

    fun linearToDb(linear: Float): Float {
        if (!linear.isFinite() || linear <= 0f) return -96.0f
        return (20.0 * log10(linear.toDouble())).toFloat()
    }
}
