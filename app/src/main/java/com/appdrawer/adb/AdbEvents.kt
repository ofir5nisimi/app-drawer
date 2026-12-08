package com.appdrawer.adb

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class PairingResult(val success: Boolean, val error: String?)

/** Lets the UI learn about the outcome of pairing started from the notification. */
object AdbEvents {
    private val _pairing = MutableSharedFlow<PairingResult>(extraBufferCapacity = 4)
    val pairing: SharedFlow<PairingResult> = _pairing.asSharedFlow()
    fun paired(success: Boolean, error: String?) {
        _pairing.tryEmit(PairingResult(success, error))
    }
}
