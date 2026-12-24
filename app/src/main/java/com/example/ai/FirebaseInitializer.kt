package com.example.ai

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions

private const val TAG = "FirebaseInitializer"

class FirebaseConfigurationException(
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

sealed interface FirebaseInitStatus {
    data object Ready : FirebaseInitStatus
    data class MissingConfiguration(val reason: String) : FirebaseInitStatus
    data class Failed(val reason: String) : FirebaseInitStatus
}

/**
 * Central, thread-safe Firebase initialization coordinator.
 *
 * Ensures [FirebaseApp] is initialized once via the Android application lifecycle
 * (or on demand if a component is created before Application.onCreate completes in tests),
 * prevents duplicate initialization, and surfaces clear diagnostics if Google Services
 * resources (`google-services.json`) are missing without ever logging secrets or API keys.
 */
object FirebaseInitializer {

    private val lock = Any()

    @Volatile
    private var lastStatus: FirebaseInitStatus? = null

    fun currentStatus(): FirebaseInitStatus? = lastStatus

    fun initializeIfPossible(context: Context): FirebaseInitStatus {
        val appContext = context.applicationContext ?: context
        synchronized(lock) {
            if (FirebaseApp.getApps(appContext).isNotEmpty()) {
                return FirebaseInitStatus.Ready.also { lastStatus = it }
            }

            if (!hasGoogleServicesResources(appContext)) {
                val msg = buildMissingConfigMessage(appContext.packageName)
                Log.e(TAG, msg)
                return FirebaseInitStatus.MissingConfiguration(msg).also { lastStatus = it }
            }

            return try {
                val app = FirebaseApp.initializeApp(appContext)
                if (app != null || FirebaseApp.getApps(appContext).isNotEmpty()) {
                    Log.d(TAG, "FirebaseApp initialized for package ${appContext.packageName}.")
                    FirebaseInitStatus.Ready
                } else {
                    val msg = buildMissingConfigMessage(appContext.packageName)
                    Log.e(TAG, msg)
                    FirebaseInitStatus.MissingConfiguration(msg)
                }
            } catch (e: Exception) {
                val msg = "Firebase initialization failed for ${appContext.packageName}: " +
                    (e.localizedMessage ?: e::class.java.simpleName)
                Log.e(TAG, msg, e)
                FirebaseInitStatus.Failed(msg)
            }.also { lastStatus = it }
        }
    }

    fun ensureInitialized(context: Context): FirebaseApp {
        val appContext = context.applicationContext ?: context
        return when (val status = initializeIfPossible(appContext)) {
            FirebaseInitStatus.Ready -> FirebaseApp.getInstance()
            is FirebaseInitStatus.MissingConfiguration -> throw FirebaseConfigurationException(status.reason)
            is FirebaseInitStatus.Failed -> throw FirebaseConfigurationException(status.reason)
        }
    }

    fun isInitialized(context: Context): Boolean {
        val appContext = context.applicationContext ?: context
        return FirebaseApp.getApps(appContext).isNotEmpty()
    }

    internal fun hasGoogleServicesResources(context: Context): Boolean {
        val options = runCatching { FirebaseOptions.fromResource(context) }.getOrNull()
        if (options != null && options.applicationId.isNotBlank() && options.apiKey.isNotBlank()) {
            return true
        }
        val appIdRes = context.resources.getIdentifier("google_app_id", "string", context.packageName)
        val apiKeyRes = context.resources.getIdentifier("google_api_key", "string", context.packageName)
        if (appIdRes == 0 || apiKeyRes == 0) return false
        val appId = runCatching { context.getString(appIdRes) }.getOrNull()
        val apiKey = runCatching { context.getString(apiKeyRes) }.getOrNull()
        return !appId.isNullOrBlank() && !apiKey.isNullOrBlank()
    }

    private fun buildMissingConfigMessage(packageName: String): String =
        "Firebase configuration is missing or incomplete for $packageName. " +
            "Verify app/google-services.json matches applicationId '$packageName' and the Google Services plugin is applied."
}
