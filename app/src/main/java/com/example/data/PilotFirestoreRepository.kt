package com.example.data

import android.content.Context
import com.example.R
import com.example.actions.ActionLogEntry
import com.example.ai.FirebaseInitializer
import com.example.ai.GeminiLiveClient
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.UUID

private val VALID_ID_REGEX = Regex("^[a-zA-Z0-9_\\-]{1,128}$")

class PilotFirestoreRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
) {
    constructor(context: Context) : this(createFirestore(context))

    companion object {
        fun createFirestore(context: Context): FirebaseFirestore {
            val appContext = context.applicationContext
            FirebaseInitializer.ensureInitialized(appContext)
            val databaseId = appContext.getString(R.string.firestore_database_id).trim()
            check(databaseId.isNotEmpty()) {
                "Firestore database ID is not configured."
            }
            return FirebaseFirestore.getInstance(databaseId)
        }
    }

    private fun requireUserId(): String {
        val uid = auth.currentUser?.uid
        if (uid.isNullOrBlank()) {
            throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
        }
        return uid
    }

    fun observeUserSettings(userId: String): Flow<UserSettings?> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Signed-in user mismatch; refusing cross-user settings read." }
        val docRef = db.collection("users").document(uid)
        val path = docRef.path
        emitAll(
            docRef.snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            UserSettings::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                        )
                    } else {
                        null
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observeActionLogs(userId: String): Flow<List<PersistedActionLog>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Signed-in user mismatch; refusing cross-user log read." }
        val path = "users/$uid/actionLogs"
        emitAll(
            db.collection("users")
                .document(uid)
                .collection("actionLogs")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(40)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        PersistedActionLog::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun saveUserSettings(
        userId: String,
        displayName: String?,
        preferredVoice: String,
        onboardingCompleted: Boolean,
    ): Result<Unit> {
        var docPath = "users/$userId"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user changed; refusing cross-user write." }
            require(VALID_ID_REGEX.matches(uid)) { "Invalid user ID format." }
            val validatedVoice = if (preferredVoice in GeminiLiveClient.AVAILABLE_VOICES) {
                preferredVoice
            } else {
                GeminiLiveClient.AVAILABLE_VOICES.first()
            }
            val cleanName = displayName?.trim()?.take(80)?.takeIf { it.isNotEmpty() }

            val docRef = db.collection("users").document(uid)
            docPath = docRef.path
            val existing = docRef.get().await()
            if (!existing.exists()) {
                val createPayload = mutableMapOf<String, Any>(
                    "userId" to uid,
                    "preferredVoice" to validatedVoice,
                    "onboardingCompleted" to onboardingCompleted,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
                cleanName?.let { createPayload["displayName"] = it }
                docRef.set(createPayload).await()
            } else {
                val updatePayload = mutableMapOf<String, Any>(
                    "preferredVoice" to validatedVoice,
                    "onboardingCompleted" to onboardingCompleted,
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
                cleanName?.let { updatePayload["displayName"] = it }
                docRef.update(updatePayload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun recordActionLog(
        userId: String,
        entry: ActionLogEntry,
    ): Result<Unit> {
        var docPath = "users/$userId/actionLogs"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user changed; refusing cross-user log write." }
            val safeId = entry.id.takeIf { VALID_ID_REGEX.matches(it) } ?: UUID.randomUUID().toString()
            val safeTool = entry.toolName.trim().ifBlank { "action" }.take(64)
            val safeSummary = entry.summary.trim().ifBlank { "Action recorded" }.take(500)
            val safeTimeLabel = entry.timestamp.trim().ifBlank { "--:--:--" }.take(32)

            val docRef = db.collection("users")
                .document(uid)
                .collection("actionLogs")
                .document(safeId)
            docPath = docRef.path

            val payload = mapOf<String, Any>(
                "userId" to uid,
                "toolName" to safeTool,
                "summary" to safeSummary,
                "status" to entry.status.name,
                "timeLabel" to safeTimeLabel,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            )
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun clearActionLogs(userId: String): Result<Unit> {
        val path = "users/$userId/actionLogs"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Signed-in user changed; refusing cross-user delete." }
            val snapshot = db.collection("users")
                .document(uid)
                .collection("actionLogs")
                .get()
                .await()
            if (!snapshot.isEmpty) {
                val batch = db.batch()
                snapshot.documents.forEach { doc -> batch.delete(doc.reference) }
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }
}
