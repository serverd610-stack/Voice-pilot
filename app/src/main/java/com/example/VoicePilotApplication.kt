package com.example

import android.app.Application
import com.example.ai.FirebaseInitializer

/**
 * Application entry point that guarantees FirebaseApp is safely initialized once
 * during process startup before any Activity, Service, or ViewModel runs.
 *
 * Note: Firebase App Check is intentionally configured in MainActivity.onCreate()
 * so launch Intent extras (FIREBASE_APPCHECK_DEBUG_TOKEN) are preserved.
 */
class VoicePilotApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        FirebaseInitializer.initializeIfPossible(this)
    }
}
