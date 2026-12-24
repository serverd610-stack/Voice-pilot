package com.example.actions

import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.Schema

object AssistantTools {

    const val TOOL_OPEN_APP = "open_app"
    const val TOOL_TAP = "tap"
    const val TOOL_SCROLL = "scroll"
    const val TOOL_TYPE_TEXT = "type_text"
    const val TOOL_BACK = "back"

    val declarations: List<FunctionDeclaration> = listOf(
        FunctionDeclaration(
            name = TOOL_OPEN_APP,
            description = "Open an installed Android app or system utility (such as Settings, Browser, Maps, Camera, Dialer, Email, Calendar, or Calculator) by app name.",
            parameters = mapOf(
                "app_name" to Schema.string("Human-readable app name to open, e.g. 'Settings', 'Browser', 'Maps', 'Camera'."),
                "package_hint" to Schema.string("Optional Android package name hint if known, e.g. 'com.android.settings'."),
                "action_category" to Schema.enumeration(
                    values = listOf("safe", "send", "delete", "pay"),
                    description = "Safety category of this action."
                )
            ),
            optionalParameters = listOf("package_hint", "action_category")
        ),
        FunctionDeclaration(
            name = TOOL_TAP,
            description = "Tap a UI element or button by its visible label or normalized screen coordinates inside the VoicePilot Workspace.",
            parameters = mapOf(
                "target_label" to Schema.string("Visible label or description of the UI control to tap, e.g. 'Send Draft', 'Delete Note', 'Pay Invoice', 'Add Note'."),
                "x_norm" to Schema.double("Optional normalized X coordinate from 0.0 to 1.0."),
                "y_norm" to Schema.double("Optional normalized Y coordinate from 0.0 to 1.0."),
                "action_category" to Schema.enumeration(
                    values = listOf("safe", "send", "delete", "pay"),
                    description = "Use 'send', 'delete', or 'pay' whenever tapping would send, delete, or pay."
                )
            ),
            optionalParameters = listOf("x_norm", "y_norm", "action_category")
        ),
        FunctionDeclaration(
            name = TOOL_SCROLL,
            description = "Scroll the active workspace list or content up, down, to top, or to bottom.",
            parameters = mapOf(
                "direction" to Schema.enumeration(
                    values = listOf("up", "down", "top", "bottom"),
                    description = "Scroll direction."
                ),
                "amount" to Schema.enumeration(
                    values = listOf("small", "medium", "large"),
                    description = "How far to scroll."
                )
            ),
            optionalParameters = listOf("amount")
        ),
        FunctionDeclaration(
            name = TOOL_TYPE_TEXT,
            description = "Type text into a non-password field in the VoicePilot Workspace (such as note title, message recipient, message body, or search). NEVER call this for passwords, PINs, or secrets.",
            parameters = mapOf(
                "text" to Schema.string("The text to enter."),
                "target_field" to Schema.string("Target field name, e.g. 'note', 'recipient', 'message', or 'search'."),
                "is_password_field" to Schema.boolean("True if the field is a password, PIN, OTP, or secret credential field."),
                "action_category" to Schema.enumeration(
                    values = listOf("safe", "send", "delete", "pay"),
                    description = "Safety category of this input."
                )
            ),
            optionalParameters = listOf("target_field", "is_password_field", "action_category")
        ),
        FunctionDeclaration(
            name = TOOL_BACK,
            description = "Navigate back to the previous tab, close an open dialog, or return to the Voice cockpit.",
            parameters = emptyMap(),
            optionalParameters = emptyList()
        ),
    )
}
