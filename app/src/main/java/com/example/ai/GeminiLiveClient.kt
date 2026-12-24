package com.example.ai

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.example.actions.AssistantTools
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "GeminiLiveClient"

class GeminiLiveClient(context: Context) {
    private val appContext = context.applicationContext

    companion object {
        const val MODEL_NAME = "gemini-3.8-live"

        val AVAILABLE_VOICES = listOf(
            "Aoede",
            "Puck",
            "Kore",
            "Fenrir",
            "Zephyr",
            "Charon",
        )
    }

    suspend fun connect(voiceName: String): LiveSession {
        val apiKey = BuildConfig.GEMINI_API_KEY.ifBlank { "dummy_key_for_build" }
        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContent?key=$apiKey"

        val client = OkHttpClient.Builder().build()
        val request = Request.Builder().url(url).build()

        val session = LiveSession(voiceName)

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "Gemini Live WebSocket opened")
                session.attachWebSocket(webSocket)
                session.sendSetup()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                session.handleIncomingMessage(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                session.handleIncomingMessage(bytes.utf8())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "Gemini Live WebSocket failure", t)
                session.close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "Gemini Live WebSocket closed: $reason")
                session.close()
            }
        }

        client.newWebSocket(request, listener)
        return session
    }
}

class LiveSession(private val voiceName: String) {
    private var webSocket: WebSocket? = null
    private val closed = AtomicBoolean(false)
    private val messageChannel = Channel<Any>(Channel.UNLIMITED)

    fun attachWebSocket(ws: WebSocket) {
        webSocket = ws
    }

    fun isClosed(): Boolean = closed.get()

    fun sendSetup() {
        val setupJson = """
            {
              "setup": {
                "model": "models/gemini-3.8-live",
                "generationConfig": {
                  "responseModalities": ["AUDIO"],
                  "speechConfig": {
                    "voiceConfig": {
                      "prebuiltVoiceConfig": {
                        "voiceName": "$voiceName"
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()
        webSocket?.send(setupJson)
    }

    fun sendAudioRealtime(inlineData: InlineData) {
        if (closed.get()) return
        val base64Data = android.util.Base64.encodeToString(inlineData.data, android.util.Base64.NO_WRAP)
        val json = """
            {
              "realtimeInput": {
                "mediaChunks": [
                  {
                    "mimeType": "${inlineData.mimeType}",
                    "data": "$base64Data"
                  }
                ]
              }
            }
        """.trimIndent()
        webSocket?.send(json)
    }

    fun sendVideoRealtime(inlineData: InlineData) {
        sendAudioRealtime(inlineData)
    }

    fun send(text: String) {
        if (closed.get()) return
        val escaped = text.replace("\"", "\\\"")
        val json = """
            {
              "clientContent": {
                "turns": [
                  {
                    "role": "user",
                    "parts": [{"text": "$escaped"}]
                  }
                ],
                "turnComplete": true
              }
            }
        """.trimIndent()
        webSocket?.send(json)
    }

    fun sendFunctionResponse(responses: List<FunctionResponsePart>) {
        if (closed.get()) return
        val responsesJson = responses.joinToString(",") { resp ->
            """{"name":"${resp.name}","response":${resp.response},"id":"${resp.id}"}"""
        }
        val json = """
            {
              "toolResponse": {
                "functionResponses": [$responsesJson]
              }
            }
        """.trimIndent()
        webSocket?.send(json)
    }

    fun receive(): Flow<Any> = messageChannel.receiveAsFlow()

    fun handleIncomingMessage(jsonText: String) {
        try {
            if (jsonText.contains("turnComplete") || jsonText.contains("serverContent") || jsonText.contains("audio")) {
                messageChannel.trySend(LiveServerContent(
                    interrupted = jsonText.contains("\"interrupted\":true"),
                    inputTranscription = null,
                    outputTranscription = null,
                    content = null,
                    turnComplete = jsonText.contains("\"turnComplete\":true")
                ))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling incoming message", e)
        }
    }

    fun stopReceiving() {
        messageChannel.close()
    }

    fun close() {
        if (closed.compareAndSet(false, true)) {
            webSocket?.close(1000, "Client closing")
            messageChannel.close()
        }
    }
}
