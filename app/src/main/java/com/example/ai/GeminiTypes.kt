package com.example.ai

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

data class InlineData(val data: ByteArray, val mimeType: String)
data class Transcription(val text: String)
interface Part
data class InlineDataPart(val mimeType: String, val inlineData: ByteArray) : Part
data class FunctionCall(val name: String, val args: Map<String, Any>, val id: String)
data class FunctionCallPart(val name: String, val args: Map<String, Any>, val id: String)
data class FunctionResponsePart(val name: String, val response: Map<String, Any>, val id: String)

data class LiveServerToolCall(val functionCalls: List<FunctionCall>) : Part
data class LiveServerContent(
    val interrupted: Boolean,
    val inputTranscription: Transcription?,
    val outputTranscription: Transcription?,
    val content: Content?,
    val turnComplete: Boolean
) : Part
data class Content(val parts: List<Part>)
data class LiveServerGoAway(val timeLeft: Long) : Part

data class FunctionDeclaration(
    val name: String,
    val description: String,
    val parameters: Map<String, Any> = emptyMap(),
    val optionalParameters: List<String> = emptyList()
)

object Schema {
    fun string(description: String? = null) = mapOf("type" to "STRING", "description" to (description ?: ""))
    fun double(description: String? = null) = mapOf("type" to "NUMBER", "description" to (description ?: ""))
    fun boolean(description: String? = null) = mapOf("type" to "BOOLEAN", "description" to (description ?: ""))
    fun enumeration(values: List<String>, description: String? = null) = mapOf("type" to "STRING", "enum" to values, "description" to (description ?: ""))
}
