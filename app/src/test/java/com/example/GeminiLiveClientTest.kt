package com.example

import com.example.actions.AssistantTools
import com.example.ai.GeminiLiveClient
import com.example.ai.InlineData
import com.example.ai.InlineDataPart
import com.example.ai.LiveServerContent
import com.example.ai.LiveServerError
import com.example.ai.LiveServerGoAway
import com.example.ai.LiveServerToolCall
import com.example.ai.LiveSession
import com.example.ai.LiveSetupComplete
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveClientTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `buildEndpointUrl targets v1beta BidiGenerateContent`() {
        val url = GeminiLiveClient.buildEndpointUrl("TEST_KEY")
        assertTrue(url.startsWith("wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"))
        assertTrue(url.endsWith("?key=TEST_KEY"))
    }

    @Test
    fun `buildSetupPayload includes model audio modality transcriptions barge-in and tools`() {
        val raw = GeminiLiveClient.buildSetupPayload(
            modelName = GeminiLiveClient.MODEL_NAME,
            voiceName = "Aoede",
            declarations = AssistantTools.declarations,
        )
        val root = json.parseToJsonElement(raw).jsonObject
        val setup = root["setup"]!!.jsonObject

        assertEquals("models/gemini-3.8-live", setup["model"]!!.jsonPrimitive.content)
        val genCfg = setup["generationConfig"]!!.jsonObject
        assertEquals("AUDIO", genCfg["responseModalities"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals(
            "Aoede",
            genCfg["speechConfig"]!!.jsonObject["voiceConfig"]!!.jsonObject["prebuiltVoiceConfig"]!!.jsonObject["voiceName"]!!.jsonPrimitive.content,
        )
        assertTrue(setup.containsKey("inputAudioTranscription"))
        assertTrue(setup.containsKey("outputAudioTranscription"))
        assertEquals(
            "START_OF_ACTIVITY_INTERRUPTS",
            setup["realtimeInputConfig"]!!.jsonObject["activityHandling"]!!.jsonPrimitive.content,
        )
        assertTrue(setup.containsKey("systemInstruction"))
        val funcDecls = setup["tools"]!!.jsonArray[0].jsonObject["functionDeclarations"]!!.jsonArray
        assertEquals(AssistantTools.declarations.size, funcDecls.size)
    }

    @Test
    fun `buildAudioRealtimePayload encodes pcm bytes as base64`() {
        val pcm = byteArrayOf(0x01, 0x02, 0x7F, 0x00, -0x80)
        val raw = GeminiLiveClient.buildAudioRealtimePayload("audio/pcm;rate=16000", pcm)
        val chunk = json.parseToJsonElement(raw).jsonObject["realtimeInput"]!!
            .jsonObject["mediaChunks"]!!.jsonArray[0].jsonObject

        assertEquals("audio/pcm;rate=16000", chunk["mimeType"]!!.jsonPrimitive.content)
        assertEquals(pcm.toByteString().base64(), chunk["data"]!!.jsonPrimitive.content)
    }

    @Test
    fun `buildTextTurnPayload safely escapes quotes and newlines`() {
        val text = "Hello \"Skydive\"\nLine 2 \\ ok"
        val raw = GeminiLiveClient.buildTextTurnPayload(text)
        val parsedText = json.parseToJsonElement(raw).jsonObject["clientContent"]!!
            .jsonObject["turns"]!!.jsonArray[0]
            .jsonObject["parts"]!!.jsonArray[0]
            .jsonObject["text"]!!.jsonPrimitive.content
        assertEquals(text, parsedText)
    }

    @Test
    fun `parseIncomingMessage decodes setupComplete`() {
        val events = GeminiLiveClient.parseIncomingMessage("""{"setupComplete":{}}""")
        assertEquals(1, events.size)
        assertTrue(events[0] is LiveSetupComplete)
    }

    @Test
    fun `parseIncomingMessage decodes pcm audio chunks and transcripts`() {
        val samplePcm = byteArrayOf(10, 20, 30, 40, -12, -34)
        val encoded = samplePcm.toByteString().base64()
        val payload = """
            {
              "serverContent": {
                "interrupted": false,
                "turnComplete": true,
                "inputTranscription": {"text": "Hey Skydive"},
                "outputTranscription": {"text": "Hi there!"},
                "modelTurn": {
                  "parts": [
                    {
                      "inlineData": {
                        "mimeType": "audio/pcm;rate=24000",
                        "data": "$encoded"
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val events = GeminiLiveClient.parseIncomingMessage(payload)
        assertEquals(1, events.size)
        val content = events[0] as LiveServerContent
        assertFalse(content.interrupted)
        assertTrue(content.turnComplete)
        assertEquals("Hey Skydive", content.inputTranscription?.text)
        assertEquals("Hi there!", content.outputTranscription?.text)
        assertNotNull(content.content)
        val audioPart = content.content!!.parts[0] as InlineDataPart
        assertEquals("audio/pcm;rate=24000", audioPart.mimeType)
        assertArrayEquals(samplePcm, audioPart.inlineData)
    }

    @Test
    fun `parseIncomingMessage decodes interrupted toolCall goAway and error`() {
        val interrupted = GeminiLiveClient.parseIncomingMessage(
            """{"serverContent":{"interrupted":true}}"""
        ).first() as LiveServerContent
        assertTrue(interrupted.interrupted)

        val toolCall = GeminiLiveClient.parseIncomingMessage(
            """{"toolCall":{"functionCalls":[{"id":"c1","name":"open_app","args":{"app_name":"Settings"}}]}}"""
        ).first() as LiveServerToolCall
        assertEquals("open_app", toolCall.functionCalls[0].name)
        assertEquals("c1", toolCall.functionCalls[0].id)

        val goAway = GeminiLiveClient.parseIncomingMessage(
            """{"goAway":{"timeLeft":"45s"}}"""
        ).first() as LiveServerGoAway
        assertEquals(45L, goAway.timeLeft)

        val error = GeminiLiveClient.parseIncomingMessage(
            """{"error":{"code":403,"message":"API key invalid"}}"""
        ).first() as LiveServerError
        assertEquals(403, error.code)
        assertEquals("API key invalid", error.message)
        assertTrue(error.isFatal)
    }

    @Test
    fun `liveSession emits error on unexpected close after setup`() = runTest {
        val session = LiveSession("Aoede")
        session.handleIncomingMessage("""{"setupComplete":{}}""")
        assertTrue(session.isSetupComplete())

        session.handleRemoteClose(1006, "Network dropped")
        val event = session.receive().first()
        assertTrue(event is LiveServerError)
        val err = event as LiveServerError
        assertEquals(1006, err.code)
        assertEquals("Network dropped", err.message)
        assertFalse(err.isFatal)
    }

    @Test
    fun `liveSession blocks audio uplink before setupComplete`() {
        val session = LiveSession("Aoede")
        assertFalse(session.sendAudioRealtime(InlineData(byteArrayOf(1, 2, 3, 4), "audio/pcm;rate=16000")))
        assertEquals(0L, session.getAudioChunksSent())
    }
}
