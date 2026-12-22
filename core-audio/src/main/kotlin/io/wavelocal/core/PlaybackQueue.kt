package io.wavelocal.core

import kotlin.random.Random

enum class RepeatMode {
    OFF,
    ALL,
    ONE
}

data class SleepTimerState(
    val remainingMs: Long = 0L,
    val endOfCurrentTrack: Boolean = false
) {
    val isActive: Boolean
        get() = remainingMs > 0L || endOfCurrentTrack
}

data class QueueState(
    val originalTracks: List<Track> = emptyList(),
    val playOrder: List<Int> = emptyList(),
    val currentOrderIndex: Int = -1,
    val isShuffled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val sleepTimer: SleepTimerState = SleepTimerState()
) {
    val orderedTracks: List<Track>
        get() = playOrder.map { originalTracks[it] }

    val currentTrack: Track?
        get() = if (currentOrderIndex in playOrder.indices) {
            originalTracks[playOrder[currentOrderIndex]]
        } else {
            null
        }

    val size: Int
        get() = playOrder.size

    val isEmpty: Boolean
        get() = playOrder.isEmpty()

    val hasNext: Boolean
        get() = when {
            isEmpty -> false
            repeatMode == RepeatMode.ALL || repeatMode == RepeatMode.ONE -> true
            else -> currentOrderIndex + 1 < playOrder.size
        }

    val hasPrevious: Boolean
        get() = when {
            isEmpty -> false
            repeatMode == RepeatMode.ALL -> true
            else -> currentOrderIndex > 0
        }
}

/**
 * Lossless playback queue engine supporting deterministic shuffle (preserving the
 * currently playing track at index 0), RepeatMode (OFF / ALL / ONE), queue editing,
 * and sleep timer countdown / end-of-track pause.
 */
class PlaybackQueue(initialState: QueueState = QueueState()) {

    private var _state: QueueState = initialState
    val state: QueueState
        get() = _state

    fun setQueue(tracks: List<Track>, startIndex: Int = 0, preserveShuffle: Boolean = false, seed: Long = DEFAULT_SHUFFLE_SEED): QueueState {
        if (tracks.isEmpty()) {
            _state = _state.copy(
                originalTracks = emptyList(),
                playOrder = emptyList(),
                currentOrderIndex = -1
            )
            return _state
        }
        val clampedStart = startIndex.coerceIn(0, tracks.lastIndex)
        val sequential = tracks.indices.toList()
        _state = _state.copy(
            originalTracks = tracks.toList(),
            playOrder = sequential,
            currentOrderIndex = clampedStart,
            isShuffled = false
        )
        if (preserveShuffle) {
            setShuffle(enabled = true, seed = seed)
        }
        return _state
    }

    fun enqueueNext(track: Track): QueueState {
        if (_state.isEmpty) {
            return setQueue(listOf(track), 0)
        }
        val updatedTracks = _state.originalTracks + track
        val newTrackOriginalIndex = updatedTracks.lastIndex
        val insertPos = (_state.currentOrderIndex + 1).coerceIn(0, _state.playOrder.size)
        val updatedOrder = _state.playOrder.toMutableList().apply {
            add(insertPos, newTrackOriginalIndex)
        }
        _state = _state.copy(
            originalTracks = updatedTracks,
            playOrder = updatedOrder
        )
        return _state
    }

    fun enqueueLast(track: Track): QueueState {
        if (_state.isEmpty) {
            return setQueue(listOf(track), 0)
        }
        val updatedTracks = _state.originalTracks + track
        val newTrackOriginalIndex = updatedTracks.lastIndex
        _state = _state.copy(
            originalTracks = updatedTracks,
            playOrder = _state.playOrder + newTrackOriginalIndex
        )
        return _state
    }

    fun removeAt(orderIndex: Int): QueueState {
        if (orderIndex !in _state.playOrder.indices) return _state
        val removedOriginalIdx = _state.playOrder[orderIndex]
        val remainingOriginal = _state.originalTracks.toMutableList().apply {
            removeAt(removedOriginalIdx)
        }
        val updatedOrder = _state.playOrder
            .filterIndexed { idx, _ -> idx != orderIndex }
            .map { origIdx -> if (origIdx > removedOriginalIdx) origIdx - 1 else origIdx }

        val updatedCurrent = when {
            updatedOrder.isEmpty() -> -1
            orderIndex < _state.currentOrderIndex -> _state.currentOrderIndex - 1
            orderIndex == _state.currentOrderIndex -> _state.currentOrderIndex.coerceAtMost(updatedOrder.lastIndex)
            else -> _state.currentOrderIndex
        }

        _state = _state.copy(
            originalTracks = remainingOriginal,
            playOrder = updatedOrder,
            currentOrderIndex = updatedCurrent
        )
        return _state
    }

    fun move(fromOrderIndex: Int, toOrderIndex: Int): QueueState {
        if (fromOrderIndex !in _state.playOrder.indices || toOrderIndex !in _state.playOrder.indices) {
            return _state
        }
        if (fromOrderIndex == toOrderIndex) return _state

        val mutableOrder = _state.playOrder.toMutableList()
        val movedItem = mutableOrder.removeAt(fromOrderIndex)
        mutableOrder.add(toOrderIndex, movedItem)

        val current = _state.currentOrderIndex
        val updatedCurrent = when {
            current == fromOrderIndex -> toOrderIndex
            fromOrderIndex < current && toOrderIndex >= current -> current - 1
            fromOrderIndex > current && toOrderIndex <= current -> current + 1
            else -> current
        }

        _state = _state.copy(
            playOrder = mutableOrder,
            currentOrderIndex = updatedCurrent
        )
        return _state
    }

    fun jumpTo(orderIndex: Int): Track? {
        if (orderIndex !in _state.playOrder.indices) return null
        _state = _state.copy(currentOrderIndex = orderIndex)
        return _state.currentTrack
    }

    /**
     * Advances to the next track.
     * - When [userInitiated] is false (track ended naturally): RepeatMode.ONE repeats the current track.
     * - When [userInitiated] is true (user pressed Next): RepeatMode.ONE advances to the next track (wrapping if needed).
     */
    fun next(userInitiated: Boolean = true): Track? {
        if (_state.isEmpty) return null

        if (!userInitiated && _state.sleepTimer.endOfCurrentTrack) {
            _state = _state.copy(sleepTimer = SleepTimerState())
            return null
        }

        if (!userInitiated && _state.repeatMode == RepeatMode.ONE) {
            return _state.currentTrack
        }

        val nextIdx = _state.currentOrderIndex + 1
        return when {
            nextIdx < _state.playOrder.size -> {
                _state = _state.copy(currentOrderIndex = nextIdx)
                _state.currentTrack
            }
            _state.repeatMode == RepeatMode.ALL || (_state.repeatMode == RepeatMode.ONE && userInitiated) -> {
                _state = _state.copy(currentOrderIndex = 0)
                _state.currentTrack
            }
            else -> null
        }
    }

    /**
     * Moves to the previous track.
     * If [currentPositionMs] > [restartThresholdMs], callers should restart the current track;
     * this method returns the current track without changing the index in that case.
     */
    fun previous(currentPositionMs: Long = 0L, restartThresholdMs: Long = 3_000L): Track? {
        if (_state.isEmpty) return null
        if (currentPositionMs > restartThresholdMs) {
            return _state.currentTrack
        }
        val prevIdx = _state.currentOrderIndex - 1
        return when {
            prevIdx >= 0 -> {
                _state = _state.copy(currentOrderIndex = prevIdx)
                _state.currentTrack
            }
            _state.repeatMode == RepeatMode.ALL -> {
                _state = _state.copy(currentOrderIndex = _state.playOrder.lastIndex)
                _state.currentTrack
            }
            else -> _state.currentTrack
        }
    }

    /**
     * Enables or disables deterministic shuffle.
     * Enabling shuffle always pins the currently playing track to order index 0,
     * and shuffles all remaining tracks deterministically with [seed].
     * Disabling shuffle restores sequential original order while preserving the current track.
     */
    fun setShuffle(enabled: Boolean, seed: Long = DEFAULT_SHUFFLE_SEED): QueueState {
        if (_state.isEmpty) {
            _state = _state.copy(isShuffled = enabled)
            return _state
        }

        val currentOrigIndex = if (_state.currentOrderIndex in _state.playOrder.indices) {
            _state.playOrder[_state.currentOrderIndex]
        } else {
            0
        }

        if (enabled) {
            val others = _state.originalTracks.indices
                .filter { it != currentOrigIndex }
                .toMutableList()
            val rng = Random(seed)
            for (i in others.lastIndex downTo 1) {
                val j = rng.nextInt(i + 1)
                val tmp = others[i]
                others[i] = others[j]
                others[j] = tmp
            }
            val newOrder = listOf(currentOrigIndex) + others
            _state = _state.copy(
                playOrder = newOrder,
                currentOrderIndex = 0,
                isShuffled = true
            )
        } else {
            val sequential = _state.originalTracks.indices.toList()
            _state = _state.copy(
                playOrder = sequential,
                currentOrderIndex = currentOrigIndex,
                isShuffled = false
            )
        }
        return _state
    }

    fun setRepeatMode(mode: RepeatMode): QueueState {
        _state = _state.copy(repeatMode = mode)
        return _state
    }

    fun cycleRepeatMode(): QueueState {
        val nextMode = when (_state.repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        return setRepeatMode(nextMode)
    }

    fun setSleepTimerMinutes(minutes: Int): QueueState {
        val ms = (minutes.coerceAtLeast(0)) * 60_000L
        _state = _state.copy(sleepTimer = SleepTimerState(remainingMs = ms, endOfCurrentTrack = false))
        return _state
    }

    fun setSleepTimerMs(durationMs: Long): QueueState {
        _state = _state.copy(
            sleepTimer = SleepTimerState(
                remainingMs = durationMs.coerceAtLeast(0L),
                endOfCurrentTrack = false
            )
        )
        return _state
    }

    fun setSleepAtEndOfTrack(): QueueState {
        _state = _state.copy(sleepTimer = SleepTimerState(remainingMs = 0L, endOfCurrentTrack = true))
        return _state
    }

    fun cancelSleepTimer(): QueueState {
        _state = _state.copy(sleepTimer = SleepTimerState())
        return _state
    }

    /**
     * Advances the countdown sleep timer by [elapsedMs].
     * Returns true if the timer just expired and playback should pause.
     */
    fun tickSleepTimer(elapsedMs: Long): Boolean {
        val timer = _state.sleepTimer
        if (timer.remainingMs <= 0L || elapsedMs <= 0L) return false
        val nextRemaining = (timer.remainingMs - elapsedMs).coerceAtLeast(0L)
        _state = _state.copy(sleepTimer = timer.copy(remainingMs = nextRemaining))
        return nextRemaining == 0L
    }

    companion object {
        const val DEFAULT_SHUFFLE_SEED: Long = 0x57415645L
    }
}
