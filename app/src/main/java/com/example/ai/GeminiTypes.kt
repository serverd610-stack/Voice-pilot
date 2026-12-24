package com.example.ai

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

data class InlineData(val data: ByteArray, val mimeType: String) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is InlineData) return false
        return mimeType == other.mimeType && data.contentEquals(other.data)
    }

    override fun hashCode(): Int {
        var result = data.contentHashCode()
        result = 31 * result + mimeType.hashCode()
        return result
    }
}

data class Transcription(val text: String)

interface Part

data class InlineDataPart(val mimeType: String, val inlineData: ByteArray) : Part {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is InlineDataPart) return false
        return mimeType == other.mimeType && inlineData.contentEquals(other.inlineData)
    }

    override fun hashCode(): Int {
        var result = mimeType.hashCode()
        result = 31 * result + inlineData.contentHashCode()
        return result
    }
}

data class FunctionCallPart(val name: String, val args: Map<String, JsonElement>, val id: String)
data class FunctionResponsePart(val name: String, val response: JsonObject, val id: String)

data object LiveSetupComplete : Part

data class LiveServerToolCall(val functionCalls: List<FunctionCallPart>) : Part

data class LiveServerContent(
    val interrupted: Boolean = false,
    val inputTranscription: Transcription? = null,
    val outputTranscription: Transcription? = null,
    val content: Content? = null,
    val turnComplete: Boolean = false,
    val generationComplete: Boolean = false,
) : Part

data class Content(val parts: List<Part>)

data class LiveServerGoAway(val timeLeft: Long) : Part

data class LiveServerError(
    val message: String,
    val code: Int? = null,
    val isFatal: Boolean = true,
) : Part

class GeminiConfigurationException(message: String) : IllegalStateException(message)

class GeminiConnectionException(
    message: String,
    val code: Int? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

data class FunctionDeclaration(
    val name: String,
    val description: String,
    val parameters: Map<String, Any> = emptyMap(),
    val optionalParameters: List<String> = emptyList(),
)

object Schema {
    fun string(description: String? = null) =
        mapOf("type" to "STRING", "description" to (description ?: ""))

    fun double(description: String? = null) =
        mapOf("type" to "NUMBER", "description" to (description ?: ""))

    fun boolean(description: String? = null) =
        mapOf("type" to "BOOLEAN", "description" to (description ?: ""))

    fun enumeration(values: List<String>, description: String? = null) =
        mapOf("type" to "STRING", "enum" to values, "description" to (description ?: ""))
}
