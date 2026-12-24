package com.example.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

private const val TAG = "LiveAudioEngine"

/**
 * Bidirectional low-latency PCM audio engine for Gemini Live API:
 * - Capture: 16 kHz, 16-bit PCM mono (with AcousticEchoCanceler & NoiseSuppressor when available)
 * - Playback: 24 kHz, 16-bit PCM mono
 * - Supports local barge-in detection, explicit capture failure escalation, and fallback audio sources.
 */
class LiveAudioEngine(private val context: Context) {

    companion object {
        const val INPUT_SAMPLE_RATE = 16_000
        const val OUTPUT_SAMPLE_RATE = 24_000
        private const val CHUNK_SAMPLES = 1_600 // 100 ms chunks at 16 kHz
        private const val MAX_CONSECUTIVE_READ_ERRORS = 5
        private const val SPEECH_ENERGY_THRESHOLD = 0.08f
        private const val BARGE_IN_ENERGY_THRESHOLD = 0.24f
        private const val BARGE_IN_CONSECUTIVE_FRAMES = 2
        private const val BARGE_IN_COOLDOWN_MS = 900L
        private const val PLAYBACK_ACTIVE_HOLD_MS = 450L
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null

    private val playbackExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SkydiveAudioOut")
    }
    private val playbackDispatcher: CoroutineDispatcher = playbackExecutor.asCoroutineDispatcher()

    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var audioTrack: AudioTrack? = null
    private var captureJob: Job? = null

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

    private val _speakerLevel = MutableStateFlow(0f)
    val speakerLevel: StateFlow<Float> = _speakerLevel.asStateFlow()

    private val _isUserSpeaking = MutableStateFlow(false)
    val isUserSpeaking: StateFlow<Boolean> = _isUserSpeaking.asStateFlow()

    private val _isAudioPlaying = MutableStateFlow(false)
    val isAudioPlaying: StateFlow<Boolean> = _isAudioPlaying.asStateFlow()

    private val chunksCaptured = AtomicLong(0L)
    @Volatile
    private var lastPlaybackWriteElapsedMs = 0L
    @Volatile
    private var lastBargeInElapsedMs = 0L

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                Log.d(TAG, "Audio focus lost ($change); flushing playback buffer")
                clearPlayback()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                Log.d(TAG, "Audio focus regained")
            }
        }
    }

    fun setMuted(muted: Boolean) {
        _isMuted.value = muted
        if (muted) {
            _micLevel.value = 0f
            _isUserSpeaking.value = false
        }
    }

    fun getCapturedChunkCount(): Long = chunksCaptured.get()

    @SuppressLint("MissingPermission")
    fun start(
        scope: CoroutineScope,
        onAudioChunk: suspend (ByteArray) -> Unit,
        onUserSpeechDuringPlayback: () -> Unit = {},
        onCaptureError: (Throwable) -> Unit,
    ) {
        stop()
        chunksCaptured.set(0L)
        requestAudioFocus()

        // 1. Setup AudioTrack for 24 kHz mono PCM16 playback
        val minPlayBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(OUTPUT_SAMPLE_RATE / 5 * 2)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(OUTPUT_SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minPlayBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            abandonAudioFocus()
            throw IllegalStateException("Audio output track failed to initialize.")
        }
        track.play()
        audioTrack = track

        // 2. Setup AudioRecord for 16 kHz mono PCM16 capture with fallback audio sources
        val minRecBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(CHUNK_SAMPLES * 4)

        val record = createBestAudioRecord(minRecBuf)
            ?: run {
                stop()
                throw IllegalStateException(
                    "Microphone failed to initialize. Check that RECORD_AUDIO is granted and no other app is locking the mic."
                )
            }

        if (AcousticEchoCanceler.isAvailable()) {
            runCatching {
                AcousticEchoCanceler.create(record.audioSessionId)?.apply {
                    enabled = true
                    echoCanceler = this
                }
            }.onFailure { Log.w(TAG, "AcousticEchoCanceler unavailable", it) }
        }

        if (NoiseSuppressor.isAvailable()) {
            runCatching {
                NoiseSuppressor.create(record.audioSessionId)?.apply {
                    enabled = true
                    noiseSuppressor = this
                }
            }.onFailure { Log.w(TAG, "NoiseSuppressor unavailable", it) }
        }

        audioRecord = record
        try {
            record.startRecording()
        } catch (e: SecurityException) {
            stop()
            throw IllegalStateException("Microphone permission was revoked.", e)
        } catch (e: Exception) {
            stop()
            throw IllegalStateException("Could not start microphone recording: ${e.localizedMessage}", e)
        }

        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            stop()
            throw IllegalStateException("Microphone did not enter recording state.")
        }

        Log.d(TAG, "LiveAudioEngine started (in=${INPUT_SAMPLE_RATE}Hz, out=${OUTPUT_SAMPLE_RATE}Hz, src=${record.audioSource})")

        captureJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(CHUNK_SAMPLES * 2) // 16-bit = 2 bytes per sample
            var consecutiveErrors = 0
            var consecutiveBargeInFrames = 0
            var silenceHangoverFrames = 0

            try {
                while (currentCoroutineContext().isActive) {
                    val bytesRead = record.read(buffer, 0, buffer.size)
                    when {
                        bytesRead > 0 -> {
                            consecutiveErrors = 0
                            if (_isMuted.value) {
                                _micLevel.value = 0f
                                _isUserSpeaking.value = false
                                consecutiveBargeInFrames = 0
                            } else {
                                val chunk = buffer.copyOf(bytesRead)
                                val rms = computeNormalizedRms(chunk, bytesRead)
                                _micLevel.value = rms

                                val now = SystemClock.elapsedRealtime()
                                val playbackActive =
                                    _isAudioPlaying.value || (now - lastPlaybackWriteElapsedMs) < PLAYBACK_ACTIVE_HOLD_MS

                                if (rms >= SPEECH_ENERGY_THRESHOLD) {
                                    silenceHangoverFrames = 4
                                    _isUserSpeaking.value = true
                                } else if (silenceHangoverFrames > 0) {
                                    silenceHangoverFrames--
                                    _isUserSpeaking.value = true
                                } else {
                                    _isUserSpeaking.value = false
                                }

                                // Instant local barge-in when user speaks clearly over AI playback
                                if (playbackActive && rms >= BARGE_IN_ENERGY_THRESHOLD) {
                                    consecutiveBargeInFrames++
                                    if (consecutiveBargeInFrames >= BARGE_IN_CONSECUTIVE_FRAMES &&
                                        (now - lastBargeInElapsedMs) > BARGE_IN_COOLDOWN_MS
                                    ) {
                                        lastBargeInElapsedMs = now
                                        consecutiveBargeInFrames = 0
                                        Log.d(TAG, "Local barge-in detected (rms=$rms)")
                                        clearPlayback()
                                        onUserSpeechDuringPlayback()
                                    }
                                } else {
                                    consecutiveBargeInFrames = 0
                                }

                                val count = chunksCaptured.incrementAndGet()
                                if (count == 1L || count % 50L == 0L) {
                                    Log.d(TAG, "Mic capture active: chunks=$count rms=${"%.3f".format(rms)}")
                                }
                                onAudioChunk(chunk)
                            }
                        }

                        bytesRead == 0 -> {
                            // No data available yet in this read cycle
                        }

                        else -> {
                            consecutiveErrors++
                            Log.w(TAG, "AudioRecord read error code=$bytesRead ($consecutiveErrors/$MAX_CONSECUTIVE_READ_ERRORS)")
                            if (consecutiveErrors >= MAX_CONSECUTIVE_READ_ERRORS) {
                                throw IllegalStateException(
                                    "Microphone stopped delivering audio (error code $bytesRead)."
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Microphone capture failed", e)
                onCaptureError(e)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createBestAudioRecord(bufferSize: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        for (source in sources) {
            val candidate = runCatching {
                AudioRecord(
                    source,
                    INPUT_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize,
                )
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            runCatching { candidate?.release() }
        }
        return null
    }

    suspend fun playPcmChunk(pcmBytes: ByteArray) {
        if (pcmBytes.isEmpty()) return
        val track = audioTrack ?: return
        lastPlaybackWriteElapsedMs = SystemClock.elapsedRealtime()
        _isAudioPlaying.value = true
        _speakerLevel.value = computeNormalizedRms(pcmBytes, pcmBytes.size)
        withContext(playbackDispatcher) {
            try {
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    track.play()
                }
                val written = track.write(pcmBytes, 0, pcmBytes.size)
                if (written < 0) {
                    Log.w(TAG, "AudioTrack write error code=$written")
                }
            } catch (e: Exception) {
                Log.w(TAG, "AudioTrack write skipped/failed", e)
            }
        }
    }

    fun decaySpeakerLevel() {
        _speakerLevel.value = 0f
        _isAudioPlaying.value = false
    }

    /**
     * Immediately flushes queued model speech when the user interrupts (barge-in).
     */
    fun clearPlayback() {
        _speakerLevel.value = 0f
        _isAudioPlaying.value = false
        lastPlaybackWriteElapsedMs = 0L
        val track = audioTrack ?: return
        playbackExecutor.execute {
            runCatching {
                track.pause()
                track.flush()
                track.play()
            }
        }
    }

    fun stop() {
        captureJob?.cancel()
        captureJob = null
        _micLevel.value = 0f
        _speakerLevel.value = 0f
        _isUserSpeaking.value = false
        _isAudioPlaying.value = false
        lastPlaybackWriteElapsedMs = 0L

        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null

        runCatching { echoCanceler?.release() }
        echoCanceler = null

        runCatching {
            audioRecord?.apply {
                if (recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    stop()
                }
                release()
            }
        }
        audioRecord = null

        runCatching {
            audioTrack?.apply {
                pause()
                flush()
                stop()
                release()
            }
        }
        audioTrack = null

        abandonAudioFocus()
    }

    fun release() {
        stop()
        playbackExecutor.shutdownNow()
    }

    private fun requestAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setOnAudioFocusChangeListener(focusChangeListener)
                .setAcceptsDelayedFocusGain(false)
                .build()
            focusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
            )
        }
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(focusChangeListener)
        }
    }

    private fun computeNormalizedRms(pcm16LittleEndian: ByteArray, length: Int): Float {
        val samples = length / 2
        if (samples <= 0) return 0f
        var sumSq = 0.0
        var i = 0
        while (i + 1 < length) {
            val lo = pcm16LittleEndian[i].toInt() and 0xFF
            val hi = pcm16LittleEndian[i + 1].toInt()
            val sample = (hi shl 8) or lo
            sumSq += sample.toDouble() * sample.toDouble()
            i += 2
        }
        val rms = sqrt(sumSq / samples)
        return (rms / 8_500.0).toFloat().coerceIn(0f, 1f)
    }
}
