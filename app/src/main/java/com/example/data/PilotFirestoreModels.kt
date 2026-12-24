package com.example.data

import androidx.annotation.Keep
import com.example.actions.ActionLogEntry
import com.example.actions.ActionLogStatus
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class UserSettings(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String? = null,
    val preferredVoice: String = "Aoede",
    val onboardingCompleted: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class PersistedActionLog(
    @DocumentId val id: String = "",
    val userId: String = "",
    val toolName: String = "",
    val summary: String = "",
    val status: String = ActionLogStatus.EXECUTED.name,
    val timeLabel: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    fun toActionLogEntry(): ActionLogEntry {
        val resolvedStatus = enumValues<ActionLogStatus>()
            .firstOrNull { it.name == status }
            ?: ActionLogStatus.EXECUTED
        return ActionLogEntry(
            id = id,
            timestamp = timeLabel.ifBlank { "--:--:--" },
            toolName = toolName,
            summary = summary,
            status = resolvedStatus,
        )
    }
}

sealed interface FirestoreUiState<out T> {
    data object Loading : FirestoreUiState<Nothing>
    data class Success<T>(val data: T) : FirestoreUiState<T>
    data class Error(val message: String) : FirestoreUiState<Nothing>
}
