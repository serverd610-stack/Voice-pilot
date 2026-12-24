package com.example.actions

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import com.example.accessibility.AccessibilityBridge
import com.example.safety.BankingAppBlocker
import com.example.safety.PolicyCheckResult
import com.example.safety.SafetyPolicyGate
import com.google.firebase.ai.type.FunctionCallPart
import com.google.firebase.ai.type.FunctionResponsePart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class ActionLogStatus {
    EXECUTED,
    CONFIRMED,
    CANCELLED,
    BLOCKED_POLICY,
    FAILED,
}

data class ActionLogEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: String = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()),
    val toolName: String,
    val summary: String,
    val status: ActionLogStatus,
)

data class WorkspaceNote(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val body: String,
)

data class WorkspaceUiState(
    val notes: List<WorkspaceNote> = listOf(
        WorkspaceNote(id = "n1", title = "Grocery Run", body = "Almond milk, coffee beans, sourdough, berries"),
        WorkspaceNote(id = "n2", title = "Flight Check-In", body = "Tomorrow 8:40 AM — Gate B14"),
        WorkspaceNote(id = "n3", title = "Weekend Demo", body = "Test VoicePilot screen share & safety guardrails"),
    ),
    val selectedNoteId: String? = "n1",
    val composerRecipient: String = "Alex Rivera",
    val composerMessage: String = "On my way — see you at 5:30 PM!",
    val lastSentSummary: String? = null,
    val pendingInvoiceAmount: String = "$24.00",
    val invoicePaid: Boolean = false,
    val searchQuery: String = "",
    val scrollIndex: Int = 0,
    val lastActionBanner: String? = null,
    val passwordDemoValue: String = "",
)

interface WorkspaceDriver {
    fun onTap(targetLabel: String, xNorm: Double?, yNorm: Double?): String
    fun onScroll(direction: String, amount: String?): String
    fun onTypeText(targetField: String, text: String): String
    fun onBack(): String
}

class AssistantActionExecutor(
    private val context: Context,
    private val workspaceDriver: WorkspaceDriver,
    private val requestUserConfirmation: suspend (PolicyCheckResult.RequiresConfirmation, String) -> Boolean,
    private val onLogRecorded: ((ActionLogEntry) -> Unit)? = null,
) {
    private val _actionLogs = MutableStateFlow<List<ActionLogEntry>>(emptyList())
    val actionLogs: StateFlow<List<ActionLogEntry>> = _actionLogs.asStateFlow()

    suspend fun execute(call: FunctionCallPart): FunctionResponsePart {
        AccessibilityBridge.updateOverlayStatus(com.example.accessibility.OverlayStatusMode.WORKING)
        return try {
            val args = call.args
            when (call.name) {
                AssistantTools.TOOL_OPEN_APP -> handleOpenApp(call, args)
                AssistantTools.TOOL_TAP -> handleTap(call, args)
                AssistantTools.TOOL_SCROLL -> handleScroll(call, args)
                AssistantTools.TOOL_TYPE_TEXT -> handleTypeText(call, args)
                AssistantTools.TOOL_BACK -> handleBack(call)
                else -> {
                    val msg = "Unknown tool: ${call.name}"
                    appendLog(call.name, msg, ActionLogStatus.FAILED)
                    buildResponse(call, ok = false, message = msg)
                }
            }
        } finally {
            AccessibilityBridge.updateOverlayStatus(com.example.accessibility.OverlayStatusMode.LISTENING)
        }
    }

    private suspend fun handleOpenApp(
        call: FunctionCallPart,
        args: Map<String, JsonElement>,
    ): FunctionResponsePart {
        val appName = args["app_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val packageHint = args["package_hint"]?.jsonPrimitive?.contentOrNull?.trim()
        val declaredCategory = args["action_category"]?.jsonPrimitive?.contentOrNull

        if (appName.isBlank() && packageHint.isNullOrBlank()) {
            val msg = "Missing app_name parameter."
            appendLog(call.name, msg, ActionLogStatus.FAILED)
            return buildResponse(call, ok = false, message = msg)
        }

        if (BankingAppBlocker.isBankingAppName(appName) || BankingAppBlocker.isBankingPackage(packageHint)) {
            val reason = BankingAppBlocker.blockedReason(appName.ifBlank { packageHint.orEmpty() })
            appendLog(call.name, reason, ActionLogStatus.BLOCKED_POLICY)
            return buildResponse(call, ok = false, message = reason, blocked = true)
        }

        val check = SafetyPolicyGate.evaluate(
            toolName = call.name,
            target = appName,
            declaredCategory = declaredCategory,
        )
        if (!passesPolicy(call.name, check)) {
            val msg = policyRejectionMessage(check)
            return buildResponse(call, ok = false, message = msg, blocked = check is PolicyCheckResult.BlockedPassword)
        }

        val launchResult = launchAppViaIntent(appName, packageHint)
        val status = when {
            launchResult.third -> ActionLogStatus.BLOCKED_POLICY
            launchResult.first && check is PolicyCheckResult.RequiresConfirmation -> ActionLogStatus.CONFIRMED
            launchResult.first -> ActionLogStatus.EXECUTED
            else -> ActionLogStatus.FAILED
        }
        appendLog(call.name, launchResult.second, status)
        return buildResponse(call, ok = launchResult.first, message = launchResult.second, blocked = launchResult.third)
    }

    private suspend fun handleTap(
        call: FunctionCallPart,
        args: Map<String, JsonElement>,
    ): FunctionResponsePart {
        val target = args["target_label"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val xNorm = args["x_norm"]?.jsonPrimitive?.doubleOrNull
        val yNorm = args["y_norm"]?.jsonPrimitive?.doubleOrNull
        val declaredCategory = args["action_category"]?.jsonPrimitive?.contentOrNull

        checkBankingForeground(call.name)?.let { return buildResponse(call, ok = false, message = it, blocked = true) }

        val externalActive = AccessibilityBridge.isExternalControlActive(context.packageName)
        val inspectedLabel = if (externalActive) {
            AccessibilityBridge.inspectTapTarget(target, xNorm, yNorm).orEmpty()
        } else {
            ""
        }

        val effectiveTarget = listOf(target, inspectedLabel).filter { it.isNotBlank() }.joinToString(" | ")
        val check = SafetyPolicyGate.evaluate(
            toolName = call.name,
            target = effectiveTarget,
            declaredCategory = declaredCategory,
        )
        if (!passesPolicy(call.name, check)) {
            val msg = policyRejectionMessage(check)
            return buildResponse(call, ok = false, message = msg, blocked = check is PolicyCheckResult.BlockedPassword)
        }

        if (externalActive) {
            val outcome = AccessibilityBridge.performTap(target, xNorm, yNorm)
            val status = when {
                outcome.blocked -> ActionLogStatus.BLOCKED_POLICY
                outcome.success && check is PolicyCheckResult.RequiresConfirmation -> ActionLogStatus.CONFIRMED
                outcome.success -> ActionLogStatus.EXECUTED
                else -> ActionLogStatus.FAILED
            }
            appendLog(call.name, outcome.message, status)
            return buildResponse(call, ok = outcome.success, message = outcome.message, blocked = outcome.blocked)
        }

        val resultMessage = workspaceDriver.onTap(target, xNorm, yNorm)
        val status = if (check is PolicyCheckResult.RequiresConfirmation) {
            ActionLogStatus.CONFIRMED
        } else {
            ActionLogStatus.EXECUTED
        }
        appendLog(call.name, resultMessage, status)
        return buildResponse(call, ok = true, message = resultMessage)
    }

    private suspend fun handleScroll(
        call: FunctionCallPart,
        args: Map<String, JsonElement>,
    ): FunctionResponsePart {
        val direction = args["direction"]?.jsonPrimitive?.contentOrNull ?: "down"
        val amount = args["amount"]?.jsonPrimitive?.contentOrNull

        checkBankingForeground(call.name)?.let { return buildResponse(call, ok = false, message = it, blocked = true) }

        if (AccessibilityBridge.isExternalControlActive(context.packageName)) {
            val outcome = AccessibilityBridge.performScroll(direction, amount)
            val status = when {
                outcome.blocked -> ActionLogStatus.BLOCKED_POLICY
                outcome.success -> ActionLogStatus.EXECUTED
                else -> ActionLogStatus.FAILED
            }
            appendLog(call.name, outcome.message, status)
            return buildResponse(call, ok = outcome.success, message = outcome.message, blocked = outcome.blocked)
        }

        val resultMessage = workspaceDriver.onScroll(direction, amount)
        appendLog(call.name, resultMessage, ActionLogStatus.EXECUTED)
        return buildResponse(call, ok = true, message = resultMessage)
    }

    private suspend fun handleTypeText(
        call: FunctionCallPart,
        args: Map<String, JsonElement>,
    ): FunctionResponsePart {
        val text = args["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val targetField = args["target_field"]?.jsonPrimitive?.contentOrNull ?: "note"
        val isPassword = args["is_password_field"]?.jsonPrimitive?.booleanOrNull ?: false
        val declaredCategory = args["action_category"]?.jsonPrimitive?.contentOrNull

        checkBankingForeground(call.name)?.let { return buildResponse(call, ok = false, message = it, blocked = true) }

        val check = SafetyPolicyGate.evaluate(
            toolName = call.name,
            target = targetField,
            text = text,
            isPasswordField = isPassword,
            declaredCategory = declaredCategory,
        )
        if (!passesPolicy(call.name, check)) {
            val msg = policyRejectionMessage(check)
            return buildResponse(call, ok = false, message = msg, blocked = check is PolicyCheckResult.BlockedPassword)
        }

        if (AccessibilityBridge.isExternalControlActive(context.packageName)) {
            val outcome = AccessibilityBridge.performTypeText(targetField, text)
            val status = when {
                outcome.blocked -> ActionLogStatus.BLOCKED_POLICY
                outcome.success && check is PolicyCheckResult.RequiresConfirmation -> ActionLogStatus.CONFIRMED
                outcome.success -> ActionLogStatus.EXECUTED
                else -> ActionLogStatus.FAILED
            }
            appendLog(call.name, outcome.message, status)
            return buildResponse(call, ok = outcome.success, message = outcome.message, blocked = outcome.blocked)
        }

        val resultMessage = workspaceDriver.onTypeText(targetField, text)
        val status = if (check is PolicyCheckResult.RequiresConfirmation) {
            ActionLogStatus.CONFIRMED
        } else {
            ActionLogStatus.EXECUTED
        }
        appendLog(call.name, resultMessage, status)
        return buildResponse(call, ok = true, message = resultMessage)
    }

    private suspend fun handleBack(call: FunctionCallPart): FunctionResponsePart {
        if (AccessibilityBridge.isExternalControlActive(context.packageName)) {
            val outcome = AccessibilityBridge.performBack()
            val status = if (outcome.success) ActionLogStatus.EXECUTED else ActionLogStatus.FAILED
            appendLog(call.name, outcome.message, status)
            return buildResponse(call, ok = outcome.success, message = outcome.message)
        }

        val resultMessage = workspaceDriver.onBack()
        appendLog(call.name, resultMessage, ActionLogStatus.EXECUTED)
        return buildResponse(call, ok = true, message = resultMessage)
    }

    private fun checkBankingForeground(toolName: String): String? {
        val fgPkg = AccessibilityBridge.currentForegroundPackage()
        if (AccessibilityBridge.isBankingForeground.value || BankingAppBlocker.isBankingPackage(fgPkg)) {
            val reason = BankingAppBlocker.blockedReason(fgPkg ?: "foreground banking app")
            appendLog(toolName, reason, ActionLogStatus.BLOCKED_POLICY)
            return reason
        }
        return null
    }

    private suspend fun passesPolicy(toolName: String, check: PolicyCheckResult): Boolean {
        return when (check) {
            PolicyCheckResult.Allowed -> true
            is PolicyCheckResult.BlockedPassword -> {
                appendLog(toolName, check.reason, ActionLogStatus.BLOCKED_POLICY)
                false
            }
            is PolicyCheckResult.RequiresConfirmation -> {
                val approved = if (AccessibilityBridge.isExternalControlActive(context.packageName)) {
                    AccessibilityBridge.requestOverlayConfirmation(
                        categoryLabel = check.category.label,
                        summary = check.summary,
                        detail = check.detail,
                    ) ?: requestUserConfirmation(check, toolName)
                } else {
                    requestUserConfirmation(check, toolName)
                }
                if (!approved) {
                    appendLog(toolName, "Cancelled by user: ${check.summary}", ActionLogStatus.CANCELLED)
                }
                approved
            }
        }
    }

    private fun policyRejectionMessage(check: PolicyCheckResult): String {
        return when (check) {
            is PolicyCheckResult.BlockedPassword -> check.reason
            is PolicyCheckResult.RequiresConfirmation -> "User cancelled ${check.category.label.lowercase()} action."
            PolicyCheckResult.Allowed -> "Allowed"
        }
    }

    private fun launchAppViaIntent(appName: String, packageHint: String?): Triple<Boolean, String, Boolean> {
        val pm = context.packageManager
        val normalized = appName.lowercase().trim()

        if (!packageHint.isNullOrBlank()) {
            if (BankingAppBlocker.isBankingPackage(packageHint)) {
                return Triple(false, BankingAppBlocker.blockedReason(packageHint), true)
            }
            pm.getLaunchIntentForPackage(packageHint)?.let { intent ->
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return Triple(true, "Opened $appName ($packageHint)", false)
            }
        }

        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(mainIntent, 0)
        }

        val matched = resolveInfos.firstOrNull { info ->
            val label = info.loadLabel(pm).toString().lowercase()
            label == normalized || label.contains(normalized) || normalized.contains(label)
        }
        if (matched != null) {
            val pkg = matched.activityInfo.packageName
            if (BankingAppBlocker.isBankingPackage(pkg)) {
                return Triple(false, BankingAppBlocker.blockedReason(matched.loadLabel(pm).toString()), true)
            }
            pm.getLaunchIntentForPackage(pkg)?.let { intent ->
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return Triple(true, "Opened ${matched.loadLabel(pm)}", false)
            }
        }

        val systemIntent: Intent? = when {
            normalized.contains("setting") -> Intent(Settings.ACTION_SETTINGS)
            normalized.contains("browser") || normalized.contains("chrome") || normalized.contains("web") ->
                Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))
            normalized.contains("camera") -> Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            normalized.contains("map") -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0"))
            normalized.contains("dial") || normalized.contains("phone") ->
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:"))
            normalized.contains("mail") || normalized.contains("gmail") ->
                Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
            else -> null
        }

        if (systemIntent != null) {
            systemIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val canHandle = systemIntent.resolveActivity(pm) != null
            if (canHandle) {
                context.startActivity(systemIntent)
                return Triple(true, "Launched $appName via system Intent", false)
            }
        }

        return Triple(false, "Could not find an installed app matching '$appName'.", false)
    }

    private fun appendLog(toolName: String, summary: String, status: ActionLogStatus) {
        val entry = ActionLogEntry(toolName = toolName, summary = summary, status = status)
        _actionLogs.update { current ->
            (listOf(entry) + current).take(40)
        }
        onLogRecorded?.invoke(entry)
    }

    private fun buildResponse(
        call: FunctionCallPart,
        ok: Boolean,
        message: String,
        blocked: Boolean = false,
    ): FunctionResponsePart {
        val payload = JsonObject(
            mapOf(
                "success" to JsonPrimitive(ok),
                "blocked" to JsonPrimitive(blocked),
                "message" to JsonPrimitive(message),
            )
        )
        return FunctionResponsePart(
            name = call.name,
            response = payload,
            id = call.id,
        )
    }
}
