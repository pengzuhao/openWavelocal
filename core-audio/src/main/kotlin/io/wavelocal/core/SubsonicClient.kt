package io.wavelocal.core

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom

data class SubsonicCredentials(
    val baseUrl: String,
    val username: String,
    val password: String,
    val clientName: String = "WaveLocal",
    val apiVersion: String = "1.16.1",
    val serverId: String? = null
) {
    override fun toString(): String {
        return "SubsonicCredentials(baseUrl='$baseUrl', username='$username', password='***', clientName='$clientName', apiVersion='$apiVersion')"
    }
}

data class SubsonicPingResult(
    val ok: Boolean,
    val serverVersion: String,
    val type: String?,
    val openSubsonic: Boolean
)

data class SubsonicAlbumDetail(
    val album: Album,
    val tracks: List<Track>
)

data class SubsonicSearchResult(
    val artists: List<Artist>,
    val albums: List<Album>,
    val tracks: List<Track>
)

class SubsonicException(
    val code: Int,
    message: String
) : RuntimeException("Subsonic error $code: $message")

interface SubsonicHttpTransport {
    fun get(url: String): String
}

class UrlConnectionSubsonicTransport(
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 15_000,
    private val maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES
) : SubsonicHttpTransport {
    override fun get(url: String): String {
        val parsed = URL(url)
        val scheme = parsed.protocol.lowercase()
        if (scheme != "http" && scheme != "https") {
            throw SubsonicException(0, "Unsupported URL scheme: $scheme")
        }
        val connection = (parsed.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.use { readCappedUtf8(it, maxResponseBytes) }.orEmpty()
            if (code !in 200..299) {
                throw SubsonicException(code, "HTTP $code from server")
            }
            return body
        } finally {
            connection.disconnect()
        }
    }

    private fun readCappedUtf8(input: java.io.InputStream, maxBytes: Int): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                throw SubsonicException(0, "Subsonic response exceeds max size ($maxBytes bytes)")
            }
            out.write(buf, 0, n)
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    companion object {
        private const val DEFAULT_MAX_RESPONSE_BYTES = 16 * 1024 * 1024
    }
}

/**
 * OpenSubsonic / Navidrome client using Subsonic token authentication:
 * t = md5(password + salt). Raw passwords are never placed in URLs or logged.
 */
class SubsonicClient(
    private val credentials: SubsonicCredentials,
    private val transport: SubsonicHttpTransport = UrlConnectionSubsonicTransport(),
    private val saltGenerator: () -> String = { generateSalt() }
) {

    fun buildPingUrl(salt: String = saltGenerator()): String =
        buildSignedUrl("ping", emptyMap(), salt)

    fun buildAlbumList2Url(
        type: String = "newest",
        size: Int = 40,
        offset: Int = 0,
        salt: String = saltGenerator()
    ): String = buildSignedUrl(
        endpoint = "getAlbumList2",
        params = linkedMapOf(
            "type" to type,
            "size" to size.coerceIn(1, 500).toString(),
            "offset" to offset.coerceAtLeast(0).toString()
        ),
        salt = salt
    )

    fun buildAlbumUrl(albumId: String, salt: String = saltGenerator()): String =
        buildSignedUrl("getAlbum", linkedMapOf("id" to albumId), salt)

    fun buildSearch3Url(
        query: String,
        artistCount: Int = 20,
        albumCount: Int = 20,
        songCount: Int = 50,
        salt: String = saltGenerator()
    ): String = buildSignedUrl(
        endpoint = "search3",
        params = linkedMapOf(
            "query" to query,
            "artistCount" to artistCount.coerceAtLeast(0).toString(),
            "albumCount" to albumCount.coerceAtLeast(0).toString(),
            "songCount" to songCount.coerceAtLeast(0).toString()
        ),
        salt = salt
    )

    fun buildCoverArtUrl(coverArtId: String, sizePx: Int? = 512, salt: String = saltGenerator()): String {
        val params = linkedMapOf("id" to coverArtId)
        if (sizePx != null && sizePx > 0) {
            params["size"] = sizePx.toString()
        }
        return buildSignedUrl("getCoverArt", params, salt)
    }

    fun buildStreamUrl(
        trackId: String,
        maxBitRateKbps: Int? = null,
        format: String? = null,
        salt: String = saltGenerator()
    ): String {
        val params = linkedMapOf("id" to trackId)
        if (maxBitRateKbps != null && maxBitRateKbps > 0) {
            params["maxBitRate"] = maxBitRateKbps.toString()
        }
        if (!format.isNullOrBlank()) {
            params["format"] = format
        }
        return buildSignedUrl("stream", params, salt)
    }

    fun buildSignedUrl(
        endpoint: String,
        params: Map<String, String> = emptyMap(),
        salt: String = saltGenerator()
    ): String {
        val normalizedBase = credentials.baseUrl.trim().trimEnd('/')
        val cleanEndpoint = endpoint.trim().trimStart('/').removeSuffix(".view")
        val token = computeToken(credentials.password, salt)

        val queryPairs = linkedMapOf<String, String>()
        queryPairs["u"] = credentials.username
        queryPairs["t"] = token
        queryPairs["s"] = salt
        queryPairs["v"] = credentials.apiVersion
        queryPairs["c"] = credentials.clientName
        queryPairs["f"] = "json"
        for ((k, v) in params) {
            queryPairs[k] = v
        }

        val encodedQuery = queryPairs.entries.joinToString("&") { (k, v) ->
            "${urlEncode(k)}=${urlEncode(v)}"
        }
        return "$normalizedBase/rest/$cleanEndpoint.view?$encodedQuery"
    }

    fun ping(): SubsonicPingResult = parsePingResponse(transport.get(buildPingUrl()))

    fun getAlbumList2(type: String = "newest", size: Int = 40, offset: Int = 0): List<Album> =
        parseAlbumListResponse(transport.get(buildAlbumList2Url(type, size, offset)))

    fun getAlbum(albumId: String): SubsonicAlbumDetail =
        parseAlbumResponse(transport.get(buildAlbumUrl(albumId)))

    fun search3(query: String, artistCount: Int = 20, albumCount: Int = 20, songCount: Int = 50): SubsonicSearchResult =
        parseSearch3Response(transport.get(buildSearch3Url(query, artistCount, albumCount, songCount)))

    fun parsePingResponse(json: String): SubsonicPingResult {
        val root = requireSubsonicResponse(json)
        return SubsonicPingResult(
            ok = root.string("status") == "ok",
            serverVersion = root.string("serverVersion") ?: root.string("version").orEmpty(),
            type = root.string("type"),
            openSubsonic = root.boolean("openSubsonic") ?: false
        )
    }

    fun parseAlbumListResponse(json: String): List<Album> {
        val root = requireSubsonicResponse(json)
        val container = root.obj("albumList2") ?: return emptyList()
        val albumNodes = container.array("album") ?: return emptyList()
        return albumNodes.mapNotNull { it.asObj()?.let(::mapAlbum) }
    }

    fun parseAlbumResponse(json: String): SubsonicAlbumDetail {
        val root = requireSubsonicResponse(json)
        val albumNode = root.obj("album")
            ?: throw SubsonicException(70, "Missing 'album' object in response")
        val album = mapAlbum(albumNode)
        val tracks = albumNode.array("song").orEmpty().mapNotNull { it.asObj()?.let(::mapTrack) }
        val resolvedAlbum = if (tracks.any { it.isLossless }) album.copy(isLossless = true) else album
        return SubsonicAlbumDetail(album = resolvedAlbum, tracks = tracks)
    }

    fun parseSearch3Response(json: String): SubsonicSearchResult {
        val root = requireSubsonicResponse(json)
        val sr = root.obj("searchResult3") ?: return SubsonicSearchResult(emptyList(), emptyList(), emptyList())
        val artists = sr.array("artist").orEmpty().mapNotNull { it.asObj()?.let(::mapArtist) }
        val albums = sr.array("album").orEmpty().mapNotNull { it.asObj()?.let(::mapAlbum) }
        val tracks = sr.array("song").orEmpty().mapNotNull { it.asObj()?.let(::mapTrack) }
        return SubsonicSearchResult(artists = artists, albums = albums, tracks = tracks)
    }

    private fun requireSubsonicResponse(json: String): SimpleJson.Obj {
        val top = SimpleJson.parse(json).asObj()
            ?: throw SubsonicException(0, "Invalid JSON payload")
        val response = top.obj("subsonic-response")
            ?: throw SubsonicException(0, "Missing 'subsonic-response' envelope")
        val status = response.string("status")
        if (status != "ok") {
            val err = response.obj("error")
            val code = err?.int("code") ?: 0
            val message = err?.string("message") ?: "Unknown Subsonic error"
            throw SubsonicException(code, message)
        }
        return response
    }

    private fun mapArtist(node: SimpleJson.Obj): Artist {
        return Artist(
            id = node.string("id").orEmpty(),
            name = node.string("name") ?: "Unknown Artist",
            albumCount = node.int("albumCount") ?: 0,
            coverArtId = node.string("coverArt"),
            source = TrackSource.SUBSONIC
        )
    }

    private fun mapAlbum(node: SimpleJson.Obj): Album {
        val durationSec = node.long("duration") ?: 0L
        return Album(
            id = node.string("id").orEmpty(),
            title = node.string("name") ?: node.string("title") ?: "Unknown Album",
            artist = node.string("artist") ?: "Unknown Artist",
            year = node.int("year"),
            genre = node.string("genre"),
            trackCount = node.int("songCount") ?: 0,
            durationMs = durationSec * 1000L,
            coverArtId = node.string("coverArt"),
            isLossless = false,
            source = TrackSource.SUBSONIC,
            serverId = credentials.serverId
        )
    }

    private fun mapTrack(node: SimpleJson.Obj): Track {
        val id = node.string("id").orEmpty()
        val suffix = node.string("suffix").orEmpty()
        val format = AudioFormat.fromExtension("track.$suffix")
        val durationSec = node.long("duration") ?: 0L
        val rgObj = node.obj("replayGain")
        val replayGain = if (rgObj != null) {
            ReplayGainTags(
                trackGainDb = rgObj.float("trackGain"),
                trackPeak = rgObj.float("trackPeak"),
                albumGainDb = rgObj.float("albumGain"),
                albumPeak = rgObj.float("albumPeak")
            )
        } else {
            ReplayGainTags()
        }

        return Track(
            id = id,
            title = node.string("title") ?: "Untitled",
            artist = node.string("artist") ?: "Unknown Artist",
            album = node.string("album") ?: "Unknown Album",
            albumId = node.string("albumId").orEmpty(),
            albumArtist = node.string("albumArtist") ?: node.string("artist") ?: "Unknown Artist",
            trackNumber = node.int("track") ?: 1,
            discNumber = node.int("discNumber") ?: 1,
            year = node.int("year"),
            genre = node.string("genre"),
            durationMs = durationSec * 1000L,
            uri = buildStreamUrl(id),
            format = format,
            sampleRateHz = node.int("samplingRate"),
            bitDepth = node.int("bitDepth"),
            channels = node.int("channelCount") ?: 2,
            bitrateKbps = node.int("bitRate"),
            replayGain = replayGain,
            coverArtId = node.string("coverArt"),
            source = TrackSource.SUBSONIC,
            serverId = credentials.serverId
        )
    }

    companion object {
        private val SALT_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
        private val secureRandom = SecureRandom()

        fun generateSalt(length: Int = 12): String {
            val sb = StringBuilder(length)
            repeat(length.coerceAtLeast(6)) {
                sb.append(SALT_ALPHABET[secureRandom.nextInt(SALT_ALPHABET.length)])
            }
            return sb.toString()
        }

        fun computeToken(password: String, salt: String): String = md5Hex(password + salt)

        fun md5Hex(input: String): String {
            val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(StandardCharsets.UTF_8))
            val sb = StringBuilder(digest.size * 2)
            for (b in digest) {
                val hex = (b.toInt() and 0xFF).toString(16)
                if (hex.length == 1) sb.append('0')
                sb.append(hex)
            }
            return sb.toString()
        }

        private fun urlEncode(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
    }
}

/**
 * Lightweight zero-dependency RFC 8259 JSON parser for pure JVM :core-audio.
 */
internal sealed class SimpleJson {
    data class Obj(val fields: Map<String, SimpleJson>) : SimpleJson() {
        fun obj(key: String): Obj? = fields[key] as? Obj
        fun array(key: String): List<SimpleJson>? = (fields[key] as? Arr)?.items
        fun string(key: String): String? = (fields[key] as? Str)?.value
        fun boolean(key: String): Boolean? = (fields[key] as? Bool)?.value
        fun int(key: String): Int? = (fields[key] as? Num)?.raw?.toDoubleOrNull()?.toInt()
        fun long(key: String): Long? = (fields[key] as? Num)?.raw?.toDoubleOrNull()?.toLong()
        fun float(key: String): Float? = (fields[key] as? Num)?.raw?.toFloatOrNull()
    }

    data class Arr(val items: List<SimpleJson>) : SimpleJson()
    data class Str(val value: String) : SimpleJson()
    data class Num(val raw: String) : SimpleJson()
    data class Bool(val value: Boolean) : SimpleJson()
    data object Null : SimpleJson()

    fun asObj(): Obj? = this as? Obj

    companion object {
        fun parse(input: String): SimpleJson {
            val parser = Parser(input)
            val value = parser.parseValue()
            parser.skipWhitespace()
            if (!parser.isEnd()) {
                throw IllegalArgumentException("Unexpected trailing JSON content at index ${parser.pos}")
            }
            return value
        }
    }

    private class Parser(private val src: String) {
        var pos = 0
        private var depth = 0

        fun isEnd(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        fun parseValue(): SimpleJson {
            skipWhitespace()
            if (isEnd()) throw IllegalArgumentException("Unexpected end of JSON")
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> Str(parseString())
                't' -> {
                    expectLiteral("true")
                    Bool(true)
                }
                'f' -> {
                    expectLiteral("false")
                    Bool(false)
                }
                'n' -> {
                    expectLiteral("null")
                    Null
                }
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected char '${src[pos]}' at index $pos")
            }
        }

        private fun parseObject(): Obj {
            if (++depth > MAX_JSON_DEPTH) throw IllegalArgumentException("JSON nesting exceeds max depth ($MAX_JSON_DEPTH)")
            try {
                pos++ // '{'
                skipWhitespace()
                val map = linkedMapOf<String, SimpleJson>()
                if (pos < src.length && src[pos] == '}') {
                    pos++
                    return Obj(map)
                }
                while (true) {
                    skipWhitespace()
                    if (isEnd() || src[pos] != '"') {
                        throw IllegalArgumentException("Expected object key at index $pos")
                    }
                    val key = parseString()
                    skipWhitespace()
                    if (isEnd() || src[pos] != ':') {
                        throw IllegalArgumentException("Expected ':' at index $pos")
                    }
                    pos++
                    map[key] = parseValue()
                    skipWhitespace()
                    if (isEnd()) throw IllegalArgumentException("Unterminated JSON object")
                    when (src[pos]) {
                        ',' -> pos++
                        '}' -> {
                            pos++
                            return Obj(map)
                        }
                        else -> throw IllegalArgumentException("Expected ',' or '}' at index $pos")
                    }
                }
            } finally {
                depth--
            }
        }

        private fun parseArray(): Arr {
            if (++depth > MAX_JSON_DEPTH) throw IllegalArgumentException("JSON nesting exceeds max depth ($MAX_JSON_DEPTH)")
            try {
                pos++ // '['
                skipWhitespace()
                val items = mutableListOf<SimpleJson>()
                if (pos < src.length && src[pos] == ']') {
                    pos++
                    return Arr(items)
                }
                while (true) {
                    items.add(parseValue())
                    skipWhitespace()
                    if (isEnd()) throw IllegalArgumentException("Unterminated JSON array")
                    when (src[pos]) {
                        ',' -> pos++
                        ']' -> {
                            pos++
                            return Arr(items)
                        }
                        else -> throw IllegalArgumentException("Expected ',' or ']' at index $pos")
                    }
                }
            } finally {
                depth--
            }
        }

        companion object {
            private const val MAX_JSON_DEPTH = 128
        }

        private fun parseString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) throw IllegalArgumentException("Unterminated escape")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw IllegalArgumentException("Invalid unicode escape")
                                val hex = src.substring(pos, pos + 4)
                                pos += 4
                                sb.append(hex.toInt(16).toChar())
                            }
                            else -> throw IllegalArgumentException("Invalid escape '\\$esc'")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseNumber(): Num {
            val start = pos
            if (src[pos] == '-') pos++
            while (pos < src.length && src[pos].isDigit()) pos++
            if (pos < src.length && src[pos] == '.') {
                pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                while (pos < src.length && src[pos].isDigit()) pos++
            }
            return Num(src.substring(start, pos))
        }

        private fun expectLiteral(expected: String) {
            if (!src.startsWith(expected, pos)) {
                throw IllegalArgumentException("Expected '$expected' at index $pos")
            }
            pos += expected.length
        }
    }
}
