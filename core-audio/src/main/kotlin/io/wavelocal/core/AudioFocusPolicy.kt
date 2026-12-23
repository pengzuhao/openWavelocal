package io.wavelocal.core

/**
 * Pure Kotlin state machine for Android AudioFocus transitions (API 26+).
 * Ensures phone calls / transient interruptions pause cleanly and resume on focus gain,
 * transient duckable prompts smoothly lower output gain, and permanent loss stops auto-resume.
 */
enum class AudioFocusChange {
    GAIN,
    LOSS,
    LOSS_TRANSIENT,
    LOSS_TRANSIENT_CAN_DUCK
}

enum class AudioFocusAction {
    NONE,
    PAUSE,
    DUCK,
    UNDUCK,
    RESUME,
    UNDUCK_AND_RESUME
}

data class AudioFocusState(
    val hasFocus: Boolean = false,
    val isDucked: Boolean = false,
    val resumeOnFocusGain: Boolean = false
) {
    val volumeMultiplier: Float
        get() = if (isDucked) DUCK_VOLUME_MULTIPLIER else 1.0f

    companion object {
        const val DUCK_VOLUME_MULTIPLIER = 0.25f
    }
}

class AudioFocusStateMachine(initialState: AudioFocusState = AudioFocusState()) {

    private var _state: AudioFocusState = initialState
    val state: AudioFocusState
        get() = _state

    fun onFocusRequested(granted: Boolean): AudioFocusState {
        _state = if (granted) {
            _state.copy(hasFocus = true, isDucked = false, resumeOnFocusGain = false)
        } else {
            _state.copy(hasFocus = false)
        }
        return _state
    }

    fun onFocusAbandoned(): AudioFocusState {
        _state = AudioFocusState(hasFocus = false, isDucked = false, resumeOnFocusGain = false)
        return _state
    }

    fun onFocusChanged(change: AudioFocusChange, isCurrentlyPlaying: Boolean): AudioFocusAction {
        return when (change) {
            AudioFocusChange.GAIN -> {
                val wasDucked = _state.isDucked
                val shouldResume = _state.resumeOnFocusGain && !isCurrentlyPlaying
                _state = AudioFocusState(hasFocus = true, isDucked = false, resumeOnFocusGain = false)
                when {
                    wasDucked && shouldResume -> AudioFocusAction.UNDUCK_AND_RESUME
                    wasDucked -> AudioFocusAction.UNDUCK
                    shouldResume -> AudioFocusAction.RESUME
                    else -> AudioFocusAction.NONE
                }
            }

            AudioFocusChange.LOSS -> {
                _state = AudioFocusState(hasFocus = false, isDucked = false, resumeOnFocusGain = false)
                if (isCurrentlyPlaying) AudioFocusAction.PAUSE else AudioFocusAction.NONE
            }

            AudioFocusChange.LOSS_TRANSIENT -> {
                _state = _state.copy(
                    hasFocus = false,
                    isDucked = false,
                    resumeOnFocusGain = isCurrentlyPlaying || _state.resumeOnFocusGain
                )
                if (isCurrentlyPlaying) AudioFocusAction.PAUSE else AudioFocusAction.NONE
            }

            AudioFocusChange.LOSS_TRANSIENT_CAN_DUCK -> {
                _state = _state.copy(isDucked = true)
                if (isCurrentlyPlaying) AudioFocusAction.DUCK else AudioFocusAction.NONE
            }
        }
    }
}
