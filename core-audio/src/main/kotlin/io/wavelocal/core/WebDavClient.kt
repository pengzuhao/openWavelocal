package io.wavelocal.core

import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Base64

data class WebDavAudioEntry(
    val href: String,
    val displayName: String,
    val format: AudioFormat,
    val contentLengthBytes: Long? = null
)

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

    fun buildBasicAuthHeader(username: String, password: String): String {
        val raw = "$username:$password".toByteArray(StandardCharsets.UTF_8)
        return "Basic " + Base64.getEncoder().encodeToString(raw)
    }

    fun resolveAudioUrl(baseUrl: String, href: String): String {
        val base = URI(baseUrl.trim().trimEnd('/') + "/")
        return base.resolve(href.trim()).toString()
    }

    fun parsePropfindAudioEntries(xml: String, baseUrl: String): List<WebDavAudioEntry> {
        val responseRegex = Regex("""<(?:\w+:)?response\b[^>]*>(.*?)</(?:\w+:)?response>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val hrefRegex = Regex("""<(?:\w+:)?href\b[^>]*>(.*?)</(?:\w+:)?href>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val lenRegex = Regex("""<(?:\w+:)?getcontentlength\b[^>]*>(\d+)</(?:\w+:)?getcontentlength>""", RegexOption.IGNORE_CASE)

        val entries = mutableListOf<WebDavAudioEntry>()
        for (match in responseRegex.findAll(xml)) {
            val block = match.groupValues[1]
            val rawHref = hrefRegex.find(block)?.groupValues?.get(1)?.trim() ?: continue
            if (rawHref.endsWith("/")) continue

            val decodedPath = URLDecoder.decode(rawHref, StandardCharsets.UTF_8.name())
            val fileName = decodedPath.substringAfterLast('/')
            val format = AudioFormat.fromExtension(fileName)
            if (format !in AUDIO_FORMATS) continue

            val length = lenRegex.find(block)?.groupValues?.get(1)?.toLongOrNull()
            entries.add(
                WebDavAudioEntry(
                    href = resolveAudioUrl(baseUrl, rawHref),
                    displayName = fileName.substringBeforeLast('.'),
                    format = format,
                    contentLengthBytes = length
                )
            )
        }
        return entries
    }

    fun testConnection(config: ServerConfig): Boolean {
        val target = config.baseUrl.trim().trimEnd('/') + "/" + config.rootPath.trim().trimStart('/')
        val connection = (URL(target).openConnection() as HttpURLConnection).apply {
            requestMethod = "OPTIONS"
            connectTimeout = 8_000
            readTimeout = 8_000
            if (config.username.isNotBlank()) {
                setRequestProperty("Authorization", buildBasicAuthHeader(config.username, config.password))
            }
        }
        return try {
            connection.responseCode in 200..299 || connection.responseCode == 207
        } finally {
            connection.disconnect()
        }
    }
}
