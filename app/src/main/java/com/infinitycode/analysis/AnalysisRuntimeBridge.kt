package com.infinitycode.analysis

/**
 * Names of the static analysis tools (kept separate so the automation executor can branch on them
 * without depending on the whole analysis module).
 */
object AnalysisToolNames {
    val ALL: Set<String> = setOf(
        AnalysisToolCatalog.TOOL_DECOMPILE_JAVA,
        AnalysisToolCatalog.TOOL_READ_MANIFEST,
        AnalysisToolCatalog.TOOL_INSPECT_NATIVE_LIB,
    )
}

/**
 * Holds the process-wide [AnalysisToolManager] instance, created by the foreground service so the
 * analysis tools are only usable while the service (and Linux environment) is alive.
 */
object AnalysisRuntimeBridge {
    @Volatile
    var manager: AnalysisToolManager? = null
}
