package com.infinitycode.mcp

import android.app.Application
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.ProotRunner
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.service.EnvironmentCoordinator
import java.io.File
import java.io.IOException

/**
 * [McpServerStore] backed by the OpenCode config inside the installed Linux rootfs.
 *
 * The rootfs is resolved the same way the rest of the app resolves it: the selected distro from
 * [InstallPreferencesRepository] and [ProotRunner.rootfsDir]. Blocking repository calls are made
 * on the caller's dispatcher, which the ViewModel sets to IO.
 */
class RootfsMcpServerStore(application: Application) : McpServerStore {

    private val prefsRepo = InstallPreferencesRepository(application)
    private val prootRunner = ProotRunner(application.applicationContext)
    private val openCodeClient = OpenCodeClient()

    private suspend fun configFile(): File = configFile(prefsRepo.getSnapshot())

    private fun configFile(prefs: PersistedInstallState): File {
        val rootfs = prootRunner.rootfsDir(prefs.selectedDistro)
        if (!rootfs.exists()) throw RootfsUnavailableException()
        return OpenCodeConfigPaths.defaultConfig(rootfs)
    }

    override suspend fun list(): Result<List<McpServer>> = attempt {
        val prefs = prefsRepo.getSnapshot()
        val config = configFile(prefs)
        OpenCodeMcpRepository(config).listServers(liveStatuses(prefs)).getOrThrow()
    }

    override suspend fun upsert(draft: McpDraft): Result<Unit> = attempt {
        OpenCodeMcpRepository(configFile()).upsert(draft).getOrThrow()
    }

    override suspend fun setEnabled(name: String, enabled: Boolean): Result<Unit> = attempt {
        OpenCodeMcpRepository(configFile()).setEnabled(name, enabled).getOrThrow()
    }

    override suspend fun remove(name: String): Result<Unit> = attempt {
        OpenCodeMcpRepository(configFile()).remove(name).getOrThrow()
    }

    /**
     * Best-effort live state from OpenCode's `/api/mcp`. When the server is stopped or the
     * endpoint is unavailable the page keeps its "Connects with the next chat" fallback.
     */
    private suspend fun liveStatuses(prefs: PersistedInstallState): Map<String, Pair<String?, String?>> {
        val health = EnvironmentCoordinator.runtimeHealthFlow.value
        if (!health.isServerAlive) return emptyMap()
        return openCodeClient.listMcpStatuses(
            port = health.port,
            password = prefs.serverPassword,
        ).getOrDefault(emptyMap())
    }

    private inline fun <T> attempt(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: Exception) {
            Result.failure(e)
        }

    private class RootfsUnavailableException : IOException("Linux environment is not ready")
}
