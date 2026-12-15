package com.infinitycode.model

/** Live summary for the Settings hub rows so each area reports real state instead of a static line. */
data class SettingsHubStatus(
    val installedPluginCount: Int = 0,
)