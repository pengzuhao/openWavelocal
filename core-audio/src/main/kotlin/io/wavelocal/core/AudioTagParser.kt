package io.wavelocal.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure Kotlin binary audio metadata reader supporting:
 * - FLAC STREAMINFO (sample rate, bit depth, channels, total samples, duration)
 *   and VORBIS_COMMENT blocks (standard tags + ReplayGain).
 * - ID3v2.3 and ID3v2.4 headers and frames (TIT2, TPE1, TPE2, TALB, TRCK, TPOS,
 *   TDRC, TYER, TCON, and TXXX ReplayGain tags).
 */
object AudioTagParser {

    private val FLAC_MAGIC = byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte())
    private val ID3_MAGIC = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte())
    private const val MAX_HEADER_READ_BYTES = 8 * 1024 * 1024
    private const val MAX_FLAC_BLOCKS = 1_024
    private const val MAX_VORBIS_COMMENTS = 4_096
    private const val MAX_ID3_FRAMES = 4_096
    private const val MAX_COVER_ART_BYTES = 8 * 1024 * 1024

    fun parse(file: File): ParsedAudioTags {
        file.inputStream().use { input ->
            return parse(input, file.name)
        }
    }

    fun parse(inputStream: InputStream, fileName: String = ""): ParsedAudioTags {
        val bytes = readCapped(inputStream, MAX_HEADER_READ_BYTES)
        return parse(bytes, fileName)
    }

    fun parse(bytes: ByteArray, fileName: String = ""): ParsedAudioTags {
        var offset = 0
        var id3Tags: ParsedAudioTags? = null

        if (startsWith(bytes, 0, ID3_MAGIC) && bytes.size >= 10) {
            val (parsedId3, nextOffset) = parseId3v2(bytes, fileName)
            id3Tags = parsedId3
            offset = nextOffset
        }

        if (startsWith(bytes, offset, FLAC_MAGIC)) {
            val flacTags = parseFlac(bytes, offset)
            return if (id3Tags != null) mergeTags(primary = flacTags, fallback = id3Tags) else flacTags
        }

        if (id3Tags != null) {
            return id3Tags
        }

        val fallbackFormat = AudioFormat.fromExtension(fileName)
        return ParsedAudioTags(format = fallbackFormat)
    }

    /**
     * Extracts embedded cover artwork bytes from FLAC METADATA_BLOCK_PICTURE (type 6)
     * or ID3v2.3/2.4 APIC frames. Returns null when no embedded picture is found.
     */
    fun extractEmbeddedCoverArt(bytes: ByteArray): ByteArray? {
        var offset = 0
        if (startsWith(bytes, 0, ID3_MAGIC) && bytes.size >= 10) {
            val majorVersion = bytes[3].toInt() and 0xFF
            val flags = bytes[5].toInt() and 0xFF
            val unsync = (flags and 0x80) != 0
            val hasExtendedHeader = (flags and 0x40) != 0
            val tagSize = readSynchsafeInt(bytes, 6)
            val tagEnd = minOf(bytes.size, 10 + tagSize)
            val rawTagBody = bytes.copyOfRange(10, tagEnd)
            val body = if (unsync && majorVersion == 3) removeUnsynchronisation(rawTagBody) else rawTagBody
            val apic = extractId3Apic(body, majorVersion, hasExtendedHeader, unsync)
            if (apic != null && apic.isNotEmpty()) return apic
            offset = tagEnd
        }

        if (startsWith(bytes, offset, FLAC_MAGIC)) {
            return extractFlacPicture(bytes, offset)
        }
        return null
    }

    private fun extractFlacPicture(bytes: ByteArray, startOffset: Int): ByteArray? {
        var offset = startOffset + 4
        var blockCount = 0
        while (offset + 4 <= bytes.size && blockCount < MAX_FLAC_BLOCKS) {
            blockCount++
            val blockHeader = bytes[offset].toInt() and 0xFF
            val isLast = (blockHeader and 0x80) != 0
            val blockType = blockHeader and 0x7F
            val blockLength = readUInt24BE(bytes, offset + 1)
            offset += 4
            if (blockLength < 0 || blockLength > bytes.size - offset) break

            if (blockType == 6 && blockLength >= 32) { // METADATA_BLOCK_PICTURE
                val end = offset + blockLength
                var pos = offset + 4 // skip picture type (4)
                if (pos + 4 > end) break
                val mimeLen = readUInt32BE(bytes, pos)
                pos += 4
                if (mimeLen < 0L || mimeLen > (end - pos).toLong()) break
                pos += mimeLen.toInt()
                if (pos + 4 > end) break
                val descLen = readUInt32BE(bytes, pos)
                pos += 4
                if (descLen < 0L || descLen + 16L > (end - pos).toLong()) break
                pos += descLen.toInt() + 16 // skip description + width(4)+height(4)+depth(4)+colors(4)
                if (pos + 4 > end) break
                val dataLen = readUInt32BE(bytes, pos)
                pos += 4
                if (dataLen > 0L && dataLen <= MAX_COVER_ART_BYTES.toLong() && dataLen <= (end - pos).toLong()) {
                    return bytes.copyOfRange(pos, pos + dataLen.toInt())
                }
            }
            offset += blockLength
            if (isLast) break
        }
        return null
    }

    private fun extractId3Apic(
        body: ByteArray,
        majorVersion: Int,
        hasExtendedHeader: Boolean,
        tagUnsync: Boolean
    ): ByteArray? {
        if (majorVersion != 3 && majorVersion != 4) return null
        var pos = 0
        if (hasExtendedHeader && body.size >= 4) {
            val extSize = if (majorVersion == 4) readSynchsafeInt(body, 0).toLong() else 4L + readUInt32BE(body, 0)
            if (extSize > 0 && extSize <= body.size) pos += extSize.toInt()
        }
        var frameCount = 0
        while (pos + 10 <= body.size && frameCount < MAX_ID3_FRAMES) {
            frameCount++
            if (body[pos].toInt() == 0 && body[pos + 1].toInt() == 0 &&
                body[pos + 2].toInt() == 0 && body[pos + 3].toInt() == 0
            ) break
            val frameId = String(body, pos, 4, StandardCharsets.ISO_8859_1)
            if (!isValidFrameId(frameId)) break
            val frameSizeLong = if (majorVersion == 4) readSynchsafeInt(body, pos + 4).toLong() else readUInt32BE(body, pos + 4)
            val frameFlags = ((body[pos + 8].toInt() and 0xFF) shl 8) or (body[pos + 9].toInt() and 0xFF)
            pos += 10
            if (frameSizeLong <= 0L || frameSizeLong > (body.size - pos).toLong()) break
            val frameSize = frameSizeLong.toInt()
            var payload = body.copyOfRange(pos, pos + frameSize)
            pos += frameSize

            if (frameId == "APIC") {
                val frameUnsync = majorVersion == 4 && ((frameFlags and 0x0002) != 0)
                val hasDli = majorVersion == 4 && ((frameFlags and 0x0001) != 0)
                if (hasDli && payload.size > 4) payload = payload.copyOfRange(4, payload.size)
                if (frameUnsync || (tagUnsync && majorVersion == 4)) payload = removeUnsynchronisation(payload)
                if (payload.size < 4) return null
                val encoding = payload[0].toInt() and 0xFF
                var p = 1
                while (p < payload.size && payload[p].toInt() != 0) p++ // MIME string
                p++ // skip null
                if (p >= payload.size) return null
                p++ // skip picture type byte
                val isTwoByteNull = encoding == 1 || encoding == 2
                val descSlice = payload.copyOfRange(p, payload.size)
                val descNull = findNullTerminator(descSlice, isTwoByteNull)
                if (descNull < 0) return null
                val imgStart = p + descNull + if (isTwoByteNull) 2 else 1
                if (imgStart < payload.size) {
                    return payload.copyOfRange(imgStart, payload.size)
                }
            }
        }
        return null
    }

    private fun parseFlac(bytes: ByteArray, startOffset: Int): ParsedAudioTags {
        var offset = startOffset + 4 // skip "fLaC"
        var sampleRateHz: Int? = null
        var bitDepth: Int? = null
        var channels: Int? = null
        var totalSamples: Long? = null
        var durationMs: Long? = null
        val comments = linkedMapOf<String, MutableList<String>>()

        var blockCount = 0
        while (offset + 4 <= bytes.size && blockCount < MAX_FLAC_BLOCKS) {
            blockCount++
            val blockHeader = bytes[offset].toInt() and 0xFF
            val isLast = (blockHeader and 0x80) != 0
            val blockType = blockHeader and 0x7F
            val blockLength = readUInt24BE(bytes, offset + 1)
            offset += 4

            if (blockLength < 0 || blockLength > bytes.size - offset) {
                break
            }

            when (blockType) {
                0 -> { // STREAMINFO (34 bytes)
                    if (blockLength >= 34) {
                        val sOffset = offset
                        // Bytes 10..17 contain:
                        // sample rate (20 bits) | channels-1 (3 bits) | bitsPerSample-1 (5 bits) | totalSamples (36 bits)
                        val b10 = bytes[sOffset + 10].toLong() and 0xFF
                        val b11 = bytes[sOffset + 11].toLong() and 0xFF
                        val b12 = bytes[sOffset + 12].toLong() and 0xFF
                        val b13 = bytes[sOffset + 13].toLong() and 0xFF
                        val b14 = bytes[sOffset + 14].toLong() and 0xFF
                        val b15 = bytes[sOffset + 15].toLong() and 0xFF
                        val b16 = bytes[sOffset + 16].toLong() and 0xFF
                        val b17 = bytes[sOffset + 17].toLong() and 0xFF

                        val parsedSampleRate = ((b10 shl 12) or (b11 shl 4) or (b12 ushr 4)).toInt()
                        val parsedChannels = (((b12 and 0x0E) ushr 1) + 1).toInt()
                        val parsedBitDepth = ((((b12 and 0x01) shl 4) or (b13 ushr 4)) + 1).toInt()
                        val parsedTotalSamples = ((b13 and 0x0F) shl 32) or
                            (b14 shl 24) or
                            (b15 shl 16) or
                            (b16 shl 8) or
                            b17

                        if (parsedSampleRate > 0) {
                            sampleRateHz = parsedSampleRate
                            if (parsedTotalSamples > 0) {
                                durationMs = (parsedTotalSamples * 1000L) / parsedSampleRate
                            }
                        }
                        channels = parsedChannels
                        bitDepth = parsedBitDepth
                        totalSamples = parsedTotalSamples
                    }
                }

                4 -> { // VORBIS_COMMENT
                    parseVorbisCommentBlock(bytes, offset, blockLength, comments)
                }
            }

            offset += blockLength
            if (isLast) break
        }

        fun firstComment(vararg keys: String): String? {
            for (k in keys) {
                val value = comments[k.uppercase(Locale.ROOT)]?.firstOrNull()?.trim()
                if (!value.isNullOrEmpty()) return value
            }
            return null
        }

        val replayGain = ReplayGainTags(
            trackGainDb = parseGainDb(firstComment("REPLAYGAIN_TRACK_GAIN")),
            trackPeak = parsePeak(firstComment("REPLAYGAIN_TRACK_PEAK")),
            albumGainDb = parseGainDb(firstComment("REPLAYGAIN_ALBUM_GAIN")),
            albumPeak = parsePeak(firstComment("REPLAYGAIN_ALBUM_PEAK"))
        )

        return ParsedAudioTags(
            format = AudioFormat.FLAC,
            title = firstComment("TITLE"),
            artist = firstComment("ARTIST"),
            albumArtist = firstComment("ALBUMARTIST", "ALBUM ARTIST"),
            album = firstComment("ALBUM"),
            trackNumber = parseNumberPrefix(firstComment("TRACKNUMBER")),
            discNumber = parseNumberPrefix(firstComment("DISCNUMBER")),
            year = parseYear(firstComment("DATE", "YEAR", "ORIGINALDATE")),
            genre = firstComment("GENRE"),
            sampleRateHz = sampleRateHz,
            bitDepth = bitDepth,
            channels = channels,
            totalSamples = totalSamples,
            durationMs = durationMs,
            replayGain = replayGain,
            rawComments = comments.mapValues { it.value.toList() }
        )
    }

    private fun parseVorbisCommentBlock(
        bytes: ByteArray,
        startOffset: Int,
        length: Int,
        outComments: MutableMap<String, MutableList<String>>
    ) {
        val end = startOffset + length
        var pos = startOffset
        if (pos + 4 > end) return

        val vendorLen = readUInt32LE(bytes, pos)
        pos += 4
        if (vendorLen < 0 || pos + vendorLen > end) return
        pos += vendorLen.toInt()

        if (pos + 4 > end) return
        val commentCount = minOf(readUInt32LE(bytes, pos), MAX_VORBIS_COMMENTS.toLong())
        pos += 4

        var i = 0L
        while (i < commentCount && pos + 4 <= end) {
            val commentLen = readUInt32LE(bytes, pos)
            pos += 4
            if (commentLen < 0L || commentLen > (end - pos).toLong()) break
            val commentStr = String(bytes, pos, commentLen.toInt(), StandardCharsets.UTF_8)
            pos += commentLen.toInt()

            val eqIdx = commentStr.indexOf('=')
            if (eqIdx > 0) {
                val key = commentStr.substring(0, eqIdx).trim().uppercase(Locale.ROOT)
                val value = commentStr.substring(eqIdx + 1)
                outComments.getOrPut(key) { mutableListOf() }.add(value)
            }
            i++
        }
    }

    private fun parseId3v2(bytes: ByteArray, fileName: String): Pair<ParsedAudioTags, Int> {
        val majorVersion = bytes[3].toInt() and 0xFF
        val flags = bytes[5].toInt() and 0xFF
        val unsync = (flags and 0x80) != 0
        val hasExtendedHeader = (flags and 0x40) != 0
        val tagSize = readSynchsafeInt(bytes, 6)
        val tagEnd = minOf(bytes.size, 10 + tagSize)

        val rawTagBody = bytes.copyOfRange(10, tagEnd)
        val body = if (unsync && majorVersion == 3) removeUnsynchronisation(rawTagBody) else rawTagBody

        var pos = 0
        if (hasExtendedHeader && body.size >= 4) {
            val extSizeLong = if (majorVersion == 4) {
                readSynchsafeInt(body, 0).toLong()
            } else {
                // ID3v2.3 extended header size excludes the 4-byte size field itself.
                4L + readUInt32BE(body, 0)
            }
            if (extSizeLong > 0L && extSizeLong <= (body.size - pos).toLong()) {
                pos += extSizeLong.toInt()
            }
        }

        var title: String? = null
        var artist: String? = null
        var albumArtist: String? = null
        var album: String? = null
        var trackNumber: Int? = null
        var discNumber: Int? = null
        var year: Int? = null
        var genre: String? = null
        val txxxMap = linkedMapOf<String, String>()
        val rawMap = linkedMapOf<String, MutableList<String>>()

        if (majorVersion == 3 || majorVersion == 4) {
            var frameCount = 0
            while (pos + 10 <= body.size && frameCount < MAX_ID3_FRAMES) {
                frameCount++
                // Padding begins with 0x00 bytes
                if (body[pos].toInt() == 0 && body[pos + 1].toInt() == 0 &&
                    body[pos + 2].toInt() == 0 && body[pos + 3].toInt() == 0
                ) {
                    break
                }

                val frameId = String(body, pos, 4, StandardCharsets.ISO_8859_1)
                if (!isValidFrameId(frameId)) break

                val frameSizeLong = if (majorVersion == 4) {
                    readSynchsafeInt(body, pos + 4).toLong()
                } else {
                    readUInt32BE(body, pos + 4)
                }
                val frameFlags = ((body[pos + 8].toInt() and 0xFF) shl 8) or (body[pos + 9].toInt() and 0xFF)
                pos += 10

                if (frameSizeLong <= 0L || frameSizeLong > (body.size - pos).toLong()) break
                val frameSize = frameSizeLong.toInt()

                var framePayload = body.copyOfRange(pos, pos + frameSize)
                pos += frameSize

                val frameUnsync = majorVersion == 4 && ((frameFlags and 0x0002) != 0)
                val hasDataLengthIndicator = majorVersion == 4 && ((frameFlags and 0x0001) != 0)
                if (hasDataLengthIndicator && framePayload.size > 4) {
                    framePayload = framePayload.copyOfRange(4, framePayload.size)
                }
                if (frameUnsync || (unsync && majorVersion == 4)) {
                    framePayload = removeUnsynchronisation(framePayload)
                }

                when (frameId) {
                    "TIT2" -> {
                        val decoded = decodeTextFrame(framePayload)
                        if (decoded != null) {
                            title = decoded
                            rawMap.getOrPut(frameId) { mutableListOf() }.add(decoded)
                        }
                    }

                    "TPE1" -> {
                        val decoded = decodeTextFrame(framePayload)
                        if (decoded != null) {
                            artist = decoded
                            rawMap.getOrPut(frameId) { mutableListOf() }.add(decoded)
                        }
                    }

                    "TPE2" -> {
                        val decoded = decodeTextFrame(framePayload)
                        if (decoded != null) {
                            albumArtist = decoded
                            rawMap.getOrPut(frameId) { mutableListOf() }.add(decoded)
                        }
                    }

                    "TALB" -> {
                        val decoded = decodeTextFrame(framePayload)
                        if (decoded != null) {
                            album = decoded
                            rawMap.getOrPut(frameId) { mutableListOf() }.add(decoded)
                        }
                    }

                    "TRCK" -> {
                        val decoded = decodeTextFrame(framePayload)
                        if (decoded != null) {
                            trackNumber = parseNumberPrefix(decoded)
                            rawMap.getOrPut(frameId) { mutableListOf() }.add(decoded)
                        }
                    }

                    "TPOS" -> {
                        val decoded = decodeTextFrame(framePayload)
                        if (decoded != null) {
                            discNumber = parseNumberPrefix(decoded)
                            rawMap.getOrPut(frameId) { mutableListOf() }.add(decoded)
                        }
                    }

                    "TDRC", "TYER" -> {
                        val decoded = decodeTextFrame(framePayload)
                        if (decoded != null) {
                            if (year == null || frameId == "TDRC") {
                                year = parseYear(decoded)
                            }
                            rawMap.getOrPut(frameId) { mutableListOf() }.add(decoded)
                        }
                    }

                    "TCON" -> {
                        val decoded = decodeTextFrame(framePayload)
                        if (decoded != null) {
                            genre = decoded
                            rawMap.getOrPut(frameId) { mutableListOf() }.add(decoded)
                        }
                    }

                    "TXXX" -> {
                        val pair = decodeTxxxFrame(framePayload)
                        if (pair != null) {
                            val key = pair.first.trim().uppercase(Locale.ROOT)
                            val value = pair.second.trim()
                            txxxMap[key] = value
                            rawMap.getOrPut("TXXX:$key") { mutableListOf() }.add(value)
                        }
                    }
                }
            }
        }

        val replayGain = ReplayGainTags(
            trackGainDb = parseGainDb(txxxMap["REPLAYGAIN_TRACK_GAIN"]),
            trackPeak = parsePeak(txxxMap["REPLAYGAIN_TRACK_PEAK"]),
            albumGainDb = parseGainDb(txxxMap["REPLAYGAIN_ALBUM_GAIN"]),
            albumPeak = parsePeak(txxxMap["REPLAYGAIN_ALBUM_PEAK"])
        )

        val inferredFormat = AudioFormat.fromExtension(fileName).let {
            if (it == AudioFormat.UNKNOWN) AudioFormat.MP3 else it
        }

        val parsed = ParsedAudioTags(
            format = inferredFormat,
            title = title,
            artist = artist,
            albumArtist = albumArtist,
            album = album,
            trackNumber = trackNumber,
            discNumber = discNumber,
            year = year,
            genre = genre,
            replayGain = replayGain,
            rawComments = rawMap.mapValues { it.value.toList() }
        )

        return parsed to tagEnd
    }

    private fun decodeTextFrame(payload: ByteArray): String? {
        if (payload.isEmpty()) return null
        val encoding = payload[0].toInt() and 0xFF
        val data = payload.copyOfRange(1, payload.size)
        val decoded = decodeEncodedBytes(encoding, data)
            .trimEnd('\u0000')
            .trim()
        return decoded.ifEmpty { null }
    }

    private fun decodeTxxxFrame(payload: ByteArray): Pair<String, String>? {
        if (payload.size < 2) return null
        val encoding = payload[0].toInt() and 0xFF
        val data = payload.copyOfRange(1, payload.size)
        val isTwoByteNull = encoding == 1 || encoding == 2

        val splitIndex = findNullTerminator(data, isTwoByteNull)
        if (splitIndex < 0) return null

        val nullLen = if (isTwoByteNull) 2 else 1
        val descBytes = data.copyOfRange(0, splitIndex)
        val valStart = minOf(data.size, splitIndex + nullLen)
        val valueBytes = data.copyOfRange(valStart, data.size)

        val description = decodeEncodedBytes(encoding, descBytes).trimEnd('\u0000')
        val value = decodeEncodedBytes(encoding, valueBytes).trimEnd('\u0000')
        if (description.isEmpty()) return null
        return description to value
    }

    private fun findNullTerminator(data: ByteArray, twoByte: Boolean): Int {
        if (!twoByte) {
            for (i in data.indices) {
                if (data[i].toInt() == 0) return i
            }
            return -1
        }
        var i = 0
        while (i + 1 < data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                return i
            }
            i += 2
        }
        return -1
    }

    private fun decodeEncodedBytes(encoding: Int, data: ByteArray): String {
        if (data.isEmpty()) return ""
        return when (encoding) {
            0 -> String(data, StandardCharsets.ISO_8859_1)
            1 -> decodeUtf16WithBom(data)
            2 -> String(data, StandardCharsets.UTF_16BE)
            3 -> String(data, StandardCharsets.UTF_8)
            else -> String(data, StandardCharsets.UTF_8)
        }
    }

    private fun decodeUtf16WithBom(data: ByteArray): String {
        if (data.size >= 2) {
            val b0 = data[0].toInt() and 0xFF
            val b1 = data[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) {
                return String(data, 2, data.size - 2, Charset.forName("UTF-16LE"))
            }
            if (b0 == 0xFE && b1 == 0xFF) {
                return String(data, 2, data.size - 2, StandardCharsets.UTF_16BE)
            }
        }
        return String(data, StandardCharsets.UTF_16)
    }

    private fun removeUnsynchronisation(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(input.size)
        var i = 0
        while (i < input.size) {
            out.write(input[i].toInt() and 0xFF)
            if ((input[i].toInt() and 0xFF) == 0xFF && i + 1 < input.size && input[i + 1].toInt() == 0x00) {
                i += 2
            } else {
                i++
            }
        }
        return out.toByteArray()
    }

    private fun mergeTags(primary: ParsedAudioTags, fallback: ParsedAudioTags): ParsedAudioTags {
        val mergedRg = ReplayGainTags(
            trackGainDb = primary.replayGain.trackGainDb ?: fallback.replayGain.trackGainDb,
            trackPeak = primary.replayGain.trackPeak ?: fallback.replayGain.trackPeak,
            albumGainDb = primary.replayGain.albumGainDb ?: fallback.replayGain.albumGainDb,
            albumPeak = primary.replayGain.albumPeak ?: fallback.replayGain.albumPeak
        )
        return primary.copy(
            title = primary.title ?: fallback.title,
            artist = primary.artist ?: fallback.artist,
            albumArtist = primary.albumArtist ?: fallback.albumArtist,
            album = primary.album ?: fallback.album,
            trackNumber = primary.trackNumber ?: fallback.trackNumber,
            discNumber = primary.discNumber ?: fallback.discNumber,
            year = primary.year ?: fallback.year,
            genre = primary.genre ?: fallback.genre,
            replayGain = mergedRg,
            rawComments = fallback.rawComments + primary.rawComments
        )
    }

    internal fun parseGainDb(raw: String?): Float? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .replace("dB", "", ignoreCase = true)
            .replace("db", "", ignoreCase = true)
            .trim()
        return cleaned.toFloatOrNull()?.takeIf { it.isFinite() }
    }

    internal fun parsePeak(raw: String?): Float? {
        if (raw.isNullOrBlank()) return null
        return raw.trim().toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }
    }

    private fun parseNumberPrefix(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val part = raw.trim().substringBefore('/').trim()
        return part.toIntOrNull()
    }

    private fun parseYear(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val match = Regex("""(\d{4})""").find(raw) ?: return null
        return match.groupValues[1].toIntOrNull()
    }

    private fun isValidFrameId(frameId: String): Boolean {
        if (frameId.length != 4) return false
        return frameId.all { it in 'A'..'Z' || it in '0'..'9' }
    }

    private fun startsWith(bytes: ByteArray, offset: Int, prefix: ByteArray): Boolean {
        if (offset < 0 || offset + prefix.size > bytes.size) return false
        for (i in prefix.indices) {
            if (bytes[offset + i] != prefix[i]) return false
        }
        return true
    }

    private fun readUInt24BE(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            (bytes[offset + 2].toInt() and 0xFF)
    }

    private fun readUInt32BE(bytes: ByteArray, offset: Int): Long {
        return ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)
    }

    private fun readUInt32LE(bytes: ByteArray, offset: Int): Long {
        return (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)
    }

    private fun readSynchsafeInt(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)
    }

    private fun readCapped(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val toRead = minOf(buf.size, maxBytes - total)
            val n = input.read(buf, 0, toRead)
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }
}
