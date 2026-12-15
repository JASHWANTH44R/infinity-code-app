package com.infinitycode.automation

import org.json.JSONArray
import org.json.JSONObject

data class RectCoords(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2

    fun containsPoint(x: Int, y: Int): Boolean =
        x in left..right && y in top..bottom

    fun toJson(): JSONObject = JSONObject().apply {
        put("left", left)
        put("top", top)
        put("right", right)
        put("bottom", bottom)
    }
}

/**
 * Snapshot of a single UI element from the Android Accessibility node tree.
 * Short IDs (`e1`, `e2`, ...) are scoped strictly to the latest [UiTreeSnapshot.generationId].
 */
data class UiTreeNode(
    val id: String,
    val text: String = "",
    val contentDescription: String = "",
    val hintText: String = "",
    val className: String = "",
    val viewIdResourceName: String = "",
    val packageName: String = "",
    val bounds: RectCoords = RectCoords(0, 0, 0, 0),
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val isPassword: Boolean = false,
    val inputType: Int = 0,
    val checked: Boolean = false,
    val enabled: Boolean = true,
    val focused: Boolean = false,
) {
    fun displayLabel(): String = when {
        isPassword -> "[PASSWORD FIELD]"
        text.isNotBlank() -> text
        contentDescription.isNotBlank() -> contentDescription
        hintText.isNotBlank() -> hintText
        viewIdResourceName.isNotBlank() -> viewIdResourceName.substringAfterLast('/')
        else -> className.substringAfterLast('.').ifBlank { id }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        // Never leak actual characters typed inside password fields into the UI tree output.
        put("text", if (isPassword && text.isNotEmpty()) "[REDACTED]" else text)
        if (contentDescription.isNotBlank()) put("content_description", contentDescription)
        if (hintText.isNotBlank()) put("hint", hintText)
        if (className.isNotBlank()) put("class_name", className)
        if (viewIdResourceName.isNotBlank()) put("view_id", viewIdResourceName)
        if (packageName.isNotBlank()) put("package_name", packageName)
        put("bounds", bounds.toJson())
        put("clickable", clickable)
        put("editable", editable)
        put("scrollable", scrollable)
        put("is_password", isPassword)
        if (checked) put("checked", true)
        if (!enabled) put("enabled", false)
        if (focused) put("focused", true)
    }
}

data class UiTreeSnapshot(
    val generationId: Long,
    val capturedAtMs: Long,
    val foregroundPackage: String?,
    val nodes: List<UiTreeNode>,
) {
    val nodeById: Map<String, UiTreeNode> = nodes.associateBy { it.id }

    fun findDeepestNodeAt(x: Int, y: Int): UiTreeNode? {
        return nodes
            .filter { it.bounds.containsPoint(x, y) && it.bounds.width > 0 && it.bounds.height > 0 }
            .minByOrNull { it.bounds.width.toLong() * it.bounds.height.toLong() }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("generation_id", generationId)
        put("captured_at_ms", capturedAtMs)
        put("foreground_package", foregroundPackage ?: JSONObject.NULL)
        put("element_count", nodes.size)
        val arr = JSONArray()
        nodes.forEach { arr.put(it.toJson()) }
        put("elements", arr)
    }
}

enum class AutomationRiskReason(val title: String, val detail: String) {
    NEW_SESSION(
        title = "New automation session",
        detail = "First automation request in this session requires explicit permission.",
    ),
    IDLE_TIMEOUT(
        title = "Session idle (>10 min)",
        detail = "More than 10 minutes elapsed since the last automation action.",
    ),
    PASSWORD_OR_OTP(
        title = "Password, PIN, or OTP field",
        detail = "Target appears to be a password, passcode, PIN, or one-time verification code field.",
    ),
    PERMISSION_OR_SYSTEM_DIALOG(
        title = "System permission or installer dialog",
        detail = "Target is an Android permission prompt, package installer, or protected system screen.",
    ),
    SENSITIVE_PACKAGE(
        title = "Sensitive / banking / wallet app",
        detail = "Target package is on your protected sensitive-apps list in Settings > Automation.",
    ),
    DESTRUCTIVE_OR_FINANCIAL_ACTION(
        title = "Destructive or outward payment/send action",
        detail = "Target control may uninstall, clear data, factory reset, send, pay, or transfer.",
    ),
    UNKNOWN_TARGET_FALLBACK(
        title = "Unverified tap/type target (conservative fallback)",
        detail = "Target coordinates or focused field could not be verified as non-sensitive in the current UI tree.",
    ),
    UNKNOWN_FOREGROUND_PACKAGE(
        title = "Unknown foreground app (conservative fallback)",
        detail = "Android did not report the active foreground package name; requiring confirmation to fail closed.",
    ),
    SHELL_COMMAND(
        title = "Shell command",
        detail = "A shell command runs on this phone through the access enabled in Settings > ADB Connect.",
    ),
}

data class ConfirmationRequest(
    val requestId: String,
    val toolName: String,
    val targetPackage: String,
    val reasons: List<AutomationRiskReason>,
    val actionSummary: String,
    val textPreview: String? = null,
    val isSensitiveText: Boolean = false,
    val screenshotCropBase64: String? = null,
    val isSessionPromptOnly: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
)

data class AutomationToolSchema(
    val name: String,
    val description: String,
    val inputSchema: JSONObject,
) {
    fun toMcpToolJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("description", description)
        put("inputSchema", inputSchema)
    }
}

object AutomationMcpCatalog {
    const val BUILTIN_SERVER_ID = "builtin_infinity_automation_mcp"
    const val BUILTIN_SERVER_NAME = "infinity_automation_mcp"
    const val DEFAULT_LOOPBACK_PORT = 4097
    const val ENDPOINT_PATH = "/mcp"
    const val DEFAULT_ENDPOINT_URL = "http://127.0.0.1:$DEFAULT_LOOPBACK_PORT$ENDPOINT_PATH"

    const val TOOL_GET_UI_TREE = "automation_get_ui_tree"
    const val TOOL_SCREENSHOT = "automation_screenshot"
    const val TOOL_TAP = "automation_tap"
    const val TOOL_TYPE_TEXT = "automation_type_text"
    const val TOOL_SCROLL = "automation_scroll"
    const val TOOL_SWIPE = "automation_swipe"
    const val TOOL_LAUNCH_APP = "automation_launch_app"
    const val TOOL_PRESS_KEY = "automation_press_key"
    const val TOOL_WAIT_FOR = "automation_wait_for"
    const val TOOL_GET_STATUS = "automation_get_status"
    const val TOOL_LIST_APPS = "automation_list_apps"
    const val TOOL_GET_DEVICE_INFO = "automation_get_device_info"
    const val TOOL_ADB_SHELL = "automation_adb_shell"

    private fun objSchema(
        properties: Map<String, JSONObject>,
        required: List<String> = emptyList(),
    ): JSONObject = JSONObject().apply {
        put("type", "object")
        val props = JSONObject()
        properties.forEach { (k, v) -> props.put(k, v) }
        put("properties", props)
        if (required.isNotEmpty()) {
            put("required", JSONArray(required))
        }
    }

    private fun prop(type: String, description: String, enumValues: List<String>? = null): JSONObject =
        JSONObject().apply {
            put("type", type)
            put("description", description)
            if (!enumValues.isNullOrEmpty()) {
                put("enum", JSONArray(enumValues))
            }
        }

    val tools: List<AutomationToolSchema> = listOf(
        AutomationToolSchema(
            name = TOOL_GET_UI_TREE,
            description = "Read the active screen's accessibility UI hierarchy and assign fresh short IDs (e1, e2, ...) valid only for this latest tree.",
            inputSchema = objSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_SCREENSHOT,
            description = "Capture a capped-resolution screenshot of the device screen (Android 11 / API 30+).",
            inputSchema = objSchema(
                mapOf(
                    "format" to prop("string", "Image format", listOf("jpeg", "png")),
                    "max_width" to prop("integer", "Max width in pixels (320..1280, default 1080)"),
                    "quality" to prop("integer", "JPEG quality (30..85, default 75)"),
                )
            ),
        ),
        AutomationToolSchema(
            name = TOOL_TAP,
            description = "Tap a UI element by its latest element_id (e.g. e1) or by screen coordinates (x, y).",
            inputSchema = objSchema(
                mapOf(
                    "element_id" to prop("string", "Short ID from the most recent automation_get_ui_tree response"),
                    "x" to prop("integer", "Screen X coordinate in pixels (used if element_id omitted)"),
                    "y" to prop("integer", "Screen Y coordinate in pixels (used if element_id omitted)"),
                )
            ),
        ),
        AutomationToolSchema(
            name = TOOL_TYPE_TEXT,
            description = "Enter text into an editable field identified by element_id, coordinates, or the currently focused field.",
            inputSchema = objSchema(
                properties = mapOf(
                    "text" to prop("string", "Text to type into the target field"),
                    "element_id" to prop("string", "Optional short ID from the most recent automation_get_ui_tree"),
                    "x" to prop("integer", "Optional screen X coordinate to tap/focus before typing"),
                    "y" to prop("integer", "Optional screen Y coordinate to tap/focus before typing"),
                ),
                required = listOf("text"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_SCROLL,
            description = "Scroll a scrollable container or the screen in a direction (up, down, left, right).",
            inputSchema = objSchema(
                properties = mapOf(
                    "direction" to prop("string", "Scroll direction", listOf("up", "down", "left", "right")),
                    "element_id" to prop("string", "Optional short ID of scrollable element from latest tree"),
                    "x" to prop("integer", "Optional anchor X coordinate"),
                    "y" to prop("integer", "Optional anchor Y coordinate"),
                ),
                required = listOf("direction"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_SWIPE,
            description = "Perform a swipe gesture between start and end screen coordinates.",
            inputSchema = objSchema(
                properties = mapOf(
                    "start_x" to prop("integer", "Start X pixel coordinate"),
                    "start_y" to prop("integer", "Start Y pixel coordinate"),
                    "end_x" to prop("integer", "End X pixel coordinate"),
                    "end_y" to prop("integer", "End Y pixel coordinate"),
                    "duration_ms" to prop("integer", "Swipe duration in milliseconds (100..2000, default 300)"),
                ),
                required = listOf("start_x", "start_y", "end_x", "end_y"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_LAUNCH_APP,
            description = "Launch an installed Android app by package name using PackageManager launch intent.",
            inputSchema = objSchema(
                properties = mapOf(
                    "package_name" to prop("string", "Android application package name (e.g. com.android.calculator2)"),
                ),
                required = listOf("package_name"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_PRESS_KEY,
            description = "Perform a standard Android global navigation key action.",
            inputSchema = objSchema(
                properties = mapOf(
                    "key" to prop("string", "Global key action", listOf("back", "home", "recents", "notifications", "quick_settings")),
                ),
                required = listOf("key"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_WAIT_FOR,
            description = "Wait up to timeout_ms (max 15000ms) until a matching text, view_id, or package appears on screen.",
            inputSchema = objSchema(
                properties = mapOf(
                    "text" to prop("string", "Case-insensitive substring to wait for in text/contentDescription"),
                    "view_id" to prop("string", "Substring to match against viewIdResourceName"),
                    "package_name" to prop("string", "Foreground package name to wait for"),
                    "timeout_ms" to prop("integer", "Timeout in ms (500..15000, default 5000)"),
                )
            ),
        ),
        AutomationToolSchema(
            name = TOOL_GET_STATUS,
            description = "Return current automation service status, foreground package, API capabilities, and chat scope.",
            inputSchema = objSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_LIST_APPS,
            description = "List installed apps that can be opened, as label and package name (read-only; no phone control needed).",
            inputSchema = objSchema(
                properties = mapOf(
                    "filter" to prop("string", "Optional case-insensitive substring to match the label or package name."),
                ),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_GET_DEVICE_INFO,
            description = "Read-only device information: Android version, model, screen size, battery, network and locale.",
            inputSchema = objSchema(emptyMap()),
        ),
        AutomationToolSchema(
            name = TOOL_ADB_SHELL,
            description = "Run a shell command on this phone through the access enabled in Settings > ADB Connect " +
                "(currently root). Powerful: every call always shows a confirmation dialog first.",
            inputSchema = objSchema(
                properties = mapOf(
                    "command" to prop("string", "Shell command to run, for example `pm list packages -3`."),
                    "timeout_seconds" to prop("integer", "Give up after this long (1..300, default 30)."),
                ),
                required = listOf("command"),
            ),
        ),
    )
}
