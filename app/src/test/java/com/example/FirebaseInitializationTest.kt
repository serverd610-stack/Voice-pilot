package com.example

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Resources
import com.example.ai.FirebaseConfigurationException
import com.example.ai.FirebaseInitStatus
import com.example.ai.FirebaseInitializer
import com.example.ai.GeminiLiveClient
import com.example.ai.configureAppCheck
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.type.PublicPreviewAPI
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirebaseInitializationTest {

    @Test
    fun `application lifecycle initializes FirebaseApp once without duplicates`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(context is VoicePilotApplication)

        val status = FirebaseInitializer.initializeIfPossible(context)
        assertEquals(FirebaseInitStatus.Ready, status)
        assertTrue(FirebaseInitializer.isInitialized(context))

        val appsBefore = FirebaseApp.getApps(context).size
        assertEquals(1, appsBefore)

        // Calling again must remain idempotent and never create duplicates
        val secondApp = FirebaseInitializer.ensureInitialized(context)
        assertEquals(1, FirebaseApp.getApps(context).size)
        assertEquals("com.aistudio.voicepilot.krmxqv", context.packageName)
        assertTrue(secondApp.options.applicationId.isNotBlank())
    }

    @OptIn(PublicPreviewAPI::class)
    @Test
    fun `gemini live client initializes FirebaseApp before creating live model`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        configureAppCheck(
            context,
            Intent().putExtra("FIREBASE_APPCHECK_DEBUG_TOKEN", "test-debug-token"),
        )

        val client = GeminiLiveClient(context)
        val liveModel = client.createLiveModel(GeminiLiveClient.AVAILABLE_VOICES.first())
        assertNotNull(liveModel)
        assertTrue(FirebaseInitializer.isInitialized(context))
    }

    @Test
    fun `missing google services configuration is detected clearly without leaking secrets`() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val emptyResources = object : Resources(
            base.resources.assets,
            base.resources.displayMetrics,
            base.resources.configuration,
        ) {
            override fun getIdentifier(name: String?, defType: String?, defPackage: String?): Int = 0
        }
        val unconfiguredContext = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getResources(): Resources = emptyResources
        }

        assertFalse(FirebaseInitializer.hasGoogleServicesResources(unconfiguredContext))

        // Clear any existing apps in a secondary check by validating MissingConfiguration status when uninitialized
        FirebaseApp.getApps(base).forEach { it.delete() }
        try {
            val status = FirebaseInitializer.initializeIfPossible(unconfiguredContext)
            assertTrue(status is FirebaseInitStatus.MissingConfiguration)
            val reason = (status as FirebaseInitStatus.MissingConfiguration).reason
            assertTrue(reason.contains("com.aistudio.voicepilot.krmxqv"))
            assertFalse(reason.contains("AIza"))

            try {
                FirebaseInitializer.ensureInitialized(unconfiguredContext)
                fail("Expected FirebaseConfigurationException when Google Services config is missing")
            } catch (expected: FirebaseConfigurationException) {
                assertTrue(expected.message.orEmpty().contains("google-services.json"))
            }
        } finally {
            // Restore default FirebaseApp so subsequent Robolectric tests remain clean
            FirebaseInitializer.initializeIfPossible(base)
        }
    }
}
