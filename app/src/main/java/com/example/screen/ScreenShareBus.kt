package com.example.screen

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-local event bus connecting ScreenShareService to GeminiLiveClient and UI.
 */
object ScreenShareBus {
    private val _isSharing = MutableStateFlow(false)
    val isSharing: StateFlow<Boolean> = _isSharing.asStateFlow()

    private val _latestPreviewJpeg = MutableStateFlow<ByteArray?>(null)
    val latestPreviewJpeg: StateFlow<ByteArray?> = _latestPreviewJpeg.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _frames = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = 2,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val frames: SharedFlow<ByteArray> = _frames.asSharedFlow()

    fun setSharing(active: Boolean) {
        _isSharing.value = active
        if (!active) {
            _latestPreviewJpeg.value = null
        }
    }

    fun emitFrame(jpegBytes: ByteArray) {
        _latestPreviewJpeg.value = jpegBytes
        _frames.tryEmit(jpegBytes)
    }

    fun setError(message: String?) {
        _errorMessage.value = message
    }
}
