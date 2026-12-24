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
import android.os.Build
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
import kotlin.math.sqrt

private const val TAG = "LiveAudioEngine"

/**
 * Bidirectional low-latency PCM audio engine for Gemini Live API:
 * - Capture: 16 kHz, 16-bit PCM mono (with AcousticEchoCanceler when supported)
 * - Playback: 24 kHz, 16-bit PCM mono
 */
class LiveAudioEngine(private val context: Context) {

    companion object {
        const val INPUT_SAMPLE_RATE = 16_000
        const val OUTPUT_SAMPLE_RATE = 24_000
        private const val CHUNK_SAMPLES = 1_600 // 100ms chunks at 16kHz
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null

    private val playbackExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "VoicePilotAudioOut")
    }
    private val playbackDispatcher: CoroutineDispatcher = playbackExecutor.asCoroutineDispatcher()

    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var audioTrack: AudioTrack? = null
    private var captureJob: Job? = null

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

    private val _speakerLevel = MutableStateFlow(0f)
    val speakerLevel: StateFlow<Float> = _speakerLevel.asStateFlow()

    fun setMuted(muted: Boolean) {
        _isMuted.value = muted
        if (muted) {
            _micLevel.value = 0f
        }
    }

    @SuppressLint("MissingPermission")
    fun start(
        scope: CoroutineScope,
        onAudioChunk: suspend (ByteArray) -> Unit,
        onCaptureError: (Throwable) -> Unit,
    ) {
        stop()
        requestAudioFocus()

        // 1. Setup AudioTrack for 24 kHz mono PCM16 playback
        val minPlayBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(OUTPUT_SAMPLE_RATE / 5 * 2)

        audioTrack = AudioTrack.Builder()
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
            .also { it.play() }

        // 2. Setup AudioRecord for 16 kHz mono PCM16 capture
        val minRecBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(CHUNK_SAMPLES * 4)

        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minRecBuf
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("AudioRecord failed to initialize. Check microphone permissions.")
        }

        if (AcousticEchoCanceler.isAvailable()) {
            runCatching {
                AcousticEchoCanceler.create(record.audioSessionId)?.apply {
                    enabled = true
                    echoCanceler = this
                }
            }.onFailure { Log.w(TAG, "AcousticEchoCanceler unavailable", it) }
        }

        audioRecord = record
        record.startRecording()

        captureJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(CHUNK_SAMPLES * 2) // 16-bit = 2 bytes per sample
            try {
                while (currentCoroutineContext().isActive) {
                    val bytesRead = record.read(buffer, 0, buffer.size)
                    if (bytesRead > 0) {
                        if (_isMuted.value) {
                            _micLevel.value = 0f
                        } else {
                            val chunk = buffer.copyOf(bytesRead)
                            _micLevel.value = computeNormalizedRms(chunk, bytesRead)
                            onAudioChunk(chunk)
                        }
                    } else if (bytesRead < 0) {
                        Log.w(TAG, "AudioRecord read error code: $bytesRead")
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

    suspend fun playPcmChunk(pcmBytes: ByteArray) {
        if (pcmBytes.isEmpty()) return
        val track = audioTrack ?: return
        _speakerLevel.value = computeNormalizedRms(pcmBytes, pcmBytes.size)
        withContext(playbackDispatcher) {
            try {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.write(pcmBytes, 0, pcmBytes.size)
                }
            } catch (e: Exception) {
                Log.w(TAG, "AudioTrack write skipped/failed", e)
            }
        }
    }

    fun decaySpeakerLevel() {
        _speakerLevel.value = 0f
    }

    /**
     * Immediately flushes queued model speech when the user interrupts (barge-in).
     */
    fun clearPlayback() {
        _speakerLevel.value = 0f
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
                .setAcceptsDelayedFocusGain(false)
                .build()
            focusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                null,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            )
        }
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            focusRequest = null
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
