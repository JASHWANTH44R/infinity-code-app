package com.infinitycode.mcp.local

import android.content.Context

/** Builds the tool sets served by [LocalMcpHttpServer], one path per preset. */
object LocalMcpToolsets {
    fun create(context: Context): List<LocalMcpToolset> = listOf(
        BrowserToolset(),
        TerminalToolset(context),
        NotesToolset(context),
        ThemeToolset(context),
        LanguageToolset(context),
        PluginToolset(context),
        ReaToolset(),
    )
}