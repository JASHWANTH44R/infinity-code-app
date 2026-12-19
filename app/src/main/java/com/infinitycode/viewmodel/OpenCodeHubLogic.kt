package com.infinitycode.viewmodel

/**
 * Plain-Kotlin model for the OpenCode hub. No Android imports, so it is testable on plain JVM.
 */

/** Which summary value a hub row shows; the Compose layer maps it to string/plural resources. */
sealed interface HubValue {
    /** Still loading: the row shows nothing for the value. */
    data object Loading : HubValue

    /** A version string like "v2.4.5", or the "not installed" text when [installed] is false. */
    data class CliVersion(val version: String, val installed: Boolean) : HubValue

    /** The current chat permission mode (same value the chat chip shows). */
    data class Mode(val mode: ChatPermissionPolicy) : HubValue

    /** A count with a resource key; Compose picks the plural/format. */
    data class Count(val key: CountKey, val value: Int) : HubValue

    /** The row's page does not exist yet. */
    data object ComingSoon : HubValue
}

enum class CountKey { PROVIDERS, MCP_SERVERS, SKILLS, MODELS, PLUGINS }

enum class HubRow { CLI, PERMISSIONS, MODELS, PLUGINS, PROVIDERS, MCP, SKILLS }

data class HubRowState(
    val row: HubRow,
    val value: HubValue,
    /** False for rows that must not be tapped (coming-soon pages). */
    val enabled: Boolean,
)

/** Everything the hub needs; null counts mean "still loading". */
data class OpenCodeHubInputs(
    val linuxInstalled: Boolean = false,
    val cliInstalled: Boolean = false,
    val cliVersion: String = "",
    val permissionMode: ChatPermissionPolicy = ChatPermissionPolicy.APPROVE_FOR_ME,
    val modelCount: Int? = null,
    val pluginCount: Int? = null,
    val providerCount: Int? = null,
    val mcpServerCount: Int? = null,
    val skillsCount: Int? = null,
)

object OpenCodeHubLogic {

    fun rows(inputs: OpenCodeHubInputs): List<HubRowState> = listOf(
        HubRowState(
            row = HubRow.CLI,
            value = if (inputs.cliInstalled && inputs.cliVersion.isNotBlank()) {
                HubValue.CliVersion(inputs.cliVersion, installed = true)
            } else {
                HubValue.CliVersion(inputs.cliVersion, installed = false)
            },
            enabled = true,
        ),
        HubRowState(HubRow.PERMISSIONS, HubValue.Mode(inputs.permissionMode), enabled = true),
        hubCountRow(HubRow.MODELS, CountKey.MODELS, inputs.modelCount, enabled = true),
        hubCountRow(HubRow.PLUGINS, CountKey.PLUGINS, inputs.pluginCount, enabled = true),
        hubCountRow(HubRow.PROVIDERS, CountKey.PROVIDERS, inputs.providerCount, enabled = true),
        hubCountRow(HubRow.MCP, CountKey.MCP_SERVERS, inputs.mcpServerCount, enabled = true),
        // Skills has no page yet; when a count exists the row is live, otherwise it says coming soon.
        if (inputs.skillsCount == null) {
            HubRowState(HubRow.SKILLS, HubValue.ComingSoon, enabled = false)
        } else {
            HubRowState(HubRow.SKILLS, HubValue.Count(CountKey.SKILLS, inputs.skillsCount), enabled = true)
        },
    )

    private fun hubCountRow(
        row: HubRow,
        key: CountKey,
        count: Int?,
        enabled: Boolean,
    ): HubRowState = HubRowState(
        row = row,
        value = if (count == null) HubValue.Loading else HubValue.Count(key, count),
        enabled = enabled,
    )
}