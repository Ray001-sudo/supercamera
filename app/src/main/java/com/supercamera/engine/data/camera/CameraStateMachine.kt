package com.supercamera.engine.data.camera

/**
 * Explicit lifecycle states for the capture session. Keeping this as a tiny FSM
 * makes the async Camera2 callbacks predictable: every transition is validated,
 * so we never, e.g., submit a repeating request against a closed session.
 */
enum class CameraState {
    IDLE,
    OPENING,
    CONFIGURING,
    PREVIEWING,
    FOCUS_LOCKING,
    RECORDING,
    CLOSING,
    ERROR;

    fun canTransitionTo(next: CameraState): Boolean = when (this) {
        IDLE -> next == OPENING || next == ERROR
        OPENING -> next == CONFIGURING || next == ERROR || next == CLOSING
        CONFIGURING -> next == PREVIEWING || next == ERROR || next == CLOSING
        PREVIEWING -> next in setOf(FOCUS_LOCKING, RECORDING, CLOSING, ERROR)
        FOCUS_LOCKING -> next in setOf(PREVIEWING, RECORDING, CLOSING, ERROR)
        RECORDING -> next in setOf(PREVIEWING, CLOSING, ERROR)
        CLOSING -> next == IDLE || next == ERROR
        ERROR -> next == CLOSING || next == IDLE
    }
}
