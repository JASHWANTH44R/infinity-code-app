package com.infinitycode.model

/** Live summary for the Settings hub rows so each area reports real state instead of a static line. */
data class SettingsHubStatus(
    val installedPluginCount: Int = 0,
    val automationAccessibilityEnabled: Boolean = false,
    val automationServiceConnected: Boolean = false,
    val automationProtectedPackageCount: Int = 0,
)