package com.infinitycode.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.ProjectRepository
import com.infinitycode.data.ProjectSortOrder
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.ProjectEntity
import com.infinitycode.data.db.ProjectTemplate
import com.infinitycode.engine.ProotRunner
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProjectsUiState(
    val projects: List<ProjectEntity> = emptyList(),
    val activeProject: ProjectEntity? = null,
    val searchQuery: String = "",
    val sortOrder: ProjectSortOrder = ProjectSortOrder.LAST_OPENED,
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)

class ProjectsViewModel(application: Application) : AndroidViewModel(application) {

    private val db = InfinityDatabase.getInstance(application)
    private val prefsRepo = InstallPreferencesRepository(application)
    private val prootRunner = ProotRunner(application)

    private var currentDistro = com.infinitycode.model.LinuxDistro.UBUNTU_24_04

    private val projectRepo = ProjectRepository(
        projectDao = db.projectDao(),
        workspaceBaseDirProvider = {
            File(prootRunner.rootfsDir(currentDistro), "root/workspace").apply { mkdirs() }
        },
        rootfsDirProvider = { prootRunner.rootfsDir(currentDistro) },
    )

    private val _searchQuery = MutableStateFlow("")
    private val _sortOrder = MutableStateFlow(ProjectSortOrder.LAST_OPENED)
    private val _busyAndAlerts = MutableStateFlow(Triple(false, null as String?, null as String?))

    val uiState: StateFlow<ProjectsUiState> = combine(
        projectRepo.projectsFlow,
        prefsRepo.stateFlow,
        _searchQuery,
        _sortOrder,
        _busyAndAlerts,
    ) { allProjects, prefs, query, sort, (busy, status, error) ->
        currentDistro = prefs.selectedDistro
        val trimmed = query.trim()
        val filtered = if (trimmed.isEmpty()) {
            allProjects
        } else {
            allProjects.filter { p ->
                p.name.contains(trimmed, ignoreCase = true) ||
                    p.linuxGuestPath.contains(trimmed, ignoreCase = true) ||
                    p.languageHint.contains(trimmed, ignoreCase = true)
            }
        }
        val sorted = when (sort) {
            ProjectSortOrder.LAST_OPENED -> filtered.sortedByDescending { it.lastOpenedAtMs }
            ProjectSortOrder.NAME_ASC -> filtered.sortedBy { it.name.lowercase() }
            ProjectSortOrder.NEWEST -> filtered.sortedByDescending { it.createdAtMs }
        }
        val active = allProjects.firstOrNull { it.id == prefs.activeProjectId }
            ?: allProjects.firstOrNull()
        ProjectsUiState(
            projects = sorted,
            activeProject = active,
            searchQuery = query,
            sortOrder = sort,
            isBusy = busy,
            statusMessage = status,
            errorMessage = error,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = ProjectsUiState(),
    )

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun setSortOrder(order: ProjectSortOrder) {
        _sortOrder.value = order
    }

    fun clearBanner() {
        _busyAndAlerts.update { Triple(it.first, null, null) }
    }

    fun createProject(name: String, template: ProjectTemplate, onCreated: (ProjectEntity) -> Unit = {}) {
        viewModelScope.launch {
            _busyAndAlerts.value = Triple(true, null, null)
            try {
                val created = projectRepo.createProject(name, template)
                prefsRepo.setActiveProjectId(created.id)
                _busyAndAlerts.value = Triple(false, "Created \"${created.name}\" at ${created.linuxGuestPath}", null)
                onCreated(created)
            } catch (t: Throwable) {
                _busyAndAlerts.value = Triple(false, null, t.message ?: "Could not create project.")
            }
        }
    }

    fun importFromSaf(uri: Uri, onImported: (ProjectEntity) -> Unit = {}) {
        val ctx = getApplication<Application>()
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        viewModelScope.launch {
            _busyAndAlerts.value = Triple(true, "Importing folder into Linux workspace…", null)
            try {
                val (project, summary) = projectRepo.importProjectFromSaf(ctx, uri)
                prefsRepo.setActiveProjectId(project.id)
                _busyAndAlerts.value = Triple(
                    false,
                    "Imported \"${project.name}\" (${summary.filesCopied} files) into ${project.linuxGuestPath}",
                    null,
                )
                onImported(project)
            } catch (t: Throwable) {
                _busyAndAlerts.value = Triple(false, null, t.message ?: "Import failed.")
            }
        }
    }

    fun openProject(project: ProjectEntity) {
        viewModelScope.launch {
            projectRepo.markOpened(project.id)
            prefsRepo.setActiveProjectId(project.id)
            _busyAndAlerts.value = Triple(false, "Active workspace: ${project.name} (${project.linuxGuestPath})", null)
        }
    }

    fun renameProject(projectId: String, newName: String) {
        viewModelScope.launch {
            _busyAndAlerts.value = Triple(true, null, null)
            try {
                val renamed = projectRepo.renameProject(projectId, newName)
                _busyAndAlerts.value = Triple(false, "Renamed project to \"${renamed.name}\"", null)
            } catch (t: Throwable) {
                _busyAndAlerts.value = Triple(false, null, t.message ?: "Rename failed.")
            }
        }
    }

    fun duplicateProject(projectId: String) {
        viewModelScope.launch {
            _busyAndAlerts.value = Triple(true, "Duplicating project…", null)
            try {
                val copy = projectRepo.duplicateProject(projectId)
                _busyAndAlerts.value = Triple(false, "Duplicated as \"${copy.name}\"", null)
            } catch (t: Throwable) {
                _busyAndAlerts.value = Triple(false, null, t.message ?: "Duplicate failed.")
            }
        }
    }

    fun exportProjectToSaf(projectId: String, destinationTreeUri: Uri) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            _busyAndAlerts.value = Triple(true, "Exporting project to Android folder…", null)
            try {
                val summary = projectRepo.exportProjectToSaf(ctx, projectId, destinationTreeUri)
                _busyAndAlerts.value = Triple(
                    false,
                    "Exported ${summary.filesCopied} files (${summary.bytesCopied / 1024} KB).",
                    null,
                )
            } catch (t: Throwable) {
                _busyAndAlerts.value = Triple(false, null, t.message ?: "Export failed.")
            }
        }
    }

    fun deleteProject(projectId: String) {
        viewModelScope.launch {
            _busyAndAlerts.value = Triple(true, null, null)
            try {
                projectRepo.deleteProject(projectId)
                val remaining = projectRepo.getAll()
                val nextActive = remaining.firstOrNull()?.id.orEmpty()
                prefsRepo.setActiveProjectId(nextActive)
                _busyAndAlerts.value = Triple(false, "Project deleted.", null)
            } catch (t: Throwable) {
                _busyAndAlerts.value = Triple(false, null, t.message ?: "Delete failed.")
            }
        }
    }
}
