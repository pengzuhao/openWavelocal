package io.wavelocal.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubsonicClientTest {

    private val testCreds = SubsonicCredentials(
        baseUrl = "https://music.example.test/",
        username = "demo-user",
        password = "sesame",
        serverId = "srv-1"
    )

    @Test
    fun `computes Subsonic MD5 token matching specification and never leaks raw password`() {
        // Subsonic API spec reference example: password="sesame", salt="c19b2d" -> md5("sesamec19b2d")
        val token = SubsonicClient.computeToken(password = "sesame", salt = "c19b2d")
        assertEquals("26719a1196d2a940705a59634eb18eab", token)

        val client = SubsonicClient(testCreds, saltGenerator = { "c19b2d" })
        val pingUrl = client.buildPingUrl()
        val albumListUrl = client.buildAlbumList2Url(type = "newest", size = 25, offset = 5)
        val albumUrl = client.buildAlbumUrl("alb-42")
        val searchUrl = client.buildSearch3Url(query = "miles davis", artistCount = 5, albumCount = 10, songCount = 15)
        val coverUrl = client.buildCoverArtUrl("cov-99", sizePx = 600)
        val streamUrl = client.buildStreamUrl("trk-77", maxBitRateKbps = 0, format = "raw")

        assertTrue(pingUrl.startsWith("https://music.example.test/rest/ping.view?"))
        assertTrue(pingUrl.contains("u=demo-user"))
        assertTrue(pingUrl.contains("t=26719a1196d2a940705a59634eb18eab"))
        assertTrue(pingUrl.contains("s=c19b2d"))
        assertTrue(pingUrl.contains("v=1.16.1"))
        assertTrue(pingUrl.contains("c=WaveLocal"))
        assertTrue(pingUrl.contains("f=json"))

        assertTrue(albumListUrl.contains("/rest/getAlbumList2.view?"))
        assertTrue(albumListUrl.contains("type=newest&size=25&offset=5"))

        assertTrue(albumUrl.contains("/rest/getAlbum.view?"))
        assertTrue(albumUrl.contains("id=alb-42"))

        assertTrue(searchUrl.contains("/rest/search3.view?"))
        assertTrue(searchUrl.contains("query=miles%20davis"))

        assertTrue(coverUrl.contains("/rest/getCoverArt.view?"))
        assertTrue(coverUrl.contains("id=cov-99&size=600"))

        assertTrue(streamUrl.contains("/rest/stream.view?"))
        assertTrue(streamUrl.contains("id=trk-77&format=raw"))

        // Password must never appear in any URL or credential stringification
        val allUrls = listOf(pingUrl, albumListUrl, albumUrl, searchUrl, coverUrl, streamUrl)
        for (url in allUrls) {
            assertFalse("URL must not contain raw password", url.contains("sesame"))
            assertFalse("URL must not use legacy p= auth", url.contains("&p="))
        }
        assertFalse(testCreds.toString().contains("sesame"))
        val cfg = ServerConfig("s1", "Home", ServerType.NAVIDROME_SUBSONIC, "https://music.example.test", "demo", "sesame")
        assertFalse(cfg.toString().contains("sesame"))
    }

    @Test
    fun `parses Subsonic ping, albumList2, album, and search3 JSON responses`() {
        val fakeTransport = object : SubsonicHttpTransport {
            override fun get(url: String): String = when {
                url.contains("/rest/ping.view") -> """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "version": "1.16.1",
                        "type": "navidrome",
                        "serverVersion": "0.54.3",
                        "openSubsonic": true
                      }
                    }
                """.trimIndent()

                url.contains("/rest/getAlbumList2.view") -> """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "version": "1.16.1",
                        "albumList2": {
                          "album": [
                            {
                              "id": "alb-1",
                              "name": "Kind of Blue",
                              "artist": "Miles Davis",
                              "year": 1959,
                              "genre": "Jazz",
                              "songCount": 5,
                              "duration": 2744,
                              "coverArt": "al-1"
                            }
                          ]
                        }
                      }
                    }
                """.trimIndent()

                url.contains("/rest/getAlbum.view") -> """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "version": "1.16.1",
                        "album": {
                          "id": "alb-1",
                          "name": "Kind of Blue",
                          "artist": "Miles Davis",
                          "year": 1959,
                          "songCount": 1,
                          "duration": 562,
                          "song": [
                            {
                              "id": "song-101",
                              "title": "So What",
                              "artist": "Miles Davis",
                              "album": "Kind of Blue",
                              "albumId": "alb-1",
                              "track": 1,
                              "year": 1959,
                              "duration": 562,
                              "suffix": "flac",
                              "samplingRate": 96000,
                              "bitDepth": 24,
                              "channelCount": 2,
                              "bitRate": 2860,
                              "coverArt": "al-1",
                              "replayGain": {
                                "trackGain": -4.2,
                                "trackPeak": 0.91,
                                "albumGain": -3.8,
                                "albumPeak": 0.95
                              }
                            }
                          ]
                        }
                      }
                    }
                """.trimIndent()

                url.contains("/rest/search3.view") -> """
                    {
                      "subsonic-response": {
                        "status": "ok",
                        "version": "1.16.1",
                        "searchResult3": {
                          "artist": [
                            { "id": "art-1", "name": "Miles Davis", "albumCount": 12 }
                          ],
                          "album": [
                            { "id": "alb-1", "name": "Kind of Blue", "artist": "Miles Davis", "songCount": 5 }
                          ],
                          "song": [
                            { "id": "song-101", "title": "So What", "artist": "Miles Davis", "album": "Kind of Blue", "duration": 562, "suffix": "flac" }
                          ]
                        }
                      }
                    }
                """.trimIndent()

                else -> error("Unexpected URL: $url")
            }
        }

        val client = SubsonicClient(testCreds, transport = fakeTransport, saltGenerator = { "c19b2d" })

        val ping = client.ping()
        assertTrue(ping.ok)
        assertTrue(ping.openSubsonic)
        assertEquals("navidrome", ping.type)
        assertEquals("0.54.3", ping.serverVersion)

        val albums = client.getAlbumList2()
        assertEquals(1, albums.size)
        assertEquals("Kind of Blue", albums[0].title)
        assertEquals(1959, albums[0].year)

        val detail = client.getAlbum("alb-1")
        assertTrue(detail.album.isLossless)
        assertEquals(1, detail.tracks.size)
        val track = detail.tracks[0]
        assertEquals(AudioFormat.FLAC, track.format)
        assertTrue(track.isHiRes)
        assertEquals(96_000, track.sampleRateHz)
        assertEquals(24, track.bitDepth)
        assertEquals(-4.2f, track.replayGain.trackGainDb!!, 0.001f)
        assertEquals(0.91f, track.replayGain.trackPeak!!, 0.001f)
        assertTrue(track.uri.contains("/rest/stream.view?"))
        assertTrue(track.uri.contains("id=song-101"))

        val search = client.search3("Miles")
        assertEquals(1, search.artists.size)
        assertEquals("Miles Davis", search.artists[0].name)
        assertEquals(1, search.albums.size)
        assertEquals(1, search.tracks.size)
    }

    @Test(expected = SubsonicException::class)
    fun `throws SubsonicException on failed status response`() {
        val client = SubsonicClient(testCreds)
        client.parsePingResponse(
            """
            {
              "subsonic-response": {
                "status": "failed",
                "version": "1.16.1",
                "error": { "code": 40, "message": "Wrong username or password" }
              }
            }
            """.trimIndent()
        )
    }

    @Test
    fun `parses WebDAV PROPFIND audio entries and builds Basic auth header`() {
        val header = WebDavClient.buildBasicAuthHeader("alice", "pass123")
        assertTrue(header.startsWith("Basic "))
        assertFalse(header.contains("pass123"))

        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/music/Lossless/</D:href>
              </D:response>
              <D:response>
                <D:href>/music/Lossless/01%20Solaris.flac</D:href>
                <D:propstat><D:prop><D:getcontentlength>48231100</D:getcontentlength></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/music/Lossless/cover.jpg</D:href>
                <D:propstat><D:prop><D:getcontentlength>120000</D:getcontentlength></D:prop></D:propstat>
              </D:response>
              <D:response>
                <D:href>/music/Lossless/02%20Orbit.mp3</D:href>
                <D:propstat><D:prop><D:getcontentlength>9123400</D:getcontentlength></D:prop></D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val entries = WebDavClient.parsePropfindAudioEntries(xml, "https://dav.example.test/music")
        assertEquals(2, entries.size)
        assertEquals("01 Solaris", entries[0].displayName)
        assertEquals(AudioFormat.FLAC, entries[0].format)
        assertEquals("https://dav.example.test/music/Lossless/01%20Solaris.flac", entries[0].href)
        assertEquals(48231100L, entries[0].contentLengthBytes)
        assertEquals(AudioFormat.MP3, entries[1].format)
    }
}
