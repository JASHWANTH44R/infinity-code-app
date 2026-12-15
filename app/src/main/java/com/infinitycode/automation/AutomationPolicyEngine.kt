package com.infinitycode.automation

import android.text.InputType
import java.util.Locale

data class PolicyEvaluationResult(
    val requiresConfirmation: Boolean,
    val reasons: List<AutomationRiskReason>,
    val isSessionPromptOnly: Boolean,
    val isSensitiveText: Boolean,
)

/**
 * Pure, deterministic, code-enforced safety policy for `infinity_automation_mcp`.
 *
 * Security invariant:
 * - Never relies on LLM prompts or agent instructions to "ask before destructive actions".
 * - Evaluates Android Accessibility signals (`isPassword`, `inputType`, package names, control text,
 *   user-configured sensitive package list, session/idle state) in Kotlin code.
 * - Fails closed via conservative fallback whenever a target node or foreground package cannot be
 *   positively verified as non-sensitive.
 */
object AutomationPolicyEngine {

    const val SESSION_IDLE_RECONFIRM_MS: Long = 10L * 60L * 1000L // 10 minutes

    private val SYSTEM_PERMISSION_OR_INSTALLER_PACKAGES = setOf(
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "com.samsung.android.permissioncontroller",
        "com.miui.securitycenter",
    )

    private val SETTINGS_PACKAGES = setOf(
        "com.android.settings",
        "com.samsung.android.settings",
    )

    private val PASSWORD_OR_OTP_REGEX = Regex(
        pattern = """\b(password|passcode|passphrase|pin|otp|2fa|mfa|cvv|cvc|security\s*code|verification\s*code|one[-\s]*time|auth(entication)?\s*code|secret\s*key|seed\s*phrase|recovery\s*phrase)\b""",
        option = RegexOption.IGNORE_CASE,
    )

    private val SETTINGS_DANGEROUS_CONTROL_REGEX = Regex(
        pattern = """\b(uninstall|clear\s*(all\s*)?data|clear\s*storage|factory(\s*data)?\s*reset|erase\s*all\s*data|reset\s*(phone|device|options)|deactivate|device\s*admin|accessibility|force\s*stop)\b""",
        option = RegexOption.IGNORE_CASE,
    )

    private val DESTRUCTIVE_OR_OUTWARD_ACTION_REGEX = Regex(
        pattern = """\b(uninstall|clear\s*data|clear\s*storage|factory\s*reset|erase\s*all|delete\s*(account|forever|permanently|wallet)|pay(\s*now)?|send\s*(money|payment|funds|transfer|crypto)|transfer(\s*now)?|confirm\s*(payment|transfer|order|purchase|transaction)|purchase|buy\s*now|place\s*order|authorize\s*payment|checkout|submit\s*order|grant\s*permission|allow\s*all\s*the\s*time)\b""",
        option = RegexOption.IGNORE_CASE,
    )

    fun isPasswordInputType(inputType: Int): Boolean {
        if (inputType == 0) return false
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (cls) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    fun isSensitivePasswordOrOtpNode(
        node: UiTreeNode,
        allNodes: List<UiTreeNode> = emptyList(),
    ): Boolean {
        if (node.isPassword || isPasswordInputType(node.inputType)) return true
        val combined = listOf(node.text, node.contentDescription, node.hintText, node.viewIdResourceName)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        if (PASSWORD_OR_OTP_REGEX.containsMatchIn(combined)) return true

        // Check nearby label nodes (within 120px vertically above or horizontally overlapping) for OTP/PIN prompts.
        if (allNodes.isNotEmpty() && (node.editable || node.clickable)) {
            val nearSensitiveLabel = allNodes.any { other ->
                if (other.id == node.id) return@any false
                val labelText = listOf(other.text, other.contentDescription, other.hintText)
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                if (labelText.isBlank() || !PASSWORD_OR_OTP_REGEX.containsMatchIn(labelText)) return@any false
                val verticalGap = node.bounds.top - other.bounds.bottom
                val horizontalOverlap = other.bounds.left <= node.bounds.right + 80 &&
                    other.bounds.right >= node.bounds.left - 80
                (verticalGap in -40..180 && horizontalOverlap)
            }
            if (nearSensitiveLabel) return true
        }
        return false
    }

    fun isSystemPermissionOrInstallerPackage(packageName: String?): Boolean {
        val pkg = packageName?.trim()?.lowercase(Locale.US).orEmpty()
        if (pkg.isEmpty()) return false
        if (pkg in SYSTEM_PERMISSION_OR_INSTALLER_PACKAGES) return true
        return pkg.contains("permissioncontroller") || pkg.contains("packageinstaller")
    }

    fun isDestructiveSettingsScreenOrNode(
        packageName: String?,
        targetNode: UiTreeNode?,
        allNodes: List<UiTreeNode>,
    ): Boolean {
        val pkg = packageName?.trim()?.lowercase(Locale.US).orEmpty()
        if (pkg !in SETTINGS_PACKAGES) return false
        if (targetNode != null) {
            val combined = listOf(targetNode.text, targetNode.contentDescription, targetNode.hintText, targetNode.viewIdResourceName)
                .joinToString(" ")
            if (SETTINGS_DANGEROUS_CONTROL_REGEX.containsMatchIn(combined)) return true
        }
        // Also check if the active Settings screen is currently showing an uninstall / clear-data / reset prompt.
        return allNodes.any { n ->
            val t = listOf(n.text, n.contentDescription).joinToString(" ")
            SETTINGS_DANGEROUS_CONTROL_REGEX.containsMatchIn(t)
        }
    }

    fun isDestructiveOrOutwardActionNode(node: UiTreeNode?): Boolean {
        if (node == null) return false
        val combined = listOf(node.text, node.contentDescription, node.hintText, node.viewIdResourceName)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        if (combined.isBlank()) return false
        return DESTRUCTIVE_OR_OUTWARD_ACTION_REGEX.containsMatchIn(combined)
    }

    fun isSensitiveUserPackage(
        packageName: String?,
        userSensitivePackages: Set<String>,
    ): Boolean {
        val pkg = packageName?.trim()?.lowercase(Locale.US).orEmpty()
        if (pkg.isEmpty() || userSensitivePackages.isEmpty()) return false
        return userSensitivePackages.any { entry ->
            val cleaned = entry.trim().lowercase(Locale.US)
            cleaned.isNotEmpty() && (pkg == cleaned || pkg.startsWith("$cleaned."))
        }
    }

    fun normalizePackageInput(raw: String): String? {
        val cleaned = raw.trim().lowercase(Locale.US)
        if (cleaned.length < 3 || cleaned.length > 160) return null
        if (!cleaned.contains('.')) return null
        val valid = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$").matches(cleaned)
        return if (valid) cleaned else null
    }

    /**
     * Evaluates whether an automation tool invocation MUST block behind a real confirmation dialog.
     *
     * Rules:
     * 1. First action in a session OR idle gap >= 10 minutes -> ALWAYS prompt (even for low-risk tools).
     * 2. Target package (foreground or launch target) is on user's sensitive list -> ALWAYS prompt.
     * 3. Unknown/null foreground package on interactive actions -> ALWAYS prompt (conservative fallback).
     * 4. System permission controller / package installer / destructive Settings -> ALWAYS prompt.
     * 5. `automation_tap` / `automation_type_text`:
     *    - Password / PIN / OTP target -> ALWAYS prompt (and mask preview).
     *    - Destructive / financial / send / pay control -> ALWAYS prompt.
     *    - Unresolved coordinate tap or missing node in tree -> ALWAYS prompt (conservative fallback).
     */
    fun evaluateConfirmationRequirement(
        toolName: String,
        foregroundPackage: String?,
        explicitTargetPackage: String? = null,
        targetNode: UiTreeNode? = null,
        currentTree: UiTreeSnapshot? = null,
        userSensitivePackages: Set<String> = emptySet(),
        hasApprovedSession: Boolean,
        lastActionAtMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        usedRawCoordinatesWithoutNode: Boolean = false,
    ): PolicyEvaluationResult {
        val reasons = mutableListOf<AutomationRiskReason>()
        var isSensitiveText = false

        val isReadOnlyStatus = toolName == AutomationMcpCatalog.TOOL_GET_STATUS
        val isInteractiveInput = toolName == AutomationMcpCatalog.TOOL_TAP ||
            toolName == AutomationMcpCatalog.TOOL_TYPE_TEXT
        val isMutatingAction = isInteractiveInput ||
            toolName == AutomationMcpCatalog.TOOL_SCROLL ||
            toolName == AutomationMcpCatalog.TOOL_SWIPE ||
            toolName == AutomationMcpCatalog.TOOL_LAUNCH_APP ||
            toolName == AutomationMcpCatalog.TOOL_PRESS_KEY ||
            toolName == AutomationMcpCatalog.TOOL_ADB_SHELL

        // 1. Session-first & 10-minute idle gate (applies to every automation action except passive status check)
        if (!isReadOnlyStatus) {
            if (!hasApprovedSession) {
                reasons.add(AutomationRiskReason.NEW_SESSION)
            } else if (lastActionAtMs > 0L && (nowMs - lastActionAtMs) >= SESSION_IDLE_RECONFIRM_MS) {
                reasons.add(AutomationRiskReason.IDLE_TIMEOUT)
            }
        }

        // 2. User-editable sensitive/banking/payment package list
        val effectivePackages = listOfNotNull(
            foregroundPackage?.trim()?.takeIf { it.isNotEmpty() },
            explicitTargetPackage?.trim()?.takeIf { it.isNotEmpty() },
            targetNode?.packageName?.trim()?.takeIf { it.isNotEmpty() },
        )
        if (effectivePackages.any { isSensitiveUserPackage(it, userSensitivePackages) }) {
            reasons.add(AutomationRiskReason.SENSITIVE_PACKAGE)
            isSensitiveText = true
        }

        // 3. Unknown foreground package conservative fallback (for mutating actions)
        if (isMutatingAction && toolName != AutomationMcpCatalog.TOOL_LAUNCH_APP && foregroundPackage.isNullOrBlank()) {
            reasons.add(AutomationRiskReason.UNKNOWN_FOREGROUND_PACKAGE)
        }

        // 4. System permission dialogs, package installer, and destructive Settings screens
        val allNodes = currentTree?.nodes.orEmpty()
        if (effectivePackages.any { isSystemPermissionOrInstallerPackage(it) } && isMutatingAction) {
            reasons.add(AutomationRiskReason.PERMISSION_OR_SYSTEM_DIALOG)
        } else if (isMutatingAction && isDestructiveSettingsScreenOrNode(foregroundPackage, targetNode, allNodes)) {
            reasons.add(AutomationRiskReason.DESTRUCTIVE_OR_FINANCIAL_ACTION)
        }

        // 5. Shell commands always require an explicit confirmation, on top of every other gate.
        if (toolName == AutomationMcpCatalog.TOOL_ADB_SHELL) {
            reasons.add(AutomationRiskReason.SHELL_COMMAND)
        }

        // 5. Tap / Type specific high-risk & conservative fallback checks
        if (isInteractiveInput) {
            if (targetNode != null) {
                if (isSensitivePasswordOrOtpNode(targetNode, allNodes)) {
                    reasons.add(AutomationRiskReason.PASSWORD_OR_OTP)
                    isSensitiveText = true
                }
                if (isDestructiveOrOutwardActionNode(targetNode)) {
                    reasons.add(AutomationRiskReason.DESTRUCTIVE_OR_FINANCIAL_ACTION)
                }
            } else if (usedRawCoordinatesWithoutNode || currentTree == null || currentTree.nodes.isEmpty()) {
                // Conservative fallback: if we cannot positively inspect the node (e.g. FLAG_SECURE,
                // custom WebView/Canvas PIN pad, or raw x/y with no matched node), require confirmation.
                reasons.add(AutomationRiskReason.UNKNOWN_TARGET_FALLBACK)
                if (toolName == AutomationMcpCatalog.TOOL_TYPE_TEXT) {
                    isSensitiveText = true
                }
            }
        }

        val deduped = reasons.distinct()
        val onlySessionReasons = deduped.isNotEmpty() && deduped.all {
            it == AutomationRiskReason.NEW_SESSION || it == AutomationRiskReason.IDLE_TIMEOUT
        }

        return PolicyEvaluationResult(
            requiresConfirmation = deduped.isNotEmpty(),
            reasons = deduped,
            isSessionPromptOnly = onlySessionReasons,
            isSensitiveText = isSensitiveText,
        )
    }

    /**
     * Redacts typed text for the default Automation Log summary so typed credentials/messages
     * are never shown unless the user explicitly taps "Show" on a specific log entry.
     */
    fun redactTypedTextForLog(rawText: String): String =
        "[REDACTED · ${rawText.length} chars]"
}
