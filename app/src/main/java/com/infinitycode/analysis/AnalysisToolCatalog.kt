package com.infinitycode.analysis

import com.infinitycode.automation.AutomationToolSchema
import org.json.JSONArray
import org.json.JSONObject

/**
 * Static APK/binary analysis tools exposed to the connected agent over the local loopback MCP
 * server, exactly like the `automation_*` tools.
 *
 * These are **read-only static analysis** tools (the same class as JADX / apktool used by
 * developers and security researchers on apps they own or are authorized to analyze):
 * - They never execute, install, launch, modify, or repackage the analyzed file.
 * - They only read a file that already exists inside the Linux workspace, validated by
 *   [com.infinitycode.engine.WorkspacePathGuard].
 * - A one-time acknowledgement is required before first use.
 */
object AnalysisToolCatalog {
    const val TOOL_DECOMPILE_JAVA = "analysis_decompile_java"
    const val TOOL_READ_MANIFEST = "analysis_read_manifest"
    const val TOOL_INSPECT_NATIVE_LIB = "analysis_inspect_native_lib"

    /** Guest (Linux) directory where the analysis tools and their outputs live. */
    const val TOOLS_GUEST_DIR = "/opt/infinity-analysis"

    /** Guest workspace root; the only place analysis inputs may be read from. */
    const val WORKSPACE_GUEST_ROOT = "/root/workspace"

    /** Guest directory for analysis outputs (inside the workspace). */
    const val OUTPUT_GUEST_DIR = "$WORKSPACE_GUEST_ROOT/.infinity-analysis"

    const val ACK_NOTICE =
        "Only analyze apps and files you own or are authorized to analyze."

    private fun objSchema(
        properties: Map<String, JSONObject>,
        required: List<String> = emptyList(),
    ): JSONObject = JSONObject().apply {
        put("type", "object")
        val props = JSONObject()
        properties.forEach { (k, v) -> props.put(k, v) }
        put("properties", props)
        if (required.isNotEmpty()) put("required", JSONArray(required))
    }

    private fun prop(type: String, description: String): JSONObject =
        JSONObject().put("type", type).put("description", description)

    val tools: List<AutomationToolSchema> = listOf(
        AutomationToolSchema(
            name = TOOL_DECOMPILE_JAVA,
            description = "STATIC analysis: decompile an APK's Java/Kotlin classes with JADX into " +
                "readable sources. Reads a file already inside the Linux workspace; never runs the APK. " +
                "Returns the output directory path under /root/workspace/.infinity-analysis/.",
            inputSchema = objSchema(
                properties = mapOf(
                    "path" to prop("string", "APK path relative to the Linux workspace (e.g. samples/app.apk)."),
                    "deobfuscate" to prop("boolean", "Optional: enable JADX deobfuscation (default false)."),
                ),
                required = listOf("path"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_READ_MANIFEST,
            description = "STATIC analysis: decode an APK's AndroidManifest.xml and resources with " +
                "apktool, and return the declared permissions, components (activities/services/" +
                "receivers/providers), package info and a list of string resources. Reads a workspace file only.",
            inputSchema = objSchema(
                properties = mapOf(
                    "path" to prop("string", "APK path relative to the Linux workspace."),
                ),
                required = listOf("path"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_INSPECT_NATIVE_LIB,
            description = "STATIC analysis: report basic information about a native .so library " +
                "(architecture, file type, section sizes and exported/dynamic symbols) using objdump/readelf.",
            inputSchema = objSchema(
                properties = mapOf(
                    "path" to prop("string", "Native library path relative to the Linux workspace (e.g. libs/arm64-v8a/libfoo.so)."),
                ),
                required = listOf("path"),
            ),
        ),
    )
}
