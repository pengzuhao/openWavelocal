package io.wavelocal.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class AudioTagParserTest {

    @Test
    fun `parses binary FLAC STREAMINFO and VORBIS_COMMENT with ReplayGain`() {
        val sampleRate = 96_000
        val channels = 2
        val bitDepth = 24
        val totalSamples = 96_000L * 240L // 4 minutes = 240,000 ms

        val flacBytes = buildFlacFixture(
            sampleRate = sampleRate,
            channels = channels,
            bitDepth = bitDepth,
            totalSamples = totalSamples,
            comments = listOf(
                "TITLE=Midnight Resonator",
                "ARTIST=Aether Ensemble",
                "ALBUMARTIST=Aether Ensemble",
                "ALBUM=Glass Harmonics",
                "TRACKNUMBER=03/11",
                "DISCNUMBER=1/2",
                "DATE=2024-05-12",
                "GENRE=Ambient Electronic",
                "REPLAYGAIN_TRACK_GAIN=-7.42 dB",
                "REPLAYGAIN_TRACK_PEAK=0.988540",
                "REPLAYGAIN_ALBUM_GAIN=-6.15 dB",
                "REPLAYGAIN_ALBUM_PEAK=1.000000"
            )
        )

        val tags = AudioTagParser.parse(flacBytes, "03-midnight.flac")

        assertEquals(AudioFormat.FLAC, tags.format)
        assertTrue(tags.isLossless)
        assertEquals(96_000, tags.sampleRateHz)
        assertEquals(24, tags.bitDepth)
        assertEquals(2, tags.channels)
        assertEquals(totalSamples, tags.totalSamples)
        assertEquals(240_000L, tags.durationMs)
        assertEquals("Midnight Resonator", tags.title)
        assertEquals("Aether Ensemble", tags.artist)
        assertEquals("Aether Ensemble", tags.albumArtist)
        assertEquals("Glass Harmonics", tags.album)
        assertEquals(3, tags.trackNumber)
        assertEquals(1, tags.discNumber)
        assertEquals(2024, tags.year)
        assertEquals("Ambient Electronic", tags.genre)
        assertNotNull(tags.replayGain.trackGainDb)
        assertEquals(-7.42f, tags.replayGain.trackGainDb!!, 0.001f)
        assertEquals(0.988540f, tags.replayGain.trackPeak!!, 0.0001f)
        assertEquals(-6.15f, tags.replayGain.albumGainDb!!, 0.001f)
        assertEquals(1.0f, tags.replayGain.albumPeak!!, 0.0001f)
    }

    @Test
    fun `parses binary ID3v2_3 frames with UTF-16 BOM, ISO-8859-1, and TXXX ReplayGain`() {
        val frames = listOf(
            id3TextFrameV23("TIT2", encoding = 1, text = "Nocturne in C#"),
            id3TextFrameV23("TPE1", encoding = 0, text = "Clara Vance"),
            id3TextFrameV23("TALB", encoding = 1, text = "Analog Tape Studies"),
            id3TextFrameV23("TRCK", encoding = 0, text = "5/10"),
            id3TextFrameV23("TYER", encoding = 0, text = "2021"),
            id3TxxxFrameV23(encoding = 0, description = "REPLAYGAIN_TRACK_GAIN", value = "-4.80 dB"),
            id3TxxxFrameV23(encoding = 1, description = "REPLAYGAIN_TRACK_PEAK", value = "0.942100"),
            id3TxxxFrameV23(encoding = 0, description = "REPLAYGAIN_ALBUM_GAIN", value = "-5.25 dB"),
            id3TxxxFrameV23(encoding = 0, description = "REPLAYGAIN_ALBUM_PEAK", value = "0.991000")
        )
        val mp3Bytes = buildId3v2Container(majorVersion = 3, frames = frames, extendedHeader = false)

        val tags = AudioTagParser.parse(mp3Bytes, "track05.mp3")

        assertEquals(AudioFormat.MP3, tags.format)
        assertEquals("Nocturne in C#", tags.title)
        assertEquals("Clara Vance", tags.artist)
        assertEquals("Analog Tape Studies", tags.album)
        assertEquals(5, tags.trackNumber)
        assertEquals(2021, tags.year)
        assertEquals(-4.80f, tags.replayGain.trackGainDb!!, 0.001f)
        assertEquals(0.9421f, tags.replayGain.trackPeak!!, 0.0001f)
        assertEquals(-5.25f, tags.replayGain.albumGainDb!!, 0.001f)
        assertEquals(0.991f, tags.replayGain.albumPeak!!, 0.0001f)
    }

    @Test
    fun `parses binary ID3v2_4 frames with synchsafe sizes, extended header, and UTF-8`() {
        val frames = listOf(
            id3TextFrameV24("TIT2", encoding = 3, text = "信号と残響 (Signal & Echo)"),
            id3TextFrameV24("TPE1", encoding = 3, text = "Kuroda Lab"),
            id3TextFrameV24("TALB", encoding = 3, text = "Tokyo Tape 24bit"),
            id3TextFrameV24("TRCK", encoding = 3, text = "2/8"),
            id3TextFrameV24("TDRC", encoding = 3, text = "2025-11-01"),
            id3TxxxFrameV24(encoding = 3, description = "replaygain_track_gain", value = "+1.75 dB"),
            id3TxxxFrameV24(encoding = 3, description = "replaygain_track_peak", value = "0.6120")
        )
        val mp3Bytes = buildId3v2Container(majorVersion = 4, frames = frames, extendedHeader = true)

        val tags = AudioTagParser.parse(mp3Bytes, "signal.mp3")

        assertEquals(AudioFormat.MP3, tags.format)
        assertEquals("信号と残響 (Signal & Echo)", tags.title)
        assertEquals("Kuroda Lab", tags.artist)
        assertEquals("Tokyo Tape 24bit", tags.album)
        assertEquals(2, tags.trackNumber)
        assertEquals(2025, tags.year)
        assertEquals(1.75f, tags.replayGain.trackGainDb!!, 0.001f)
        assertEquals(0.612f, tags.replayGain.trackPeak!!, 0.0001f)
    }

    @Test
    fun `parses FLAC file with prepended ID3v2 header and merges tags cleanly`() {
        val id3Prefix = buildId3v2Container(
            majorVersion = 4,
            frames = listOf(
                id3TextFrameV24("TIT2", encoding = 3, text = "Fallback Title"),
                id3TextFrameV24("TCON", encoding = 3, text = "Jazz Fusion")
            ),
            extendedHeader = false
        )
        val flacBody = buildFlacFixture(
            sampleRate = 44_100,
            channels = 2,
            bitDepth = 16,
            totalSamples = 44_100L * 185L,
            comments = listOf("TITLE=Primary Vorbis Title", "ARTIST=Quartet Zero")
        )

        val combined = id3Prefix + flacBody
        val tempFile = File.createTempFile("wavelocal-test-", ".flac")
        try {
            tempFile.writeBytes(combined)
            val tags = AudioTagParser.parse(tempFile)
            assertEquals(AudioFormat.FLAC, tags.format)
            assertEquals(44_100, tags.sampleRateHz)
            assertEquals(16, tags.bitDepth)
            assertEquals(185_000L, tags.durationMs)
            assertEquals("Primary Vorbis Title", tags.title)
            assertEquals("Quartet Zero", tags.artist)
            assertEquals("Jazz Fusion", tags.genre)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `handles truncated or unrecognized binary payload safely without throwing`() {
        val truncated = byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte(), 0x80.toByte(), 0x00, 0x00, 0x22)
        val tags = AudioTagParser.parse(truncated, "broken.flac")
        assertEquals(AudioFormat.FLAC, tags.format)
        assertNull(tags.sampleRateHz)

        val unknown = AudioTagParser.parse(byteArrayOf(1, 2, 3, 4), "podcast.ogg")
        assertEquals(AudioFormat.OGG, unknown.format)
        assertNull(unknown.title)

        // Malicious ID3v2.3 frame claiming 0x7FFFFFFF bytes (tests signed Int addition overflow guard)
        val overflowFrame = ByteArrayOutputStream().apply {
            write("ID3".toByteArray(StandardCharsets.US_ASCII))
            write(3); write(0); write(0) // v2.3, no flags
            write(encodeSynchsafeInt(20))
            write("TIT2".toByteArray(StandardCharsets.ISO_8859_1))
            write(byteArrayOf(0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())) // 0x7FFFFFFF
            write(0); write(0)
            write(ByteArray(10))
        }.toByteArray()
        val overflowTags = AudioTagParser.parse(overflowFrame, "malicious.mp3")
        assertEquals(AudioFormat.MP3, overflowTags.format)
        assertNull(overflowTags.title)

        // Malicious ID3v2.3 extended header claiming 0x7FFFFFFE bytes
        val overflowExt = ByteArrayOutputStream().apply {
            write("ID3".toByteArray(StandardCharsets.US_ASCII))
            write(3); write(0); write(0x40) // v2.3 + extended header flag
            write(encodeSynchsafeInt(16))
            write(byteArrayOf(0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFE.toByte()))
            write(ByteArray(12))
        }.toByteArray()
        val extTags = AudioTagParser.parse(overflowExt, "ext_overflow.mp3")
        assertEquals(AudioFormat.MP3, extTags.format)
    }

    // --- Binary Fixture Builders ---

    private fun buildFlacFixture(
        sampleRate: Int,
        channels: Int,
        bitDepth: Int,
        totalSamples: Long,
        comments: List<String>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(StandardCharsets.US_ASCII))

        // Block 0: STREAMINFO (isLast = false, type = 0, len = 34)
        out.write(0x00)
        writeUInt24BE(out, 34)
        val streamInfo = ByteArray(34)
        // Min/max block size (4096)
        streamInfo[0] = 0x10; streamInfo[1] = 0x00
        streamInfo[2] = 0x10; streamInfo[3] = 0x00
        // Pack sampleRate(20) | channels-1(3) | bitDepth-1(5) | totalSamples(36) into bytes 10..17
        val sr = sampleRate.toLong() and 0xFFFFFL
        val ch = (channels - 1).toLong() and 0x07L
        val bps = (bitDepth - 1).toLong() and 0x1FL
        val ts = totalSamples and 0xFFFFFFFFFL
        streamInfo[10] = ((sr ushr 12) and 0xFF).toByte()
        streamInfo[11] = ((sr ushr 4) and 0xFF).toByte()
        streamInfo[12] = (((sr and 0x0F) shl 4) or (ch shl 1) or ((bps ushr 4) and 0x01)).toByte()
        streamInfo[13] = (((bps and 0x0F) shl 4) or ((ts ushr 32) and 0x0F)).toByte()
        streamInfo[14] = ((ts ushr 24) and 0xFF).toByte()
        streamInfo[15] = ((ts ushr 16) and 0xFF).toByte()
        streamInfo[16] = ((ts ushr 8) and 0xFF).toByte()
        streamInfo[17] = (ts and 0xFF).toByte()
        out.write(streamInfo)

        // Block 4: VORBIS_COMMENT (isLast = true, type = 4)
        val vc = ByteArrayOutputStream()
        val vendor = "WaveLocal Test Encoder".toByteArray(StandardCharsets.UTF_8)
        writeUInt32LE(vc, vendor.size)
        vc.write(vendor)
        writeUInt32LE(vc, comments.size)
        for (c in comments) {
            val cb = c.toByteArray(StandardCharsets.UTF_8)
            writeUInt32LE(vc, cb.size)
            vc.write(cb)
        }
        val vcBytes = vc.toByteArray()
        out.write(0x80 or 0x04)
        writeUInt24BE(out, vcBytes.size)
        out.write(vcBytes)

        return out.toByteArray()
    }

    private fun buildId3v2Container(
        majorVersion: Int,
        frames: List<ByteArray>,
        extendedHeader: Boolean
    ): ByteArray {
        val body = ByteArrayOutputStream()
        if (extendedHeader) {
            if (majorVersion == 4) {
                // ID3v2.4 extended header: 6 bytes total (synchsafe size = 6)
                body.write(encodeSynchsafeInt(6))
                body.write(byteArrayOf(0x01, 0x00))
            } else {
                // ID3v2.3 extended header: 4-byte size (6) + 6 bytes
                writeUInt32BE(body, 6)
                body.write(ByteArray(6))
            }
        }
        for (frame in frames) {
            body.write(frame)
        }
        // Add 8 bytes of zero padding
        body.write(ByteArray(8))
        val bodyBytes = body.toByteArray()

        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(StandardCharsets.US_ASCII))
        out.write(majorVersion)
        out.write(0) // revision
        out.write(if (extendedHeader) 0x40 else 0x00)
        out.write(encodeSynchsafeInt(bodyBytes.size))
        out.write(bodyBytes)
        return out.toByteArray()
    }

    private fun id3TextFrameV23(id: String, encoding: Int, text: String): ByteArray {
        val payload = encodeId3TextPayload(encoding, text)
        return buildFrame(id, payload, synchsafeSize = false)
    }

    private fun id3TextFrameV24(id: String, encoding: Int, text: String): ByteArray {
        val payload = encodeId3TextPayload(encoding, text)
        return buildFrame(id, payload, synchsafeSize = true)
    }

    private fun id3TxxxFrameV23(encoding: Int, description: String, value: String): ByteArray {
        val payload = encodeId3TxxxPayload(encoding, description, value)
        return buildFrame("TXXX", payload, synchsafeSize = false)
    }

    private fun id3TxxxFrameV24(encoding: Int, description: String, value: String): ByteArray {
        val payload = encodeId3TxxxPayload(encoding, description, value)
        return buildFrame("TXXX", payload, synchsafeSize = true)
    }

    private fun encodeId3TextPayload(encoding: Int, text: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(encoding)
        out.write(encodeStringForId3(encoding, text))
        return out.toByteArray()
    }

    private fun encodeId3TxxxPayload(encoding: Int, description: String, value: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(encoding)
        out.write(encodeStringForId3(encoding, description))
        if (encoding == 1 || encoding == 2) {
            out.write(0); out.write(0)
        } else {
            out.write(0)
        }
        out.write(encodeStringForId3(encoding, value))
        return out.toByteArray()
    }

    private fun encodeStringForId3(encoding: Int, text: String): ByteArray {
        return when (encoding) {
            0 -> text.toByteArray(StandardCharsets.ISO_8859_1)
            1 -> byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charset.forName("UTF-16LE"))
            2 -> text.toByteArray(StandardCharsets.UTF_16BE)
            else -> text.toByteArray(StandardCharsets.UTF_8)
        }
    }

    private fun buildFrame(id: String, payload: ByteArray, synchsafeSize: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id.toByteArray(StandardCharsets.ISO_8859_1))
        if (synchsafeSize) {
            out.write(encodeSynchsafeInt(payload.size))
        } else {
            writeUInt32BE(out, payload.size)
        }
        out.write(0); out.write(0) // flags
        out.write(payload)
        return out.toByteArray()
    }

    private fun encodeSynchsafeInt(value: Int): ByteArray = byteArrayOf(
        ((value ushr 21) and 0x7F).toByte(),
        ((value ushr 14) and 0x7F).toByte(),
        ((value ushr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte()
    )

    private fun writeUInt24BE(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeUInt32BE(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 24) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeUInt32LE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
