package com.example.ai

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.example.actions.AssistantTools
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private const val TAG = "GeminiLiveClient"
private const val SETUP_TIMEOUT_MS = 15_000L
private const val NORMAL_CLOSE_CODE = 1000

private fun safeLogD(msg: String) {
    runCatching { Log.d(TAG, msg) }
}

private fun safeLogW(msg: String) {
    runCatching { Log.w(TAG, msg) }
}

private fun safeLogE(msg: String) {
    runCatching { Log.e(TAG, msg) }
}

class GeminiLiveClient(context: Context) {
    private val appContext = context.applicationContext

    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    companion object {
        const val MODEL_NAME = "gemini-3.8-live"
        const val WS_BASE_URL =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

        val AVAILABLE_VOICES = listOf(
            "Aoede",
            "Puck",
            "Kore",
            "Fenrir",
            "Zephyr",
            "Charon",
        )

        const val DEFAULT_SYSTEM_INSTRUCTION =
            "You are Skydive, a helpful, concise, natural real-time voice assistant on Android. " +
                "Listen carefully, answer clearly and naturally in spoken style, and continue the conversation fluidly. " +
                "Never attempt to read or enter passwords, PINs, OTPs, or banking credentials."

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        fun buildEndpointUrl(apiKey: String): String = "$WS_BASE_URL?key=$apiKey"

        fun buildSetupPayload(
            modelName: String = MODEL_NAME,
            voiceName: String,
            systemInstruction: String = DEFAULT_SYSTEM_INSTRUCTION,
            declarations: List<FunctionDeclaration> = AssistantTools.declarations,
        ): String {
            val payload = buildJsonObject {
                putJsonObject("setup") {
                    put("model", "models/$modelName")
                    putJsonObject("generationConfig") {
                        putJsonArray("responseModalities") {
                            add(JsonPrimitive("AUDIO"))
                        }
                        putJsonObject("speechConfig") {
                            putJsonObject("voiceConfig") {
                                putJsonObject("prebuiltVoiceConfig") {
                                    put("voiceName", voiceName)
                                }
                            }
                        }
                    }
                    if (systemInstruction.isNotBlank()) {
                        putJsonObject("systemInstruction") {
                            putJsonArray("parts") {
                                add(
                                    buildJsonObject {
                                        put("text", systemInstruction)
                                    }
                                )
                            }
                        }
                    }
                    putJsonObject("inputAudioTranscription") {}
                    putJsonObject("outputAudioTranscription") {}
                    putJsonObject("realtimeInputConfig") {
                        put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS")
                    }
                    if (declarations.isNotEmpty()) {
                        putJsonArray("tools") {
                            add(
                                buildJsonObject {
                                    putJsonArray("functionDeclarations") {
                                        declarations.forEach { decl ->
                                            add(decl.toJsonObject())
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
            return payload.toString()
        }

        fun buildAudioRealtimePayload(mimeType: String, pcmBytes: ByteArray): String {
            val base64Data = pcmBytes.toByteString().base64()
            return buildJsonObject {
                putJsonObject("realtimeInput") {
                    putJsonArray("mediaChunks") {
                        add(
                            buildJsonObject {
                                put("mimeType", mimeType)
                                put("data", base64Data)
                            }
                        )
                    }
                }
            }.toString()
        }

        fun buildTextTurnPayload(text: String): String {
            return buildJsonObject {
                putJsonObject("clientContent") {
                    putJsonArray("turns") {
                        add(
                            buildJsonObject {
                                put("role", "user")
                                putJsonArray("parts") {
                                    add(
                                        buildJsonObject {
                                            put("text", text)
                                        }
                                    )
                                }
                            }
                        )
                    }
                    put("turnComplete", true)
                }
            }.toString()
        }

        fun buildFunctionResponsePayload(responses: List<FunctionResponsePart>): String {
            return buildJsonObject {
                putJsonObject("toolResponse") {
                    putJsonArray("functionResponses") {
                        responses.forEach { resp ->
                            add(
                                buildJsonObject {
                                    put("id", resp.id)
                                    put("name", resp.name)
                                    put("response", resp.response)
                                }
                            )
                        }
                    }
                }
            }.toString()
        }

        fun parseIncomingMessage(jsonText: String): List<Any> {
            val root = runCatching { json.parseToJsonElement(jsonText).jsonObject }.getOrNull()
                ?: return listOf(
                    LiveServerError(
                        message = "Received malformed payload from Gemini Live.",
                        isFatal = false,
                    )
                )

            val events = mutableListOf<Any>()

            root["error"]?.let { errEl ->
                val errObj = errEl as? JsonObject
                val code = errObj?.get("code")?.jsonPrimitive?.intOrNull
                val message = errObj?.get("message")?.jsonPrimitive?.contentOrNull
                    ?: "Gemini Live returned an error."
                events.add(LiveServerError(message = message, code = code, isFatal = true))
                return events
            }

            if (root.containsKey("setupComplete")) {
                events.add(LiveSetupComplete)
            }

            (root["serverContent"] as? JsonObject)?.let { sc ->
                val interrupted = sc["interrupted"]?.jsonPrimitive?.booleanOrNull == true
                val turnComplete = sc["turnComplete"]?.jsonPrimitive?.booleanOrNull == true
                val generationComplete = sc["generationComplete"]?.jsonPrimitive?.booleanOrNull == true

                val inputText = (sc["inputTranscription"] as? JsonObject)
                    ?.get("text")?.jsonPrimitive?.contentOrNull
                val outputText = (sc["outputTranscription"] as? JsonObject)
                    ?.get("text")?.jsonPrimitive?.contentOrNull

                val parts = mutableListOf<Part>()
                val modelTurn = sc["modelTurn"] as? JsonObject
                val modelParts = modelTurn?.get("parts") as? JsonArray
                modelParts?.forEach { partEl ->
                    val partObj = partEl as? JsonObject ?: return@forEach
                    val inlineObj = partObj["inlineData"] as? JsonObject ?: return@forEach
                    val mimeType = inlineObj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val dataB64 = inlineObj["data"]?.jsonPrimitive?.contentOrNull
                    if (!dataB64.isNullOrEmpty() && mimeType.isNotBlank()) {
                        val decoded = dataB64.decodeBase64()?.toByteArray()
                        if (decoded != null && decoded.isNotEmpty()) {
                            parts.add(InlineDataPart(mimeType = mimeType, inlineData = decoded))
                        }
                    }
                }

                events.add(
                    LiveServerContent(
                        interrupted = interrupted,
                        inputTranscription = inputText?.let { Transcription(it) },
                        outputTranscription = outputText?.let { Transcription(it) },
                        content = if (parts.isNotEmpty()) Content(parts) else null,
                        turnComplete = turnComplete,
                        generationComplete = generationComplete,
                    )
                )
            }

            (root["toolCall"] as? JsonObject)?.let { toolCallObj ->
                val callsArray = toolCallObj["functionCalls"] as? JsonArray
                val parsedCalls = callsArray?.mapNotNull { callEl ->
                    val obj = callEl as? JsonObject ?: return@mapNotNull null
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val argsMap = (obj["args"] as? JsonObject)?.toMap() ?: emptyMap()
                    FunctionCallPart(name = name, args = argsMap, id = id)
                }.orEmpty()
                if (parsedCalls.isNotEmpty()) {
                    events.add(LiveServerToolCall(parsedCalls))
                }
            }

            (root["goAway"] as? JsonObject)?.let { goAwayObj ->
                val timeLeftRaw = goAwayObj["timeLeft"]?.jsonPrimitive?.contentOrNull.orEmpty()
                events.add(LiveServerGoAway(timeLeft = parseDurationSeconds(timeLeftRaw)))
            }

            return events
        }

        private fun parseDurationSeconds(raw: String): Long {
            val cleaned = raw.trim().removeSuffix("s")
            return cleaned.toDoubleOrNull()?.toLong() ?: 0L
        }

        private fun FunctionDeclaration.toJsonObject(): JsonObject = buildJsonObject {
            put("name", name)
            put("description", description)
            if (parameters.isNotEmpty()) {
                putJsonObject("parameters") {
                    put("type", "OBJECT")
                    putJsonObject("properties") {
                        parameters.forEach { (paramName, schemaVal) ->
                            put(paramName, schemaValueToJsonElement(schemaVal))
                        }
                    }
                    val required = parameters.keys.filterNot { it in optionalParameters }
                    if (required.isNotEmpty()) {
                        putJsonArray("required") {
                            required.forEach { add(JsonPrimitive(it)) }
                        }
                    }
                }
            }
        }

        private fun schemaValueToJsonElement(value: Any?): JsonElement = when (value) {
            null -> JsonPrimitive("")
            is JsonElement -> value
            is String -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is Boolean -> JsonPrimitive(value)
            is Map<*, *> -> buildJsonObject {
                value.forEach { (k, v) ->
                    if (k is String) {
                        put(k, schemaValueToJsonElement(v))
                    }
                }
            }
            is Iterable<*> -> buildJsonArray {
                value.forEach { add(schemaValueToJsonElement(it)) }
            }
            else -> JsonPrimitive(value.toString())
        }
    }

    suspend fun connect(
        voiceName: String,
        systemInstruction: String = DEFAULT_SYSTEM_INSTRUCTION,
    ): LiveSession {
        val apiKey = BuildConfig.GEMINI_API_KEY.trim()
        if (apiKey.isEmpty()) {
            throw GeminiConfigurationException(
                "Missing GEMINI_API_KEY. Add it to the Secrets panel in AI Studio or .env, then rebuild."
            )
        }

        val url = buildEndpointUrl(apiKey)
        val request = Request.Builder().url(url).build()
        val session = LiveSession(
            voiceName = voiceName,
            systemInstruction = systemInstruction,
        )

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                safeLogD("Gemini Live WebSocket opened (HTTP ${response.code})")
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
                val httpCode = response?.code
                val serverDetail = runCatching { response?.body?.string() }.getOrNull()
                    ?.take(240)
                    ?.takeIf { it.isNotBlank() }
                val message = when {
                    httpCode == 401 || httpCode == 403 ->
                        "Gemini Live authentication failed (HTTP $httpCode). Check GEMINI_API_KEY."
                    httpCode == 404 ->
                        "Gemini Live model '$MODEL_NAME' not found or unavailable (HTTP 404)."
                    httpCode != null ->
                        "Gemini Live connection failed (HTTP $httpCode)${serverDetail?.let { ": $it" } ?: "."}"
                    else ->
                        t.localizedMessage ?: "Network connection lost while talking to Gemini Live."
                }
                safeLogE("Gemini Live WebSocket failure: code=$httpCode msg=$message")
                session.failFromNetwork(
                    GeminiConnectionException(
                        message = message,
                        code = httpCode,
                        cause = t,
                    ),
                    isFatal = httpCode == 401 || httpCode == 403 || httpCode == 404,
                )
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                safeLogD("Gemini Live WebSocket closed: code=$code reason=$reason")
                session.handleRemoteClose(code, reason)
            }
        }

        val ws = okHttpClient.newWebSocket(request, listener)
        session.attachWebSocket(ws)

        try {
            withTimeout(SETUP_TIMEOUT_MS) {
                session.awaitSetupReady()
            }
        } catch (e: TimeoutCancellationException) {
            session.close()
            throw GeminiConnectionException(
                "Timed out waiting for Gemini Live ($MODEL_NAME) to initialize.",
                cause = e,
            )
        } catch (e: Exception) {
            session.close()
            throw e
        }

        return session
    }

    fun shutdown() {
        okHttpClient.dispatcher.executorService.shutdown()
        okHttpClient.connectionPool.evictAll()
    }
}

class LiveSession(
    private val voiceName: String,
    private val systemInstruction: String = GeminiLiveClient.DEFAULT_SYSTEM_INSTRUCTION,
) {
    private var webSocket: WebSocket? = null
    private val closed = AtomicBoolean(false)
    private val setupCompleted = AtomicBoolean(false)
    private val setupDeferred = CompletableDeferred<Unit>()
    private val messageChannel = Channel<Any>(Channel.UNLIMITED)

    private val audioChunksSent = AtomicLong(0L)
    private val audioBytesSent = AtomicLong(0L)
    private val audioChunksReceived = AtomicLong(0L)

    fun attachWebSocket(ws: WebSocket) {
        webSocket = ws
    }

    fun isClosed(): Boolean = closed.get()

    fun isSetupComplete(): Boolean = setupCompleted.get()

    fun getAudioChunksSent(): Long = audioChunksSent.get()

    fun getAudioChunksReceived(): Long = audioChunksReceived.get()

    suspend fun awaitSetupReady() {
        setupDeferred.await()
    }

    fun sendSetup() {
        val ws = webSocket ?: return
        val setupJson = GeminiLiveClient.buildSetupPayload(
            modelName = GeminiLiveClient.MODEL_NAME,
            voiceName = voiceName,
            systemInstruction = systemInstruction,
            declarations = AssistantTools.declarations,
        )
        val sent = ws.send(setupJson)
        safeLogD("Sent Gemini Live setup payload for ${GeminiLiveClient.MODEL_NAME} (sent=$sent)")
    }

    fun sendAudioRealtime(inlineData: InlineData): Boolean {
        if (closed.get() || !setupCompleted.get()) return false
        val ws = webSocket ?: return false
        val payload = GeminiLiveClient.buildAudioRealtimePayload(inlineData.mimeType, inlineData.data)
        val ok = ws.send(payload)
        if (ok) {
            val count = audioChunksSent.incrementAndGet()
            val totalBytes = audioBytesSent.addAndGet(inlineData.data.size.toLong())
            if (count == 1L || count % 50L == 0L) {
                safeLogD("Audio uplink active: chunks=$count bytes=$totalBytes")
            }
        } else {
            safeLogW("Failed to enqueue audio chunk on WebSocket")
        }
        return ok
    }

    fun sendVideoRealtime(inlineData: InlineData): Boolean {
        if (closed.get() || !setupCompleted.get()) return false
        val ws = webSocket ?: return false
        val payload = GeminiLiveClient.buildAudioRealtimePayload(inlineData.mimeType, inlineData.data)
        return ws.send(payload)
    }

    fun send(text: String): Boolean {
        if (closed.get()) return false
        val ws = webSocket ?: return false
        val payload = GeminiLiveClient.buildTextTurnPayload(text)
        return ws.send(payload)
    }

    fun sendFunctionResponse(responses: List<FunctionResponsePart>): Boolean {
        if (closed.get()) return false
        val ws = webSocket ?: return false
        val payload = GeminiLiveClient.buildFunctionResponsePayload(responses)
        return ws.send(payload)
    }

    fun receive(): Flow<Any> = messageChannel.receiveAsFlow()

    fun handleIncomingMessage(jsonText: String) {
        val events = GeminiLiveClient.parseIncomingMessage(jsonText)
        events.forEach { event ->
            when (event) {
                is LiveSetupComplete -> {
                    setupCompleted.set(true)
                    setupDeferred.complete(Unit)
                    safeLogD("Gemini Live setupComplete received")
                }

                is LiveServerError -> {
                    safeLogE("Gemini Live server error: code=${event.code} msg=${event.message}")
                    if (!setupDeferred.isCompleted) {
                        setupDeferred.completeExceptionally(
                            GeminiConnectionException(event.message, code = event.code)
                        )
                    }
                    messageChannel.trySend(event)
                }

                is LiveServerContent -> {
                    val audioParts = event.content?.parts
                        ?.filterIsInstance<InlineDataPart>()
                        ?.count { it.mimeType.startsWith("audio/pcm") }
                        ?: 0
                    if (audioParts > 0) {
                        val recv = audioChunksReceived.addAndGet(audioParts.toLong())
                        if (recv == 1L || recv % 25L == 0L) {
                            safeLogD("Audio downlink active: chunks=$recv")
                        }
                    }
                    messageChannel.trySend(event)
                }

                else -> {
                    messageChannel.trySend(event)
                }
            }
        }
    }

    fun failFromNetwork(exception: GeminiConnectionException, isFatal: Boolean) {
        if (closed.compareAndSet(false, true)) {
            if (!setupDeferred.isCompleted) {
                setupDeferred.completeExceptionally(exception)
            } else {
                messageChannel.trySend(
                    LiveServerError(
                        message = exception.message ?: "Gemini Live connection lost.",
                        code = exception.code,
                        isFatal = isFatal,
                    )
                )
            }
            messageChannel.close()
        }
    }

    fun handleRemoteClose(code: Int, reason: String) {
        if (closed.compareAndSet(false, true)) {
            val cleanReason = reason.ifBlank {
                if (code == NORMAL_CLOSE_CODE) "Session closed." else "Connection closed (code $code)."
            }
            if (!setupDeferred.isCompleted) {
                setupDeferred.completeExceptionally(
                    GeminiConnectionException(cleanReason, code = code)
                )
            } else if (code != NORMAL_CLOSE_CODE) {
                messageChannel.trySend(
                    LiveServerError(
                        message = cleanReason,
                        code = code,
                        isFatal = code == 1008 || code == 4001 || code == 4003,
                    )
                )
            }
            messageChannel.close()
        }
    }

    fun stopReceiving() {
        messageChannel.close()
    }

    fun close() {
        if (closed.compareAndSet(false, true)) {
            if (!setupDeferred.isCompleted) {
                setupDeferred.cancel()
            }
            runCatching { webSocket?.close(NORMAL_CLOSE_CODE, "Client closing") }
            webSocket = null
            messageChannel.close()
        }
    }
}
