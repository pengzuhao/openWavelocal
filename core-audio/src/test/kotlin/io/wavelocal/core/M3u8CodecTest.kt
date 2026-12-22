package io.wavelocal.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class M3u8CodecTest {

    @Test
    fun `exports and parses M3U8 playlist with lossless round-trip`() {
        val tracks = listOf(
            Track(
                id = "1",
                title = "Blue in Green, Take 2",
                artist = "Miles Davis",
                album = "Kind of Blue",
                durationMs = 337_000L,
                uri = "/storage/emulated/0/Music/KindOfBlue/03 Blue in Green.flac",
                format = AudioFormat.FLAC
            ),
            Track(
                id = "2",
                title = "Nardis",
                artist = "Bill Evans Trio",
                album = "Explorations",
                durationMs = 349_000L,
                uri = "https://music.example.test/rest/stream.view?id=song-99",
                format = AudioFormat.FLAC
            )
        )

        val exported = M3u8Codec.export("Late Night Jazz", tracks)
        assertTrue(exported.startsWith("#EXTM3U\n"))
        assertTrue(exported.contains("#PLAYLIST:Late Night Jazz\n"))
        assertTrue(exported.contains("#EXTINF:337,Miles Davis - Blue in Green, Take 2\n"))

        val reparsed = M3u8Codec.parse(exported)
        assertEquals("Late Night Jazz", reparsed.name)
        assertEquals(2, reparsed.entries.size)

        assertEquals("Miles Davis", reparsed.entries[0].artist)
        assertEquals("Blue in Green, Take 2", reparsed.entries[0].title)
        assertEquals(337, reparsed.entries[0].durationSeconds)
        assertEquals(tracks[0].uri, reparsed.entries[0].uri)

        assertEquals("Bill Evans Trio", reparsed.entries[1].artist)
        assertEquals("Nardis", reparsed.entries[1].title)
        assertEquals(349, reparsed.entries[1].durationSeconds)
        assertEquals(tracks[1].uri, reparsed.entries[1].uri)

        val convertedTracks = M3u8Codec.toTracks(reparsed)
        assertEquals(2, convertedTracks.size)
        assertEquals(AudioFormat.FLAC, convertedTracks[0].format)
        assertEquals(337_000L, convertedTracks[0].durationMs)
    }

    @Test
    fun `parses CRLF M3U8 with BOM, comments, unknown duration, and bare paths`() {
        val raw = "\uFEFF#EXTM3U\r\n" +
            "# Comment line to ignore\r\n" +
            "#EXTINF:-1,Ambient Drift\r\n" +
            "albums/drift/01_intro.ogg\r\n" +
            "\r\n" +
            "/mnt/sd/solo_piano.flac\r\n"

        val parsed = M3u8Codec.parse(raw, fallbackName = "Fallback Mix")
        assertEquals("Fallback Mix", parsed.name)
        assertEquals(2, parsed.entries.size)
        assertEquals("Ambient Drift", parsed.entries[0].title)
        assertEquals(-1, parsed.entries[0].durationSeconds)
        assertEquals("albums/drift/01_intro.ogg", parsed.entries[0].uri)
        assertEquals("solo_piano", parsed.entries[1].title)
        assertEquals("/mnt/sd/solo_piano.flac", parsed.entries[1].uri)
    }
}
