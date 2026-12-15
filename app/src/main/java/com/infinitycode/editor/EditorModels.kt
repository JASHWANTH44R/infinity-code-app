package com.infinitycode.editor

import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import io.github.rosemoe.sora.widget.schemes.SchemeDarcula
import io.github.rosemoe.sora.widget.schemes.SchemeEclipse
import io.github.rosemoe.sora.widget.schemes.SchemeGitHub
import io.github.rosemoe.sora.widget.schemes.SchemeVS2019

enum class EditorFontFamily(val id: String, val label: String) {
    JETBRAINS_MONO("jetbrains_mono", "JetBrains Mono"),
    SYSTEM_MONOSPACE("system_mono", "System Mono"),
    SANS_SERIF("sans_serif", "Sans Serif");

    companion object {
        fun fromId(id: String?): EditorFontFamily =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: JETBRAINS_MONO
    }
}

enum class EditorThemePreset(
    val id: String,
    val label: String,
    val isDark: Boolean,
) {
    DARCULA(id = "darcula", label = "Darcula (Dark)", isDark = true),
    VS_2019(id = "vs2019", label = "VS2019 (Dark)", isDark = true),
    GITHUB_LIGHT(id = "github", label = "GitHub (Light)", isDark = false),
    ECLIPSE(id = "eclipse", label = "Eclipse (Light)", isDark = false);

    fun createColorScheme(): EditorColorScheme = when (this) {
        DARCULA -> SchemeDarcula()
        VS_2019 -> SchemeVS2019()
        GITHUB_LIGHT -> SchemeGitHub()
        ECLIPSE -> SchemeEclipse()
    }

    companion object {
        fun fromId(id: String?): EditorThemePreset =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: DARCULA
    }
}

enum class ProblemSeverity {
    ERROR,
    WARNING,
    INFO,
}

data class EditorProblem(
    val relativePath: String,
    val line: Int,
    val column: Int,
    val severity: ProblemSeverity,
    val message: String,
    val source: String = "Local check",
)
