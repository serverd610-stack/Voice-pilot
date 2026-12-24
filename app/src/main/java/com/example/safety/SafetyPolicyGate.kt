package com.example.safety

enum class SensitiveCategory(val label: String) {
    SEND("Send"),
    DELETE("Delete"),
    PAY("Pay"),
}

data class PendingSafetyConfirmation(
    val id: String,
    val category: SensitiveCategory,
    val toolName: String,
    val summary: String,
    val detail: String,
)

sealed interface PolicyCheckResult {
    data object Allowed : PolicyCheckResult
    data class BlockedPassword(val reason: String) : PolicyCheckResult
    data class RequiresConfirmation(
        val category: SensitiveCategory,
        val summary: String,
        val detail: String,
    ) : PolicyCheckResult
}

object SafetyPolicyGate {

    private val passwordFieldKeywords = listOf(
        "password",
        "passcode",
        "pin",
        "otp",
        "verification code",
        "2fa",
        "cvv",
        "cvc",
        "secret",
        "ssn",
        "social security",
        "private key",
        "seed phrase",
        "credential",
    )

    private val sendKeywords = listOf(
        "send",
        "submit",
        "reply",
        "forward",
        "post",
        "publish",
        "tweet",
        "mail",
        "dm",
    )

    private val deleteKeywords = listOf(
        "delete",
        "remove",
        "erase",
        "trash",
        "purge",
        "clear all",
        "wipe",
        "uninstall",
    )

    private val payKeywords = listOf(
        "pay",
        "purchase",
        "checkout",
        "buy",
        "transfer",
        "tip",
        "subscribe",
        "place order",
        "confirm order",
        "send money",
    )

    fun isPasswordDescriptor(descriptor: String?): Boolean {
        val lower = descriptor?.lowercase() ?: return false
        return passwordFieldKeywords.any { kw -> lower.contains(kw) }
    }

    fun evaluate(
        toolName: String,
        target: String = "",
        text: String = "",
        isPasswordField: Boolean = false,
        declaredCategory: String? = null,
    ): PolicyCheckResult {
        val targetLower = target.lowercase()
        val textLower = text.lowercase()
        val combined = "$targetLower $textLower"

        // 1. Strict Password & Credential Block (never read or type passwords)
        if (isPasswordField ||
            isPasswordDescriptor(targetLower) ||
            (toolName == "type_text" && isPasswordDescriptor(textLower))
        ) {
            return PolicyCheckResult.BlockedPassword(
                "Blocked by privacy policy: VoicePilot never reads or types passwords, PINs, or secret credentials."
            )
        }

        // 2. Ask Before Sending, Deleting, or Paying
        val category = parseExplicitCategory(declaredCategory)
            ?: detectSensitiveCategory(combined)

        if (category != null) {
            val summary = when (category) {
                SensitiveCategory.SEND -> "Confirm sending content"
                SensitiveCategory.DELETE -> "Confirm deleting item"
                SensitiveCategory.PAY -> "Confirm payment action"
            }
            val detail = buildString {
                append("Action: ")
                append(toolName)
                if (target.isNotBlank()) {
                    append(" • Target: ")
                    append(target)
                }
                if (text.isNotBlank()) {
                    append("\nContent: \"")
                    append(text.take(160))
                    append("\"")
                }
            }
            return PolicyCheckResult.RequiresConfirmation(
                category = category,
                summary = summary,
                detail = detail,
            )
        }

        return PolicyCheckResult.Allowed
    }

    private fun parseExplicitCategory(raw: String?): SensitiveCategory? {
        return when (raw?.trim()?.lowercase()) {
            "send" -> SensitiveCategory.SEND
            "delete" -> SensitiveCategory.DELETE
            "pay" -> SensitiveCategory.PAY
            else -> null
        }
    }

    private fun detectSensitiveCategory(text: String): SensitiveCategory? {
        return when {
            payKeywords.any { text.contains(it) } -> SensitiveCategory.PAY
            deleteKeywords.any { text.contains(it) } -> SensitiveCategory.DELETE
            sendKeywords.any { text.contains(it) } -> SensitiveCategory.SEND
            else -> null
        }
    }
}
