package io.wavelocal.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

class WavePersistenceAndWebDavTest {

    @Test
    fun `WavePersistenceCodec round-trips all state and redacts server passwords from JSON`() {
        val track1 = Track(
            id = "t-1",
            title = "Nocturne",
            artist = "Clara",
            album = "Tape Studies",
            albumId = "alb-1",
            trackNumber = 1,
            year = 2024,
            genre = "Classical",
            durationMs = 210_000L,
            uri = "content://media/external/audio/media/42",
            format = AudioFormat.FLAC,
            sampleRateHz = 96_000,
            bitDepth = 24,
            channels = 2,
            bitrateKbps = 2800,
            replayGain = ReplayGainTags(trackGainDb = -4.2f, trackPeak = 0.96f, albumGainDb = -3.8f, albumPeak = 0.99f),
            coverArtId = "content://media/external/audio/albumart/9",
            source = TrackSource.LOCAL
        )
        val server = ServerConfig(
            id = "srv-1",
            name = "Home NAS",
            type = ServerType.WEBDAV,
            baseUrl = "https://nas.home.lan/dav",
            username = "audiophile",
            password = "SUPER_SECRET_PASSWORD_999",
            rootPath = "/Lossless"
        )
        val customPreset = EqualizerPreset(
            id = "custom-warm",
            name = "Warm Tube",
            bandGainsDb = listOf(2.5f, 2.0f, 1.0f, 0.0f, -0.5f, 0.0f, 0.5f, 1.0f, 0.5f, -0.5f),
            preampDb = -1.5f,
            isBuiltIn = false
        )
        val snapshot = WavePersistedSnapshot(
            servers = listOf(server),
            playlists = listOf(Playlist("pl-1", "Reference", listOf(track1))),
            libraryTracks = listOf(track1),
            equalizerEnabled = true,
            equalizerPreampDb = -1.5f,
            equalizerAutoHeadroom = true,
            equalizerBandGainsDb = customPreset.bandGainsDb,
            activeEqPresetId = "custom-warm",
            customEqPresets = listOf(customPreset),
            replayGainSettings = ReplayGainSettings(
                mode = ReplayGainMode.ALBUM,
                preventClipping = true,
                preampWithRgDb = 1.5f,
                preampWithoutRgDb = -2.5f
            ),
            queueTracks = listOf(track1),
            queueCurrentIndex = 0,
            queueIsShuffled = true,
            queueRepeatMode = RepeatMode.ALL
        )

        val encoded = WavePersistenceCodec.encode(snapshot)
        assertFalse("Raw password must never be serialized to JSON", encoded.contains("SUPER_SECRET_PASSWORD_999"))

        val decoded = WavePersistenceCodec.decode(encoded)
        assertEquals(1, decoded.servers.size)
        assertEquals("Home NAS", decoded.servers.first().name)
        assertEquals("", decoded.servers.first().password)
        assertEquals(1, decoded.playlists.size)
        assertEquals("Reference", decoded.playlists.first().name)
        assertEquals(1, decoded.libraryTracks.size)
        assertEquals(track1.uri, decoded.libraryTracks.first().uri)
        assertEquals(-4.2f, decoded.libraryTracks.first().replayGain.trackGainDb ?: 0f, 0.001f)
        assertEquals("custom-warm", decoded.activeEqPresetId)
        assertEquals(1, decoded.customEqPresets.size)
        assertEquals(ReplayGainMode.ALBUM, decoded.replayGainSettings.mode)
        assertEquals(1.5f, decoded.replayGainSettings.preampWithRgDb, 0.001f)
        assertEquals(1, decoded.queueTracks.size)
        assertTrue(decoded.queueIsShuffled)
        assertEquals(RepeatMode.ALL, decoded.queueRepeatMode)
    }

    @Test
    fun `WebDavClient syncAudioTracks traverses subdirectories via PROPFIND and attaches folder cover art`() {
        val rootXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/Music/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/Music/AlbumOne/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/Music/readme.txt</D:href>
                <D:propstat><D:prop><D:getcontentlength>128</D:getcontentlength></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val albumXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/Music/AlbumOne/</D:href>
                <D:propstat><D:prop><D:resourcetype><D:collection/></D:resourcetype></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/Music/AlbumOne/cover.jpg</D:href>
                <D:propstat><D:prop><D:getcontentlength>42000</D:getcontentlength></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/Music/AlbumOne/01%20-%20First%20Light.flac</D:href>
                <D:propstat><D:prop><D:getcontentlength>23000000</D:getcontentlength></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/Music/AlbumOne/02%20-%20Deep%20Echo.mp3</D:href>
                <D:propstat><D:prop><D:getcontentlength>6400000</D:getcontentlength></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val seenPropfindUrls = mutableListOf<String>()
        val fakeTransport = object : WebDavTransport {
            override fun options(url: String, authHeader: String?): Int = 200
            override fun propfind(url: String, authHeader: String?, depth: Int): WebDavHttpResponse {
                seenPropfindUrls.add(url)
                assertNotNull(authHeader)
                assertTrue(authHeader!!.startsWith("Basic "))
                return when {
                    url.endsWith("/dav/Music/") -> WebDavHttpResponse(207, rootXml)
                    url.endsWith("/dav/Music/AlbumOne/") -> WebDavHttpResponse(207, albumXml)
                    else -> WebDavHttpResponse(404, "")
                }
            }
        }

        val config = ServerConfig(
            id = "srv-wd",
            name = "NAS",
            type = ServerType.WEBDAV,
            baseUrl = "https://nas.local/dav",
            username = "audio",
            password = "pw",
            rootPath = "/Music"
        )

        val tracks = WebDavClient.syncAudioTracks(config, transport = fakeTransport, maxDepth = 2)
        assertEquals(2, seenPropfindUrls.size)
        assertEquals(2, tracks.size)
        assertEquals("First Light", tracks[0].title)
        assertEquals("AlbumOne", tracks[0].album)
        assertEquals(AudioFormat.FLAC, tracks[0].format)
        assertEquals(TrackSource.WEBDAV, tracks[0].source)
        assertEquals("https://nas.local/dav/Music/AlbumOne/cover.jpg", tracks[0].coverArtId)
        assertEquals(AudioFormat.MP3, tracks[1].format)
    }

    @Test
    fun `SocketWebDavTransport performs real HTTP PROPFIND over loopback TCP socket`() {
        val responseXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/dav/01-test.flac</D:href>
                <D:propstat><D:prop><D:getcontentlength>10485760</D:getcontentlength></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val serverSocket = ServerSocket(0)
        val port = serverSocket.localPort
        val executor = Executors.newSingleThreadExecutor()
        var receivedMethodLine = ""

        val future = executor.submit {
            serverSocket.accept().use { client ->
                val reader = client.getInputStream().bufferedReader(StandardCharsets.UTF_8)
                receivedMethodLine = reader.readLine().orEmpty()
                var contentLen = 0
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Content-Length:", ignoreCase = true)) {
                        contentLen = line.substringAfter(':').trim().toIntOrNull() ?: 0
                    }
                }
                if (contentLen > 0) {
                    val buf = CharArray(contentLen)
                    reader.read(buf)
                }
                val bodyBytes = responseXml.toByteArray(StandardCharsets.UTF_8)
                val httpResp = "HTTP/1.1 207 Multi-Status\r\n" +
                    "Content-Type: application/xml; charset=utf-8\r\n" +
                    "Content-Length: ${bodyBytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                client.getOutputStream().write(httpResp.toByteArray(StandardCharsets.US_ASCII))
                client.getOutputStream().write(bodyBytes)
                client.getOutputStream().flush()
            }
        }

        try {
            val config = ServerConfig(
                id = "srv-loop",
                name = "Loopback DAV",
                type = ServerType.WEBDAV,
                baseUrl = "http://127.0.0.1:$port",
                username = "user",
                password = "secret",
                rootPath = "/dav"
            )
            val tracks = WebDavClient.syncAudioTracks(config, transport = SocketWebDavTransport(), maxDepth = 1)
            future.get()
            assertTrue(receivedMethodLine.startsWith("PROPFIND /dav/ HTTP/1.1"))
            assertEquals(1, tracks.size)
            assertEquals("test", tracks.first().title)
            assertEquals(AudioFormat.FLAC, tracks.first().format)
        } finally {
            serverSocket.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `AudioFocusStateMachine pauses on call, ducks on transient duck, and resumes cleanly`() {
        val sm = AudioFocusStateMachine()
        sm.onFocusRequested(true)
        assertTrue(sm.state.hasFocus)
        assertEquals(1.0f, sm.state.volumeMultiplier, 0.001f)

        // Navigation prompt ducks audio
        assertEquals(AudioFocusAction.DUCK, sm.onFocusChanged(AudioFocusChange.LOSS_TRANSIENT_CAN_DUCK, isCurrentlyPlaying = true))
        assertTrue(sm.state.isDucked)
        assertEquals(AudioFocusState.DUCK_VOLUME_MULTIPLIER, sm.state.volumeMultiplier, 0.001f)

        // Prompt ends -> unduck
        assertEquals(AudioFocusAction.UNDUCK, sm.onFocusChanged(AudioFocusChange.GAIN, isCurrentlyPlaying = true))
        assertFalse(sm.state.isDucked)
        assertEquals(1.0f, sm.state.volumeMultiplier, 0.001f)

        // Phone call -> transient loss pauses and remembers to resume
        assertEquals(AudioFocusAction.PAUSE, sm.onFocusChanged(AudioFocusChange.LOSS_TRANSIENT, isCurrentlyPlaying = true))
        assertTrue(sm.state.resumeOnFocusGain)

        // Call ends -> resumes playback
        assertEquals(AudioFocusAction.RESUME, sm.onFocusChanged(AudioFocusChange.GAIN, isCurrentlyPlaying = false))
        assertFalse(sm.state.resumeOnFocusGain)

        // Permanent loss -> pause and do NOT auto-resume later
        assertEquals(AudioFocusAction.PAUSE, sm.onFocusChanged(AudioFocusChange.LOSS, isCurrentlyPlaying = true))
        assertFalse(sm.state.resumeOnFocusGain)
        assertEquals(AudioFocusAction.NONE, sm.onFocusChanged(AudioFocusChange.GAIN, isCurrentlyPlaying = false))
    }

    @Test
    fun `AudioTagParser extracts embedded cover art from FLAC METADATA_BLOCK_PICTURE`() {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
        val picBlock = ByteArrayOutputStream().apply {
            // picture type = 3 (front cover)
            write(byteArrayOf(0, 0, 0, 3))
            val mime = "image/jpeg".toByteArray(StandardCharsets.US_ASCII)
            write(byteArrayOf(0, 0, 0, mime.size.toByte()))
            write(mime)
            // description length = 0
            write(byteArrayOf(0, 0, 0, 0))
            // width, height, depth, colors (16 bytes)
            write(ByteArray(16))
            // image data length
            write(byteArrayOf(0, 0, 0, fakeJpeg.size.toByte()))
            write(fakeJpeg)
        }.toByteArray()

        val flacBytes = ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(StandardCharsets.US_ASCII))
            // last block (0x80) | type 6 (PICTURE)
            write(0x80 or 6)
            write((picBlock.size shr 16) and 0xFF)
            write((picBlock.size shr 8) and 0xFF)
            write(picBlock.size and 0xFF)
            write(picBlock)
        }.toByteArray()

        val extracted = AudioTagParser.extractEmbeddedCoverArt(flacBytes)
        assertNotNull(extracted)
        assertArrayEquals(fakeJpeg, extracted)
    }

    @Test
    fun `AudioTagParser guards FLAC PICTURE against signed Int32 length overflow`() {
        val evilPicBlock = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 0, 0, 3)) // picture type
            // mimeLen = 0x7FFFFFFF (would overflow pos + 4 + mimeLen in signed 32-bit Int)
            write(byteArrayOf(0x7F, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
            write(ByteArray(32))
        }.toByteArray()
        val flacBytes = ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(StandardCharsets.US_ASCII))
            write(0x80 or 6)
            write((evilPicBlock.size shr 16) and 0xFF)
            write((evilPicBlock.size shr 8) and 0xFF)
            write(evilPicBlock.size and 0xFF)
            write(evilPicBlock)
        }.toByteArray()

        val extracted = AudioTagParser.extractEmbeddedCoverArt(flacBytes)
        assertEquals(null, extracted)
    }

    @Test
    fun `WebDavClient blocks XXE, cross-origin credential hijacking, CRLF headers, and deep Subsonic JSON`() {
        // Positive: same-origin check accepts matching origin & default port equivalence
        assertTrue(WebDavClient.isSameOrigin("https://nas.local/dav", "https://nas.local:443/dav/song.flac"))
        // Negative: different host or downgraded scheme must fail
        assertFalse(WebDavClient.isSameOrigin("https://nas.local/dav", "https://evil.example/song.flac"))
        assertFalse(WebDavClient.isSameOrigin("https://nas.local/dav", "http://nas.local/dav/song.flac"))

        // Cross-origin href in PROPFIND is filtered out so Basic Auth is never leaked
        val crossOriginXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>https://evil.example/steal.flac</D:href>
                <D:propstat><D:prop><D:getcontentlength>1024</D:getcontentlength></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/safe%20track.flac</D:href>
                <D:propstat><D:prop><D:getcontentlength>2048</D:getcontentlength></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()
        val entries = WebDavClient.parsePropfindAudioEntries(crossOriginXml, "https://nas.local/dav")
        assertEquals(1, entries.size)
        assertEquals("https://nas.local/dav/safe%20track.flac", entries.first().href)

        // XXE payload in PROPFIND XML is blocked
        var xxeBlocked = false
        try {
            WebDavClient.parsePropfindAudioEntries("<!DOCTYPE x><D:multistatus/>", "https://nas.local/dav")
        } catch (_: SecurityException) {
            xxeBlocked = true
        }
        assertTrue("Expected XXE DOCTYPE in WebDAV XML to be blocked", xxeBlocked)

        // SocketWebDavTransport rejects CRLF injection in auth header and non-http schemes
        var crlfBlocked = false
        try {
            SocketWebDavTransport().options("http://127.0.0.1:1/dav", "Basic abc\r\nX-Evil: 1")
        } catch (_: IllegalArgumentException) {
            crlfBlocked = true
        }
        assertTrue("Expected CRLF in Authorization header to be rejected", crlfBlocked)

        var schemeBlocked = false
        try {
            SocketWebDavTransport().options("file:///etc/passwd", null)
        } catch (_: IllegalArgumentException) {
            schemeBlocked = true
        }
        assertTrue("Expected non-HTTP(S) scheme to be rejected", schemeBlocked)

        // Deeply nested JSON must throw IllegalArgumentException cleanly instead of StackOverflowError
        var depthBlocked = false
        try {
            SimpleJson.parse("[".repeat(256) + "]".repeat(256))
        } catch (_: IllegalArgumentException) {
            depthBlocked = true
        }
        assertTrue("Expected deep JSON nesting to be rejected", depthBlocked)
    }

    @Test
    fun `ReplayGainCalculator enforces clipping ceiling even on extreme peaks and handles NaN settings`() {
        // Extreme peak (10.0) requires -20 dB attenuation, below minGainDb (-18 dB): must still prevent clipping
        val res = ReplayGainCalculator.calculate(
            tags = ReplayGainTags(trackGainDb = 0f, trackPeak = 10.0f),
            settings = ReplayGainSettings(mode = ReplayGainMode.TRACK, minGainDb = -18f, maxGainDb = 12f, preventClipping = true)
        )
        assertTrue(res.clippingPrevented)
        assertTrue("Peak * linearGain must remain <= 1.0, got ${res.linearGain * 10.0f}", res.linearGain * 10.0f <= 1.0001f)

        // Non-finite settings must not throw or produce NaN
        val safeRes = ReplayGainCalculator.calculate(
            tags = ReplayGainTags(trackGainDb = Float.NaN, trackPeak = Float.POSITIVE_INFINITY),
            settings = ReplayGainSettings(minGainDb = Float.NaN, maxGainDb = Float.NaN, preampWithRgDb = Float.NaN)
        )
        assertTrue(safeRes.appliedGainDb.isFinite())
        assertTrue(safeRes.linearGain.isFinite())
    }
}
