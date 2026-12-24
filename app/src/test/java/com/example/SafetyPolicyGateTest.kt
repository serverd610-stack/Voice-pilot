package com.example

import com.example.safety.BankingAppBlocker
import com.example.safety.PolicyCheckResult
import com.example.safety.SafetyPolicyGate
import com.example.safety.SensitiveCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyPolicyGateTest {

    @Test
    fun blocksPasswordFieldAndCredentialKeywords() {
        val flagBlocked = SafetyPolicyGate.evaluate(
            toolName = "type_text",
            target = "login_box",
            text = "hunter2",
            isPasswordField = true,
        )
        assertTrue(flagBlocked is PolicyCheckResult.BlockedPassword)

        val keywordBlocked = SafetyPolicyGate.evaluate(
            toolName = "type_text",
            target = "Account Password",
            text = "secret123",
            isPasswordField = false,
        )
        assertTrue(keywordBlocked is PolicyCheckResult.BlockedPassword)

        assertTrue(SafetyPolicyGate.isPasswordDescriptor("Enter 2FA code"))
        assertFalse(SafetyPolicyGate.isPasswordDescriptor("Search restaurants"))
    }

    @Test
    fun requiresConfirmationForSendDeletePay() {
        val sendCheck = SafetyPolicyGate.evaluate(
            toolName = "tap",
            target = "Send Draft",
            declaredCategory = "send",
        )
        assertTrue(sendCheck is PolicyCheckResult.RequiresConfirmation)
        assertEquals(
            SensitiveCategory.SEND,
            (sendCheck as PolicyCheckResult.RequiresConfirmation).category,
        )

        val deleteCheck = SafetyPolicyGate.evaluate(
            toolName = "tap",
            target = "Delete Selected Note",
        )
        assertTrue(deleteCheck is PolicyCheckResult.RequiresConfirmation)
        assertEquals(
            SensitiveCategory.DELETE,
            (deleteCheck as PolicyCheckResult.RequiresConfirmation).category,
        )

        val payCheck = SafetyPolicyGate.evaluate(
            toolName = "tap",
            target = "Pay Invoice",
        )
        assertTrue(payCheck is PolicyCheckResult.RequiresConfirmation)
        assertEquals(
            SensitiveCategory.PAY,
            (payCheck as PolicyCheckResult.RequiresConfirmation).category,
        )
    }

    @Test
    fun allowsSafeWorkspaceInteractions() {
        val safeTap = SafetyPolicyGate.evaluate(
            toolName = "tap",
            target = "Add Note",
            declaredCategory = "safe",
        )
        assertEquals(PolicyCheckResult.Allowed, safeTap)
    }

    @Test
    fun blocksBankingPackagesAndAppNames() {
        assertTrue(BankingAppBlocker.isBankingPackage("com.chase.sig.android"))
        assertTrue(BankingAppBlocker.isBankingPackage("com.paypal.android.p2pmobile"))
        assertTrue(BankingAppBlocker.isBankingPackage("com.google.android.apps.walletnfcrel"))
        assertTrue(BankingAppBlocker.isBankingAppName("Wells Fargo Mobile"))
        assertTrue(BankingAppBlocker.isBankingAppName("First Federal Credit Union"))

        assertFalse(BankingAppBlocker.isBankingPackage("com.android.chrome"))
        assertFalse(BankingAppBlocker.isBankingAppName("Notes"))
    }
}
