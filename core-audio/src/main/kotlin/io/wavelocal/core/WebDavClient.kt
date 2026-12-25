package io.wavelocal.core

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

data class WebDavAudioEntry(
    val href: String,
    val displayName: String,
    val format: AudioFormat,
    val contentLengthBytes: Long? = null,
    val parentFolderName: String? = null
)

data class WebDavHttpResponse(
    val statusCode: Int,
    val body: String
)

interface WebDavTransport {
    fun options(url: String, authHeader: String?): Int
    fun propfind(url: String, authHeader: String?, depth: Int = 1): WebDavHttpResponse
}

/**
 * Pure JVM/Android RFC 4918 HTTP/HTTPS WebDAV transport using Socket/SSLSocket so
 * non-standard HTTP methods like PROPFIND work reliably on Android and JDK 17
 * without HttpURLConnection ProtocolException restrictions.
 */
class SocketWebDavTransport(
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 15_000
) : WebDavTransport {

    override fun options(url: String, authHeader: String?): Int {
        return execute("OPTIONS", url, authHeader, emptyMap(), null).statusCode
    }

    override fun propfind(url: String, authHeader: String?, depth: Int): WebDavHttpResponse {
        val body = """
            <?xml version="1.0" encoding="utf-8" ?>
            <D:propfind xmlns:D="DAV:">
              <D:prop>
                <D:resourcetype/>
                <D:getcontentlength/>
                <D:getcontenttype/>
                <D:displayname/>
              </D:prop>
            </D:propfind>
        """.trimIndent()
        return execute(
            method = "PROPFIND",
            url = url,
            authHeader = authHeader,
            extraHeaders = mapOf(
                "Depth" to depth.coerceIn(0, 1).toString(),
                "Content-Type" to "application/xml; charset=utf-8"
            ),
            requestBody = body.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private fun execute(
        method: String,
        url: String,
        authHeader: String?,
        extraHeaders: Map<String, String>,
        requestBody: ByteArray?
    ): WebDavHttpResponse {
        require(method.isNotEmpty() && method.all { it in 'A'..'Z' || it == '-' }) {
            "Invalid HTTP method: $method"
        }
        val uri = URI(url)
        val scheme = uri.scheme?.lowercase() ?: throw IllegalArgumentException("Missing scheme in $url")
        if (scheme != "http" && scheme != "https") {
            throw IllegalArgumentException("Unsupported WebDAV URL scheme: $scheme")
        }
        val host = uri.host ?: throw IllegalArgumentException("Missing host in $url")
        val isHttps = scheme == "https"
        val port = if (uri.port > 0) uri.port else if (isHttps) 443 else 80
        val path = buildString {
            append(uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/")
            if (!uri.rawQuery.isNullOrEmpty()) {
                append("?").append(uri.rawQuery)
            }
        }
        require(!path.contains('\r') && !path.contains('\n')) { "Invalid CRLF in WebDAV request path" }
        if (!authHeader.isNullOrBlank()) {
            require(!authHeader.contains('\r') && !authHeader.contains('\n')) {
                "Invalid CRLF in WebDAV Authorization header"
            }
        }
        extraHeaders.forEach { (k, v) ->
            require(!k.contains('\r') && !k.contains('\n') && !v.contains('\r') && !v.contains('\n')) {
                "Invalid CRLF in WebDAV HTTP header"
            }
        }
        val hostHeader = if ((isHttps && port == 443) || (!isHttps && port == 80)) host else "$host:$port"

        val socket: Socket = if (isHttps) {
            val sslSocket = SSLSocketFactory.getDefault().createSocket() as SSLSocket
            sslSocket.connect(java.net.InetSocketAddress(host, port), connectTimeoutMs)
            sslSocket.soTimeout = readTimeoutMs
            val sslParams = sslSocket.sslParameters
            runCatching { sslParams.serverNames = listOf(SNIHostName(host)) }
            sslSocket.sslParameters = sslParams
            sslSocket.startHandshake()
            val verifier = HttpsURLConnection.getDefaultHostnameVerifier()
            if (!verifier.verify(host, sslSocket.session)) {
                sslSocket.close()
                throw javax.net.ssl.SSLPeerUnverifiedException("Hostname verification failed for $host")
            }
            sslSocket
        } else {
            Socket().apply {
                connect(java.net.InetSocketAddress(host, port), connectTimeoutMs)
                soTimeout = readTimeoutMs
            }
        }

        socket.use { sock ->
            val reqBuilder = StringBuilder()
            reqBuilder.append("$method $path HTTP/1.1\r\n")
            reqBuilder.append("Host: $hostHeader\r\n")
            reqBuilder.append("User-Agent: WaveLocal/1.0\r\n")
            reqBuilder.append("Connection: close\r\n")
            if (!authHeader.isNullOrBlank()) {
                reqBuilder.append("Authorization: $authHeader\r\n")
            }
            extraHeaders.forEach { (k, v) ->
                reqBuilder.append("$k: $v\r\n")
            }
            if (requestBody != null) {
                reqBuilder.append("Content-Length: ${requestBody.size}\r\n")
            } else {
                reqBuilder.append("Content-Length: 0\r\n")
            }
            reqBuilder.append("\r\n")

            val out = sock.getOutputStream()
            out.write(reqBuilder.toString().toByteArray(StandardCharsets.US_ASCII))
            if (requestBody != null && requestBody.isNotEmpty()) {
                out.write(requestBody)
            }
            out.flush()

            val input = BufferedInputStream(sock.getInputStream())
            val statusLine = readAsciiLine(input) ?: return WebDavHttpResponse(0, "")
            val statusCode = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0

            val headers = linkedMapOf<String, String>()
            var headerCount = 0
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                if (++headerCount > MAX_HEADER_COUNT) {
                    throw IllegalStateException("HTTP response exceeds max header count ($MAX_HEADER_COUNT)")
                }
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase()
                    val value = line.substring(colon + 1).trim()
                    headers[key] = value
                }
            }

            val transferEncoding = headers["transfer-encoding"]?.lowercase().orEmpty()
            val contentLength = headers["content-length"]?.toIntOrNull()
            val bodyBytes = when {
                transferEncoding.contains("chunked") -> readChunkedBody(input)
                contentLength != null && contentLength >= 0 -> readFixedBytes(input, contentLength)
                else -> readAllRemaining(input)
            }
            return WebDavHttpResponse(statusCode, String(bodyBytes, StandardCharsets.UTF_8))
        }
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                if (buf.size() >= MAX_HEADER_LINE_BYTES) {
                    throw IllegalStateException("HTTP header line exceeds max length ($MAX_HEADER_LINE_BYTES bytes)")
                }
                buf.write(b)
            }
            b = input.read()
        }
        return String(buf.toByteArray(), StandardCharsets.US_ASCII)
    }

    private fun readFixedBytes(input: BufferedInputStream, length: Int): ByteArray {
        val capped = length.coerceAtMost(MAX_RESPONSE_BYTES)
        val out = ByteArrayOutputStream(capped)
        val buf = ByteArray(8192)
        var remaining = capped
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size, remaining))
            if (n <= 0) break
            out.write(buf, 0, n)
            remaining -= n
        }
        return out.toByteArray()
    }

    private fun readChunkedBody(input: BufferedInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (out.size() < MAX_RESPONSE_BYTES) {
            val sizeLine = readAsciiLine(input)?.substringBefore(';')?.trim() ?: break
            if (sizeLine.isEmpty() || sizeLine.startsWith("-") || sizeLine.startsWith("+")) {
                throw IllegalStateException("Invalid HTTP chunk size: $sizeLine")
            }
            val chunkSize = sizeLine.toIntOrNull(16)
                ?: throw IllegalStateException("Malformed HTTP chunk size: $sizeLine")
            if (chunkSize < 0) {
                throw IllegalStateException("Negative HTTP chunk size: $chunkSize")
            }
            if (chunkSize == 0) break
            var remaining = chunkSize
            val buf = ByteArray(minOf(8192, chunkSize))
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(buf.size, remaining))
                if (n <= 0) break
                if (out.size() < MAX_RESPONSE_BYTES) {
                    val toWrite = minOf(n, MAX_RESPONSE_BYTES - out.size())
                    out.write(buf, 0, toWrite)
                }
                remaining -= n
            }
            readAsciiLine(input) // trailing CRLF after chunk
        }
        return out.toByteArray()
    }

    private fun readAllRemaining(input: BufferedInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < MAX_RESPONSE_BYTES) {
            val n = input.read(buf, 0, minOf(buf.size, MAX_RESPONSE_BYTES - out.size()))
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    companion object {
        private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        private const val MAX_HEADER_LINE_BYTES = 16 * 1024
        private const val MAX_HEADER_COUNT = 256
    }
}

/**
 * WebDAV client helper for browsing remote audio folders (PROPFIND) and resolving
 * audio file URLs without logging raw credentials.
 */
object WebDavClient {

    private val AUDIO_FORMATS = setOf(
        AudioFormat.FLAC,
        AudioFormat.WAV,
        AudioFormat.ALAC,
        AudioFormat.MP3,
        AudioFormat.M4A,
        AudioFormat.OGG,
        AudioFormat.OPUS
    )

    private val COVER_FILE_NAMES = setOf(
        "cover.jpg", "cover.jpeg", "cover.png", "cover.webp",
        "folder.jpg", "folder.jpeg", "folder.png",
        "front.jpg", "front.png", "album.jpg", "album.png"
    )

    private val RESPONSE_REGEX = Regex(
        """<(?:\w+:)?response\b[^>]*>(.*?)</(?:\w+:)?response>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val HREF_REGEX = Regex(
        """<(?:\w+:)?href\b[^>]*>(.*?)</(?:\w+:)?href>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val LEN_REGEX = Regex(
        """<(?:\w+:)?getcontentlength\b[^>]*>(\d+)</(?:\w+:)?getcontentlength>""",
        RegexOption.IGNORE_CASE
    )
    private val COLLECTION_REGEX = Regex(
        """<(?:\w+:)?collection\b[^>]*/?>""",
        RegexOption.IGNORE_CASE
    )

    fun buildBasicAuthHeader(username: String, password: String): String {
        val raw = "$username:$password".toByteArray(StandardCharsets.UTF_8)
        return "Basic " + Base64.getEncoder().encodeToString(raw)
    }

    fun buildTargetUrl(config: ServerConfig): String {
        val base = config.baseUrl.trim().trimEnd('/')
        val root = config.rootPath.trim().trim('/')
        return if (root.isEmpty()) "$base/" else "$base/$root/"
    }

    fun resolveAudioUrl(baseUrl: String, href: String): String {
        val base = URI(baseUrl.trim().trimEnd('/') + "/")
        val unescapedHref = decodeBasicXmlEntities(href.trim())
        return base.resolve(unescapedHref).toString()
    }

    /**
     * Verifies [candidateUrl] shares exact scheme, host (case-insensitive), and effective port
     * with [originUrl], preventing cross-origin credential leakage on WebDAV Basic Auth requests.
     */
    fun isSameOrigin(originUrl: String, candidateUrl: String): Boolean {
        return runCatching {
            val origin = URI(originUrl.trim())
            val candidate = URI(candidateUrl.trim())
            val oScheme = origin.scheme?.lowercase() ?: return@runCatching false
            val cScheme = candidate.scheme?.lowercase() ?: return@runCatching false
            if (oScheme != cScheme) return@runCatching false
            val oHost = origin.host?.lowercase() ?: return@runCatching false
            val cHost = candidate.host?.lowercase() ?: return@runCatching false
            if (oHost != cHost) return@runCatching false
            effectivePort(oScheme, origin.port) == effectivePort(cScheme, candidate.port)
        }.getOrDefault(false)
    }

    private fun effectivePort(scheme: String, port: Int): Int = when {
        port > 0 -> port
        scheme == "https" -> 443
        scheme == "http" -> 80
        else -> -1
    }

    private fun rejectXxePayload(xml: String) {
        if (xml.contains("<!DOCTYPE", ignoreCase = true) || xml.contains("<!ENTITY", ignoreCase = true)) {
            throw SecurityException("Blocked XML DOCTYPE/ENTITY declaration (XXE protection)")
        }
    }

    private fun decodeBasicXmlEntities(value: String): String = value
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")

    fun parsePropfindAudioEntries(xml: String, baseUrl: String): List<WebDavAudioEntry> {
        rejectXxePayload(xml)
        val entries = mutableListOf<WebDavAudioEntry>()
        for (match in RESPONSE_REGEX.findAll(xml)) {
            val block = match.groupValues[1]
            val rawHref = HREF_REGEX.find(block)?.groupValues?.get(1)?.trim() ?: continue
            if (rawHref.endsWith("/") || COLLECTION_REGEX.containsMatchIn(block)) continue

            val resolvedHref = runCatching { resolveAudioUrl(baseUrl, rawHref) }.getOrNull() ?: continue
            if (!isSameOrigin(baseUrl, resolvedHref)) continue

            val unescapedHref = decodeBasicXmlEntities(rawHref)
            val decodedPath = runCatching {
                URLDecoder.decode(unescapedHref.replace("+", "%2B"), StandardCharsets.UTF_8.name())
            }.getOrDefault(unescapedHref)
            val fileName = decodedPath.substringAfterLast('/')
            val format = AudioFormat.fromExtension(fileName)
            if (format !in AUDIO_FORMATS) continue

            val segments = decodedPath.trim('/').split('/').filter { it.isNotBlank() }
            val parentFolder = if (segments.size >= 2) segments[segments.size - 2] else null
            val length = LEN_REGEX.find(block)?.groupValues?.get(1)?.toLongOrNull()
            entries.add(
                WebDavAudioEntry(
                    href = resolvedHref,
                    displayName = fileName.substringBeforeLast('.'),
                    format = format,
                    contentLengthBytes = length,
                    parentFolderName = parentFolder
                )
            )
        }
        return entries
    }

    fun parsePropfindSubdirectories(xml: String, baseUrl: String, currentDirUrl: String): List<String> {
        rejectXxePayload(xml)
        val normalizedCurrent = normalizeDirUrl(currentDirUrl)
        val subdirs = mutableListOf<String>()
        for (match in RESPONSE_REGEX.findAll(xml)) {
            val block = match.groupValues[1]
            val rawHref = HREF_REGEX.find(block)?.groupValues?.get(1)?.trim() ?: continue
            val isDir = rawHref.endsWith("/") || COLLECTION_REGEX.containsMatchIn(block)
            if (!isDir) continue
            val resolvedRaw = runCatching { resolveAudioUrl(baseUrl, rawHref) }.getOrNull() ?: continue
            if (!isSameOrigin(baseUrl, resolvedRaw)) continue
            val resolved = normalizeDirUrl(resolvedRaw)
            if (resolved != normalizedCurrent && resolved.startsWith(normalizedCurrent)) {
                subdirs.add(resolved)
            }
        }
        return subdirs.distinct()
    }

    fun parsePropfindCoverArtUrl(xml: String, baseUrl: String): String? {
        rejectXxePayload(xml)
        for (match in RESPONSE_REGEX.findAll(xml)) {
            val block = match.groupValues[1]
            val rawHref = HREF_REGEX.find(block)?.groupValues?.get(1)?.trim() ?: continue
            if (rawHref.endsWith("/")) continue
            val resolvedHref = runCatching { resolveAudioUrl(baseUrl, rawHref) }.getOrNull() ?: continue
            if (!isSameOrigin(baseUrl, resolvedHref)) continue
            val unescapedHref = decodeBasicXmlEntities(rawHref)
            val decoded = runCatching {
                URLDecoder.decode(unescapedHref.replace("+", "%2B"), StandardCharsets.UTF_8.name())
            }.getOrDefault(unescapedHref)
            val fileName = decoded.substringAfterLast('/').lowercase()
            if (fileName in COVER_FILE_NAMES) {
                return resolvedHref
            }
        }
        return null
    }

    fun testConnection(
        config: ServerConfig,
        transport: WebDavTransport = SocketWebDavTransport()
    ): Boolean {
        val target = buildTargetUrl(config)
        val auth = if (config.username.isNotBlank()) buildBasicAuthHeader(config.username, config.password) else null
        val code = transport.options(target, auth)
        return code in 200..299 || code == 207
    }

    /**
     * Performs real RFC 4918 WebDAV PROPFIND directory sync starting at [ServerConfig.rootPath],
     * descending up to [maxDepth] folder levels to discover lossless/compressed audio files
     * and folder cover art (cover.jpg / folder.jpg).
     */
    fun syncAudioTracks(
        config: ServerConfig,
        transport: WebDavTransport = SocketWebDavTransport(),
        maxDepth: Int = 2,
        maxDirectories: Int = 24
    ): List<Track> {
        val rootUrl = buildTargetUrl(config)
        val auth = if (config.username.isNotBlank()) buildBasicAuthHeader(config.username, config.password) else null

        val visited = linkedSetOf<String>()
        val queue = ArrayDeque<Pair<String, Int>>()
        queue.add(normalizeDirUrl(rootUrl) to 0)

        val tracks = mutableListOf<Track>()
        while (queue.isNotEmpty() && visited.size < maxDirectories) {
            val (dirUrl, depth) = queue.removeFirst()
            if (!visited.add(dirUrl)) continue

            val response = transport.propfind(dirUrl, auth, depth = 1)
            if (response.statusCode !in 200..299 && response.statusCode != 207) {
                if (depth == 0) {
                    throw IllegalStateException("WebDAV PROPFIND failed with HTTP ${response.statusCode}")
                }
                continue
            }

            val folderCoverUrl = parsePropfindCoverArtUrl(response.body, dirUrl)
            val audioEntries = parsePropfindAudioEntries(response.body, dirUrl)
            audioEntries.forEachIndexed { idx, entry ->
                tracks.add(entryToTrack(entry, config, trackIndex = idx + 1, coverArtUrl = folderCoverUrl))
            }

            if (depth + 1 < maxDepth) {
                val subdirs = parsePropfindSubdirectories(response.body, dirUrl, dirUrl)
                for (sub in subdirs) {
                    if (sub !in visited) {
                        queue.add(sub to (depth + 1))
                    }
                }
            }
        }

        return tracks.distinctBy { it.uri }
    }

    private fun entryToTrack(
        entry: WebDavAudioEntry,
        config: ServerConfig,
        trackIndex: Int,
        coverArtUrl: String?
    ): Track {
        val albumName = entry.parentFolderName?.takeIf { it.isNotBlank() } ?: config.name.ifBlank { "WebDAV" }
        val cleanTitle = entry.displayName
            .replace(Regex("""^\d{1,3}[\s._-]+"""), "")
            .ifBlank { entry.displayName }
        val parsedTrackNum = Regex("""^(\d{1,3})[\s._-]""").find(entry.displayName)
            ?.groupValues?.get(1)?.toIntOrNull() ?: trackIndex
        val estimatedDurationMs = estimateDurationMs(entry.format, entry.contentLengthBytes)

        return Track(
            id = "wd-${config.id}-${entry.href.hashCode().toUInt().toString(16)}",
            title = cleanTitle,
            artist = config.name.ifBlank { "WebDAV Audio" },
            album = albumName,
            albumId = "wd-alb-${config.id}-${albumName.lowercase().hashCode().toUInt().toString(16)}",
            trackNumber = parsedTrackNum,
            durationMs = estimatedDurationMs,
            uri = entry.href,
            format = entry.format,
            coverArtId = coverArtUrl,
            source = TrackSource.WEBDAV,
            serverId = config.id
        )
    }

    private fun estimateDurationMs(format: AudioFormat, sizeBytes: Long?): Long {
        if (sizeBytes == null || sizeBytes <= 0L) return 180_000L
        val estimatedBytesPerSec = when (format) {
            AudioFormat.WAV -> 176_400L
            AudioFormat.FLAC, AudioFormat.ALAC -> 115_000L
            AudioFormat.MP3, AudioFormat.M4A, AudioFormat.OGG, AudioFormat.OPUS -> 32_000L
            AudioFormat.UNKNOWN -> 40_000L
        }
        return ((sizeBytes * 1000L) / estimatedBytesPerSec).coerceIn(10_000L, 7_200_000L)
    }

    private fun normalizeDirUrl(url: String): String = url.trim().trimEnd('/') + "/"
}
