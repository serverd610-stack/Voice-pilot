package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.actions.ActionLogStatus
import com.example.data.PersistedActionLog
import com.example.data.PilotFirestoreRepository
import com.example.data.UserSettings
import com.google.firebase.firestore.FirebaseFirestore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirestoreIntegrationTest {

    @Test
    fun `firestore database id and google web client id resources are present`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbId = context.getString(R.string.firestore_database_id)
        val webClientId = context.getString(R.string.default_web_client_id)

        assertTrue("Expected non-blank firestore_database_id", dbId.isNotBlank())
        assertTrue("Expected non-blank default_web_client_id", webClientId.isNotBlank())
        assertTrue("Expected valid Google OAuth Web Client ID", webClientId.endsWith(".apps.googleusercontent.com"))
    }

    @Test
    fun `repository initializes with named database instance from resources`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbId = context.getString(R.string.firestore_database_id)
        val db = FirebaseFirestore.getInstance(dbId)
        val repo = PilotFirestoreRepository(db)
        assertTrue(repo.toString().isNotBlank())
    }

    @Test
    fun `firestore models provide safe no-arg defaults and enum fallback`() {
        val defaultSettings = UserSettings()
        assertEquals("Aoede", defaultSettings.preferredVoice)
        assertEquals(false, defaultSettings.onboardingCompleted)

        val unknownLog = PersistedActionLog(
            id = "log_1",
            userId = "u1",
            toolName = "tap",
            summary = "Test",
            status = "FUTURE_UNKNOWN_STATUS",
            timeLabel = "10:00:00",
        )
        val converted = unknownLog.toActionLogEntry()
        assertEquals("log_1", converted.id)
        assertEquals(ActionLogStatus.EXECUTED, converted.status)
    }
}
