package io.wavelocal.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackQueueTest {

    private fun sampleTracks(count: Int = 5): List<Track> = (1..count).map { i ->
        Track(
            id = "t$i",
            title = "Track $i",
            artist = "Artist $i",
            album = "Album A",
            trackNumber = i,
            durationMs = 180_000L,
            uri = "/music/track_$i.flac",
            format = AudioFormat.FLAC
        )
    }

    @Test
    fun `deterministic shuffle preserves current track at index 0 and unshuffle restores order`() {
        val tracks = sampleTracks(8)
        val queueA = PlaybackQueue()
        val queueB = PlaybackQueue()

        queueA.setQueue(tracks, startIndex = 3)
        queueB.setQueue(tracks, startIndex = 3)

        val shuffledA = queueA.setShuffle(enabled = true, seed = 42L)
        val shuffledB = queueB.setShuffle(enabled = true, seed = 42L)

        // Current track ("t4") is preserved at order index 0
        assertEquals("t4", shuffledA.currentTrack?.id)
        assertEquals(0, shuffledA.currentOrderIndex)
        assertTrue(shuffledA.isShuffled)
        assertEquals(shuffledA.playOrder, shuffledB.playOrder)
        assertEquals(tracks.size, shuffledA.orderedTracks.toSet().size)

        // Advance two tracks in shuffled mode, then unshuffle -> still on same track
        val thirdTrack = queueA.next()
        assertEquals(thirdTrack?.id, queueA.state.currentTrack?.id)

        val unshuffled = queueA.setShuffle(enabled = false)
        assertFalse(unshuffled.isShuffled)
        assertEquals(thirdTrack?.id, unshuffled.currentTrack?.id)
        assertEquals(tracks.map { it.id }, unshuffled.orderedTracks.map { it.id })
    }

    @Test
    fun `repeat modes OFF, ALL, and ONE behave accurately on next and previous`() {
        val tracks = sampleTracks(3)
        val queue = PlaybackQueue()
        queue.setQueue(tracks, startIndex = 2)

        // RepeatMode.OFF at end of queue returns null
        assertEquals(RepeatMode.OFF, queue.state.repeatMode)
        assertNull(queue.next(userInitiated = false))
        assertEquals("t3", queue.state.currentTrack?.id)

        // RepeatMode.ALL wraps around to index 0
        queue.setRepeatMode(RepeatMode.ALL)
        assertEquals("t1", queue.next(userInitiated = false)?.id)
        // Previous at index 0 wraps to last track under RepeatMode.ALL
        assertEquals("t3", queue.previous(currentPositionMs = 500L)?.id)

        // Restart threshold > 3000ms stays on current track
        assertEquals("t3", queue.previous(currentPositionMs = 9_500L)?.id)
        assertEquals(2, queue.state.currentOrderIndex)

        // RepeatMode.ONE repeats current track on auto-advance, advances on user Next
        queue.setRepeatMode(RepeatMode.ONE)
        assertEquals("t3", queue.next(userInitiated = false)?.id)
        assertEquals("t1", queue.next(userInitiated = true)?.id)
    }

    @Test
    fun `enqueueNext, enqueueLast, move, and removeAt maintain current track invariant`() {
        val tracks = sampleTracks(3)
        val extraNext = Track("tX", "Inserted Next", "Artist", "Album", durationMs = 120_000L, uri = "/x.flac")
        val extraLast = Track("tZ", "Inserted Last", "Artist", "Album", durationMs = 120_000L, uri = "/z.flac")

        val queue = PlaybackQueue()
        queue.setQueue(tracks, startIndex = 0)
        queue.enqueueNext(extraNext)
        queue.enqueueLast(extraLast)

        assertEquals(listOf("t1", "tX", "t2", "t3", "tZ"), queue.state.orderedTracks.map { it.id })
        assertEquals("t1", queue.state.currentTrack?.id)

        // Move t1 from index 0 to index 2 -> currentOrderIndex tracks it to 2
        queue.move(0, 2)
        assertEquals("t1", queue.state.currentTrack?.id)
        assertEquals(2, queue.state.currentOrderIndex)

        // Remove an item before current -> current track remains t1
        queue.removeAt(0)
        assertEquals("t1", queue.state.currentTrack?.id)
        assertEquals(1, queue.state.currentOrderIndex)
    }

    @Test
    fun `sleep timer countdown and end-of-track mode trigger cleanly`() {
        val queue = PlaybackQueue()
        queue.setQueue(sampleTracks(3), startIndex = 0)

        queue.setSleepTimerMs(10_000L)
        assertTrue(queue.state.sleepTimer.isActive)
        assertFalse(queue.tickSleepTimer(4_000L))
        assertEquals(6_000L, queue.state.sleepTimer.remainingMs)
        assertTrue(queue.tickSleepTimer(6_000L))
        assertFalse(queue.state.sleepTimer.isActive)

        // End-of-current-track mode stops automatic advance on track finish
        queue.setSleepAtEndOfTrack()
        assertTrue(queue.state.sleepTimer.endOfCurrentTrack)
        assertNull(queue.next(userInitiated = false))
        assertFalse(queue.state.sleepTimer.isActive)
    }
}
