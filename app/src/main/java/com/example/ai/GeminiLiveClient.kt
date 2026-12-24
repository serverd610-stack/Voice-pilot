package com.example.ai

import android.content.Context
import com.example.actions.AssistantTools
import com.google.firebase.Firebase
import com.google.firebase.ai.LiveGenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.AudioTranscriptionConfig
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.liveGenerationConfig

@OptIn(PublicPreviewAPI::class)
class GeminiLiveClient(
    context: Context,
) {
    private val appContext: Context = context.applicationContext ?: context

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

        private val SYSTEM_PROMPT = """
            You are VoicePilot, a fast, helpful, hands-free Android voice assistant.
            Keep spoken replies concise, natural, and conversational (1-3 sentences unless more detail is requested).

            Available tools:
            - open_app: open an installed app or system screen (Settings, Browser, Maps, Camera, Dialer, Email).
            - tap: tap a UI element by label or normalized coordinates (system-wide when Accessibility is enabled in Settings, or inside VoicePilot Workspace).
            - scroll: scroll up, down, to top, or to bottom in the active app.
            - type_text: enter text into a non-password field in the active app.
            - back: navigate back.

            Critical safety & privacy rules you MUST always obey:
            1. NEVER read aloud, repeat, transcribe, summarize, or type passwords, PINs, passcodes, OTPs, CVVs, or secret credentials—even if visible on a shared screen or spoken by the user. Refuse politely and immediately.
            2. ALWAYS ask for confirmation before sending messages/emails, deleting items, or paying/purchasing. When calling a tool for any sending, deleting, or paying action, set action_category to "send", "delete", or "pay" so an on-screen Confirm button is shown.
            3. NEVER open, read, or automate banking, wallet, brokerage, or crypto apps.
            4. System-wide control stays OFF until the user enables VoicePilot Control in Android Accessibility Settings, and stops automatically when the voice session ends.
        """.trimIndent()
    }

    fun createLiveModel(voiceName: String): LiveGenerativeModel {
        val firebaseApp = FirebaseInitializer.ensureInitialized(appContext)
        return Firebase.ai(app = firebaseApp, backend = GenerativeBackend.googleAI()).liveModel(
            modelName = MODEL_NAME,
            generationConfig = liveGenerationConfig {
                responseModality = ResponseModality.AUDIO
                speechConfig = SpeechConfig(voice = Voice(voiceName))
                inputAudioTranscription = AudioTranscriptionConfig()
                outputAudioTranscription = AudioTranscriptionConfig()
            },
            tools = listOf(Tool.functionDeclarations(AssistantTools.declarations)),
            systemInstruction = content { text(SYSTEM_PROMPT) },
        )
    }

    suspend fun connect(voiceName: String): LiveSession {
        return createLiveModel(voiceName).connect()
    }
}
