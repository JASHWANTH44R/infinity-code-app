package com.infinitycode.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.storage.FirebaseStorage
import com.infinitycode.auth.AuthManager
import com.infinitycode.auth.AuthUiState
import com.infinitycode.auth.awaitTask
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.ProjectEntity
import com.infinitycode.engine.InstallStateMachine
import com.infinitycode.model.AppThemeMode
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Automatic (mandatory, no toggle) cloud sync for the signed-in Google user:
 *  - settings sync on change, last-write-wins, with a visible last-synced timestamp;
 *  - project files (workspace contents) sync on editor save, on sign-in, when back
 *    online, and on manual "Sync now" — per-project status is exposed to the UI;
 *  - a file changed on both sides since the last sync is NEVER silently overwritten:
 *    it surfaces as a [SyncConflict] for the user to resolve;
 *  - offline work queues locally and flushes when connectivity returns.
 * Never synced: API keys, Linux rootfs, OpenCode install, chat history.
 */
object SyncManager {

    data class UiState(
        val email: String? = null,
        val lastSyncedAtMs: Long = 0L,
        val pendingCount: Int = 0,
        val projectStatuses: Map<String, ProjectSyncStatus> = emptyMap(),
        val conflicts: List<SyncConflict> = emptyList(),
    )

    private const val SEPARATOR = "\u0001"
    private const val MAX_FILES_PER_PROJECT = 2000
    private const val MAX_FILE_BYTES = 20L * 1024 * 1024
    private val SKIPPED_DIRS = setOf(".git", "node_modules", "build", ".gradle", "__pycache__", ".idea")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private var initialized = false
    private lateinit var appContext: Context
    private lateinit var prefsRepo: InstallPreferencesRepository
    private lateinit var db: InfinityDatabase

    @Volatile private var signedInUid: String? = null
    @Volatile private var lastPushedSettings: SyncableSettings? = null
    @Volatile private var settingsDirty = false
    private var settingsPushJob: Job? = null
    private var sessionJob: Job? = null
    private val fileSyncMutex = Mutex()
    private val conflictBytes = ConcurrentHashMap<String, ByteArray>()

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        prefsRepo = InstallPreferencesRepository(appContext)
        db = InfinityDatabase.getInstance(appContext)

        scope.launch {
            prefsRepo.lastAnySyncedAtMs().let { last ->
                if (last > 0) _uiState.update { it.copy(lastSyncedAtMs = last) }
            }
            refreshPendingCount()
        }

        scope.launch {
            AuthManager.state.collect { authState ->
                when (authState) {
                    is AuthUiState.SignedIn -> {
                        val becameUser = signedInUid != authState.uid
                        signedInUid = authState.uid
                        _uiState.update { it.copy(email = authState.email) }
                        if (becameUser) {
                            sessionJob?.cancel()
                            sessionJob = scope.launch { runSignInSync(authState.uid) }
                        }
                    }
                    is AuthUiState.SignedOut -> {
                        signedInUid = null
                        sessionJob?.cancel()
                        _uiState.update { UiState() }
                    }
                    else -> Unit
                }
            }
        }

        scope.launch {
            prefsRepo.stateFlow.collect { state ->
                if (!state.isLoaded) return@collect
                scheduleSettingsPush(SyncableSettings.from(state))
            }
        }

        registerNetworkCallback()
    }

    // -------------------------------------------------------------------------
    // Public triggers (UI / editor)
    // -------------------------------------------------------------------------

    /** Editor save hook: queue this project file for upload. */
    fun enqueueUpload(projectId: String, relativePath: String) {
        scope.launch {
            prefsRepo.addPendingSyncUpload(entryKey(projectId, relativePath))
            refreshPendingCount()
            val uid = signedInUid ?: return@launch
            setProjectStatus(projectId, ProjectSyncStatus.SYNCING)
            runCatching { processPendingEntry(uid, entryKey(projectId, relativePath)) }
                .onFailure { setProjectStatus(projectId, ProjectSyncStatus.ERROR) }
        }
    }

    /** Manual "Sync now": settings LWW resolution + one project (or all when null). */
    fun syncNow(projectId: String? = null) {
        scope.launch {
            val uid = signedInUid ?: return@launch
            runCatching { pullSettings(uid) }
            if (projectId == null) {
                runCatching { syncAllProjects(uid) }
            } else {
                val project = db.projectDao().getById(projectId) ?: return@launch
                runCatching { syncProject(uid, project) }
            }
        }
    }

    fun resolveConflict(conflict: SyncConflict, keepMine: Boolean) {
        scope.launch {
            val uid = signedInUid ?: return@launch
            val key = entryKey(conflict.projectId, conflict.relativePath)
            val project = db.projectDao().getById(conflict.projectId)
            runCatching {
                fileSyncMutex.withLock {
                    if (keepMine) {
                        val file = project?.let { resolveInside(it, conflict.relativePath) }
                            ?: error("Local file missing for conflicted path")
                        val hash = SyncPaths.sha256Hex(file.readBytes())
                        uploadLocal(uid, conflict.projectId, conflict.relativePath, file, hash)
                    } else {
                        val bytes = conflictBytes.remove(key)
                            ?: downloadBytes(uid, conflict.projectId, conflict.relativePath)
                        val meta = fetchFileMeta(uid, conflict.projectId, conflict.relativePath)
                        val target = project?.let { resolveInside(it, conflict.relativePath) }
                            ?: error("Local project missing for conflicted path")
                        writeAtomically(target, bytes)
                        if (meta != null) {
                            prefsRepo.setSyncBaseline(key, meta.sha256)
                        }
                        prefsRepo.removePendingSyncUpload(key)
                    }
                }
            }.onFailure {
                setProjectStatus(conflict.projectId, ProjectSyncStatus.ERROR)
                return@launch
            }
            conflictBytes.remove(key)
            _uiState.update { state ->
                state.copy(
                    conflicts = state.conflicts.filterNot {
                        it.projectId == conflict.projectId && it.relativePath == conflict.relativePath
                    },
                )
            }
            val stillConflicted = _uiState.value.conflicts.any { it.projectId == conflict.projectId }
            setProjectStatus(
                conflict.projectId,
                if (stillConflicted) ProjectSyncStatus.NOT_SYNCED else ProjectSyncStatus.SYNCED,
            )
            refreshPendingCount()
            touchLastSynced()
        }
    }

    /** Removes everything under users/{uid} in Firestore + Storage. Caller signs out after. */
    suspend fun deleteAllUserData() {
        val uid = signedInUid ?: AuthManager.currentUid() ?: return
        val firestore = FirebaseFirestore.getInstance()
        // Settings document.
        runCatching { firestore.document(SyncPaths.settingsDocument(uid)).delete().awaitTask() }
        // Project metadata + per-file metadata documents.
        val projectDocs = runCatching {
            firestore.collection(SyncPaths.projectsCollection(uid)).get().awaitTask().documents
        }.getOrDefault(emptyList())
        for (doc in projectDocs) {
            val metas = runCatching { doc.reference.collection("fileMeta").get().awaitTask().documents }
                .getOrDefault(emptyList())
            for (meta in metas) {
                runCatching { meta.reference.delete().awaitTask() }
            }
            runCatching { doc.reference.delete().awaitTask() }
        }
        // Project files in Cloud Storage (recursive).
        deleteStoragePrefix(FirebaseStorage.getInstance().reference.child(SyncPaths.storageUserPrefix(uid)))
        prefsRepo.clearSyncState()
        conflictBytes.clear()
        _uiState.update { UiState(email = it.email) }
    }

    // -------------------------------------------------------------------------
    // Sign-in session sync
    // -------------------------------------------------------------------------

    private suspend fun runSignInSync(uid: String) {
        runCatching { pullSettings(uid) }
        runCatching { pullProjectMetadata(uid) }
        runCatching { flushPendingUploads(uid) }
        runCatching { syncAllProjects(uid) }
    }

    private suspend fun syncAllProjects(uid: String) {
        val projects = db.projectDao().getAll()
        for (project in projects) {
            runCatching { syncProject(uid, project) }
        }
    }

    // -------------------------------------------------------------------------
    // Settings sync (last-write-wins)
    // -------------------------------------------------------------------------

    private fun scheduleSettingsPush(snapshot: SyncableSettings) {
        if (snapshot == lastPushedSettings) {
            settingsPushJob?.cancel()
            settingsDirty = false
            return
        }
        settingsDirty = true
        settingsPushJob?.cancel()
        settingsPushJob = scope.launch {
            delay(SETTINGS_DEBOUNCE_MS)
            val uid = signedInUid ?: return@launch
            runCatching { pushSettings(uid, snapshot) }
        }
    }

    private suspend fun pushSettings(uid: String, snapshot: SyncableSettings) {
        val doc = FirebaseFirestore.getInstance().document(SyncPaths.settingsDocument(uid))
        val data = snapshot.toMap().toMutableMap()
        data["updatedAt"] = FieldValue.serverTimestamp()
        doc.set(data).awaitTask()
        val syncedAt = readServerUpdatedAtMs(doc.get().awaitTask().data)
            ?: System.currentTimeMillis()
        prefsRepo.setLastSettingsSyncedAtMs(syncedAt)
        lastPushedSettings = snapshot
        settingsDirty = false
        touchLastSynced(syncedAt)
    }

    private suspend fun pullSettings(uid: String) {
        val doc = FirebaseFirestore.getInstance().document(SyncPaths.settingsDocument(uid))
        val snapshot = doc.get().awaitTask()
        val data = snapshot.data
        if (!snapshot.exists() || data == null) {
            val local = SyncableSettings.from(prefsRepo.getSnapshot())
            pushSettings(uid, local)
            return
        }
        val remoteUpdatedAt = readServerUpdatedAtMs(data) ?: 0L
        val lastSynced = prefsRepo.lastSettingsSyncedAtMs()
        val remote = SyncableSettings.fromMap(data)
        if (remote != null && remoteUpdatedAt > lastSynced) {
            lastPushedSettings = remote
            applySettings(remote)
            prefsRepo.setLastSettingsSyncedAtMs(remoteUpdatedAt)
            settingsDirty = false
            touchLastSynced(remoteUpdatedAt)
        } else if (settingsDirty || lastPushedSettings == null) {
            pushSettings(uid, SyncableSettings.from(prefsRepo.getSnapshot()))
        }
    }

    private suspend fun applySettings(settings: SyncableSettings) {
        runCatching {
            prefsRepo.setThemeMode(
                runCatching { AppThemeMode.valueOf(settings.themeMode) }
                    .getOrDefault(AppThemeMode.SYSTEM),
            )
        }
        runCatching { prefsRepo.setEditorFontSizeSp(settings.editorFontSizeSp) }
        runCatching { prefsRepo.setTerminalFontSizeSp(settings.terminalFontSizeSp) }
        runCatching { prefsRepo.setHapticsEnabled(settings.hapticsEnabled) }
        runCatching { prefsRepo.setNotificationsEnabled(settings.notificationsEnabled) }
        runCatching { prefsRepo.setAnnouncementBannersEnabled(settings.announcementBannersEnabled) }
        runCatching { prefsRepo.setPushAnnouncementsEnabled(settings.pushAnnouncementsEnabled) }
        runCatching { prefsRepo.setResponseTimeoutSec(settings.responseTimeoutSec) }
        runCatching { prefsRepo.setModelPickerProviderId(settings.modelPickerProviderId) }
        runCatching {
            prefsRepo.setDefaultCatalogModel(
                providerId = settings.defaultCatalogProviderId,
                modelId = settings.defaultCatalogModelId,
            )
        }
    }

    private fun readServerUpdatedAtMs(data: Map<String, Any?>?): Long? {
        val ts = data?.get("updatedAt") as? Timestamp ?: return null
        return ts.toDate().time
    }

    // -------------------------------------------------------------------------
    // Project metadata + file sync
    // -------------------------------------------------------------------------

    private data class RemoteFileMeta(
        val relativePath: String,
        val sha256: String,
        val updatedAtMs: Long,
        val sizeBytes: Long,
    )

    private suspend fun pullProjectMetadata(uid: String) {
        val docs = FirebaseFirestore.getInstance()
            .collection(SyncPaths.projectsCollection(uid))
            .get().awaitTask().documents
        for (doc in docs) {
            val data = doc.data ?: continue
            val name = (data["name"] as? String).orEmpty()
            if (name.isBlank()) continue
            if (db.projectDao().getById(doc.id) != null) continue
            val slug = (data["slug"] as? String)?.takeIf { it.isNotBlank() } ?: doc.id
            var uniqueSlug = slug
            var suffix = 2
            while (db.projectDao().getBySlug(uniqueSlug) != null) {
                uniqueSlug = "$slug-$suffix"
                suffix++
            }
            val workspaceBase = resolveWorkspaceBase()
            val hostRoot = File(workspaceBase, uniqueSlug).apply { mkdirs() }
            val createdAt = ((data["createdAtMs"] as? Number)?.toLong()) ?: System.currentTimeMillis()
            db.projectDao().upsert(
                ProjectEntity(
                    id = doc.id,
                    name = name,
                    slug = uniqueSlug,
                    hostRootPath = hostRoot.absolutePath,
                    linuxGuestPath = "/root/workspace/$uniqueSlug",
                    languageHint = (data["languageHint"] as? String).orEmpty(),
                    sourceType = (data["sourceType"] as? String).orEmpty(),
                    createdAtMs = createdAt,
                    lastOpenedAtMs = createdAt,
                ),
            )
        }
    }

    private suspend fun resolveWorkspaceBase(): File {
        val selected = runCatching { prefsRepo.getSnapshot().selectedDistro }
        val selectedOrUbuntu = selected.getOrElse { com.infinitycode.model.LinuxDistro.UBUNTU_24_04 }
        val effective = InstallStateMachine.resolveInstalledDistro(selectedOrUbuntu) { distro ->
            val root = File(appContext.filesDir, distro.rootfsDirName)
            File(root, "bin/sh").exists() || File(root, "etc/os-release").exists()
        }
        return File(appContext.filesDir, "${effective.rootfsDirName}/root/workspace")
            .apply { mkdirs() }
    }

    private suspend fun upsertProjectMetadata(uid: String, project: ProjectEntity) {
        val data = mapOf<String, Any?>(
            "name" to project.name,
            "slug" to project.slug,
            "languageHint" to project.languageHint,
            "sourceType" to project.sourceType,
            "createdAtMs" to project.createdAtMs,
            "updatedAtMs" to System.currentTimeMillis(),
        )
        FirebaseFirestore.getInstance()
            .document(SyncPaths.projectDocument(uid, project.id))
            .set(data).awaitTask()
        touchLastSynced()
    }

    private suspend fun syncProject(uid: String, project: ProjectEntity) {
        setProjectStatus(project.id, ProjectSyncStatus.SYNCING)
        var hadError = false
        try {
            upsertProjectMetadata(uid, project)
            val localFiles = walkProjectFiles(project)
            val remoteMetas = fetchAllFileMetas(uid, project.id)
            val baselines = prefsRepo.syncBaselines()
            val relPaths = (localFiles.keys + remoteMetas.keys).toSortedSet()
            for (rel in relPaths) {
                try {
                    processFile(
                        uid = uid,
                        project = project,
                        relativePath = rel,
                        localFile = localFiles[rel],
                        remoteMeta = remoteMetas[rel],
                        baselineHash = baselines[entryKey(project.id, rel)],
                    )
                } catch (t: Throwable) {
                    hadError = true
                    setProjectStatus(project.id, ProjectSyncStatus.ERROR)
                }
            }
            val conflicted = _uiState.value.conflicts.any { it.projectId == project.id }
            setProjectStatus(
                project.id,
                when {
                    conflicted -> ProjectSyncStatus.NOT_SYNCED
                    hadError -> ProjectSyncStatus.ERROR
                    else -> ProjectSyncStatus.SYNCED
                },
            )
        } catch (t: Throwable) {
            setProjectStatus(project.id, ProjectSyncStatus.ERROR)
        }
        refreshPendingCount()
    }

    private suspend fun processFile(
        uid: String,
        project: ProjectEntity,
        relativePath: String,
        localFile: File?,
        remoteMeta: RemoteFileMeta?,
        baselineHash: String?,
    ) {
        fileSyncMutex.withLock {
            val localHash = localFile?.let { file ->
                if (file.length() > MAX_FILE_BYTES) null else SyncPaths.sha256Hex(file.readBytes())
            }
            when (SyncDecisions.decide(localHash, remoteMeta?.sha256, baselineHash)) {
                SyncFileDecision.NO_OP -> {
                    if (localHash != null) {
                        prefsRepo.setSyncBaseline(entryKey(project.id, relativePath), localHash)
                    }
                    prefsRepo.removePendingSyncUpload(entryKey(project.id, relativePath))
                }
                SyncFileDecision.UPLOAD -> {
                    val file = localFile ?: return@withLock
                    val hash = localHash ?: SyncPaths.sha256Hex(file.readBytes())
                    uploadLocal(uid, project.id, relativePath, file, hash)
                }
                SyncFileDecision.DOWNLOAD -> {
                    val meta = remoteMeta ?: return@withLock
                    val target = resolveInside(project, relativePath) ?: return@withLock
                    val bytes = downloadBytes(uid, project.id, relativePath)
                    writeAtomically(target, bytes)
                    prefsRepo.setSyncBaseline(entryKey(project.id, relativePath), meta.sha256)
                    prefsRepo.removePendingSyncUpload(entryKey(project.id, relativePath))
                }
                SyncFileDecision.CONFLICT -> {
                    val meta = remoteMeta ?: return@withLock
                    val bytes = downloadBytes(uid, project.id, relativePath)
                    val key = entryKey(project.id, relativePath)
                    conflictBytes[key] = bytes
                    val conflict = SyncConflict(
                        projectId = project.id,
                        relativePath = relativePath,
                        localUpdatedAtMs = localFile?.lastModified() ?: 0L,
                        remoteUpdatedAtMs = meta.updatedAtMs,
                        localSizeBytes = localFile?.length() ?: 0L,
                        remoteSizeBytes = meta.sizeBytes,
                    )
                    _uiState.update { state ->
                        val others = state.conflicts.filterNot {
                            it.projectId == project.id && it.relativePath == relativePath
                        }
                        state.copy(conflicts = others + conflict)
                    }
                    setProjectStatus(project.id, ProjectSyncStatus.NOT_SYNCED)
                }
            }
        }
        touchLastSynced()
    }

    private suspend fun uploadLocal(
        uid: String,
        projectId: String,
        relativePath: String,
        file: File,
        hash: String,
    ) {
        val storageRef = FirebaseStorage.getInstance()
            .reference.child(SyncPaths.storageObject(uid, projectId, relativePath))
        storageRef.putFile(Uri.fromFile(file)).awaitTask()
        val now = System.currentTimeMillis()
        val meta = mapOf<String, Any?>(
            "path" to relativePath,
            "sha256" to hash,
            "sizeBytes" to file.length(),
            "updatedAtMs" to now,
            "updatedAt" to FieldValue.serverTimestamp(),
        )
        FirebaseFirestore.getInstance()
            .document(SyncPaths.fileMetaDocument(uid, projectId, relativePath))
            .set(meta).awaitTask()
        val key = entryKey(projectId, relativePath)
        prefsRepo.setSyncBaseline(key, hash)
        prefsRepo.removePendingSyncUpload(key)
        refreshPendingCount()
    }

    private suspend fun downloadBytes(uid: String, projectId: String, relativePath: String): ByteArray {
        return FirebaseStorage.getInstance()
            .reference.child(SyncPaths.storageObject(uid, projectId, relativePath))
            .getBytes(MAX_FILE_BYTES)
            .awaitTask()
    }

    private suspend fun fetchFileMeta(
        uid: String,
        projectId: String,
        relativePath: String,
    ): RemoteFileMeta? {
        val snapshot = FirebaseFirestore.getInstance()
            .document(SyncPaths.fileMetaDocument(uid, projectId, relativePath))
            .get().awaitTask()
        val data = snapshot.data ?: return null
        return parseRemoteMeta(data, fallbackPath = relativePath)
    }

    private suspend fun fetchAllFileMetas(uid: String, projectId: String): Map<String, RemoteFileMeta> {
        val docs = FirebaseFirestore.getInstance()
            .collection(SyncPaths.fileMetaCollection(uid, projectId))
            .get().awaitTask().documents
        return docs.mapNotNull { doc ->
            val data = doc.data ?: return@mapNotNull null
            parseRemoteMeta(data, fallbackPath = "")?.let { it.relativePath to it }
        }.toMap()
    }

    private fun parseRemoteMeta(data: Map<String, Any?>, fallbackPath: String): RemoteFileMeta? {
        val path = (data["path"] as? String)?.takeIf { it.isNotBlank() } ?: fallbackPath
        if (path.isBlank()) return null
        val hash = (data["sha256"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val updatedMs = when (val v = data["updatedAtMs"]) {
            is Number -> v.toLong()
            is Timestamp -> v.toDate().time
            else -> (data["updatedAt"] as? Timestamp)?.toDate()?.time ?: 0L
        }
        val size = (data["sizeBytes"] as? Number)?.toLong() ?: 0L
        return RemoteFileMeta(path, hash, updatedMs, size)
    }

    private fun walkProjectFiles(project: ProjectEntity): Map<String, File> {
        val root = File(project.hostRootPath)
        if (!root.exists()) return emptyMap()
        val rootCanonical = root.canonicalPath
        val result = LinkedHashMap<String, File>()
        root.walkTopDown()
            .onEnter { dir -> dir.name !in SKIPPED_DIRS || dir == root }
            .filter { it.isFile }
            .forEach { file ->
                if (result.size >= MAX_FILES_PER_PROJECT) return@forEach
                if (file.length() > MAX_FILE_BYTES) return@forEach
                val rel = file.relativeTo(root).path.replace(File.separatorChar, '/')
                if (file.canonicalPath.startsWith(rootCanonical)) {
                    result[rel] = file
                }
            }
        return result
    }

    private fun resolveInside(project: ProjectEntity, relativePath: String): File? {
        val root = File(project.hostRootPath)
        val target = File(root, relativePath)
        val rootCanonical = root.canonicalPath
        return if (target.canonicalPath.startsWith(rootCanonical)) target else null
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, ".${target.name}.sync-tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    // -------------------------------------------------------------------------
    // Pending queue + connectivity
    // -------------------------------------------------------------------------

    private fun entryKey(projectId: String, relativePath: String): String =
        "$projectId$SEPARATOR$relativePath"

    private suspend fun flushPendingUploads(uid: String) {
        val entries = prefsRepo.pendingSyncUploads().sorted()
        for (entry in entries) {
            runCatching { processPendingEntry(uid, entry) }
        }
        refreshPendingCount()
    }

    private suspend fun processPendingEntry(uid: String, entry: String) {
        val parts = entry.split(SEPARATOR, limit = 2)
        if (parts.size != 2) {
            prefsRepo.removePendingSyncUpload(entry)
            return
        }
        val (projectId, relativePath) = parts
        val project = db.projectDao().getById(projectId)
        if (project == null) {
            prefsRepo.removePendingSyncUpload(entry)
            refreshPendingCount()
            return
        }
        val localFile = resolveInside(project, relativePath)
        val remoteMeta = fetchFileMeta(uid, projectId, relativePath)
        val baseline = prefsRepo.syncBaselines()[entry]
        processFile(uid, project, relativePath, localFile, remoteMeta, baseline)
    }

    private fun registerNetworkCallback() {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        cm.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    scope.launch {
                        val uid = signedInUid ?: return@launch
                        runCatching { flushPendingUploads(uid) }
                        if (settingsDirty) runCatching { pullSettings(uid) }
                    }
                }
            },
        )
    }

    private suspend fun deleteStoragePrefix(ref: com.google.firebase.storage.StorageReference) {
        val listed = runCatching { ref.listAll().awaitTask() }.getOrNull() ?: return
        for (item in listed.items) {
            runCatching { item.delete().awaitTask() }
        }
        for (prefix in listed.prefixes) {
            deleteStoragePrefix(prefix)
        }
    }

    // -------------------------------------------------------------------------
    // UI state helpers
    // -------------------------------------------------------------------------

    private fun setProjectStatus(projectId: String, status: ProjectSyncStatus) {
        _uiState.update { state ->
            state.copy(projectStatuses = state.projectStatuses + (projectId to status))
        }
    }

    private suspend fun refreshPendingCount() {
        val count = prefsRepo.pendingSyncUploads().size
        _uiState.update { it.copy(pendingCount = count) }
    }

    private suspend fun touchLastSynced(atMs: Long = System.currentTimeMillis()) {
        prefsRepo.setLastAnySyncedAtMs(atMs)
        _uiState.update { it.copy(lastSyncedAtMs = atMs) }
    }

    private const val SETTINGS_DEBOUNCE_MS = 900L
}
