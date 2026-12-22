package com.infinitycode.service

import android.app.Notification
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.infinitycode.MainActivity
import com.infinitycode.R
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.ProviderRepository
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.InstallPipeline
import com.infinitycode.engine.InstallStateMachine
import com.infinitycode.engine.LinuxEnvironmentManager
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.OpenCodeManagerEngine
import com.infinitycode.engine.OpenCodeReleaseVerifier
import com.infinitycode.engine.ProotRunner
import com.infinitycode.mcp.local.LocalMcpRuntime
import com.infinitycode.engine.RecoveryDecision
import com.infinitycode.engine.ResumableDownloader
import com.infinitycode.engine.WorkspacePathGuard
import com.infinitycode.floatingchat.FloatingChatBubbleController
import com.infinitycode.mcp.McpConfigSync
import com.infinitycode.mcp.OpenCodeConfigPaths
import com.infinitycode.mcp.OpenCodeMcpRepository
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.service.notif.AndroidRuntimeNotificationStrings
import com.infinitycode.service.notif.RuntimeNotificationInput
import com.infinitycode.service.notif.RuntimeNotificationState
import com.infinitycode.service.notif.RuntimeNotificationStateBuilder
import com.infinitycode.service.notif.RuntimePriority
import com.infinitycode.service.notif.RuntimeStatus
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class LinuxEnvironmentService : Service() {

    companion object {
        private const val CHANNEL_ID = "infinity_code_runtime"
        private const val NOTIFICATION_ID = 1042

        const val ACTION_INSTALL_LINUX = "com.infinitycode.action.INSTALL_LINUX"
        const val ACTION_INSTALL_OPENCODE = "com.infinitycode.action.INSTALL_OPENCODE"
        const val ACTION_CANCEL_ACTIVE = "com.infinitycode.action.CANCEL_ACTIVE"
        const val ACTION_AUTO_START_SERVER = "com.infinitycode.action.AUTO_START_SERVER"
        const val ACTION_START_SERVER = "com.infinitycode.action.START_SERVER"
        const val ACTION_STOP_SERVER = "com.infinitycode.action.STOP_SERVER"
        const val ACTION_RESTART_SERVER = "com.infinitycode.action.RESTART_SERVER"
        const val ACTION_UPDATE_OPENCODE = "com.infinitycode.action.UPDATE_OPENCODE"
        const val ACTION_REPAIR_OPENCODE = "com.infinitycode.action.REPAIR_OPENCODE"
        const val ACTION_HEALTH_CHECK = "com.infinitycode.action.HEALTH_CHECK"
        const val ACTION_RUN_DIAGNOSTICS = "com.infinitycode.action.RUN_DIAGNOSTICS"
        const val ACTION_UNINSTALL_OPENCODE = "com.infinitycode.action.UNINSTALL_OPENCODE"
        const val ACTION_UNINSTALL_LINUX = "com.infinitycode.action.UNINSTALL_LINUX"
        const val ACTION_REPAIR_LINUX = "com.infinitycode.action.REPAIR_LINUX"
        const val ACTION_PACKAGE_UPDATE = "com.infinitycode.action.PACKAGE_UPDATE"
        const val ACTION_RECOVER_RUNTIME = "com.infinitycode.action.RECOVER_RUNTIME"
        const val ACTION_EXIT_SERVICE = "com.infinitycode.action.EXIT_SERVICE"
        const val ACTION_WAKE_LOCK = "com.infinitycode.action.WAKE_LOCK"
        const val ACTION_WAKE_UNLOCK = "com.infinitycode.action.WAKE_UNLOCK"
        const val EXTRA_FLOAT_FROM_NOTIFICATION = "com.infinitycode.extra.FLOAT_FROM_NOTIFICATION"
        const val EXTRA_EXIT_CONFIRMED = "com.infinitycode.extra.EXIT_CONFIRMED"
        const val EXTRA_EXIT_CONFIRM_REQUEST = "com.infinitycode.extra.EXIT_CONFIRM_REQUEST"
        const val EXTRA_EXIT_FROM_NOTIFICATION = "com.infinitycode.extra.EXIT_FROM_NOTIFICATION"
        const val EXTRA_EXIT_REASONS = "com.infinitycode.extra.EXIT_REASONS"
        const val EXTRA_EXIT_NONCE = "com.infinitycode.extra.EXIT_NONCE"
        const val EXTRA_DISTRO_ID = "distro_id"

        private val exitIntentNonce: String = java.util.UUID.randomUUID().toString()

        internal fun isValidExitIntentNonce(nonce: String?): Boolean =
            !nonce.isNullOrEmpty() && nonce == exitIntentNonce

        private const val WAKE_LOCK_TIMEOUT_MS = 60L * 60L * 1000L
        const val EXTRA_FORCE_CLEAN = "force_clean"
        const val EXTRA_ALLOW_UNVERIFIED_INSTALL = "allow_unverified_install"

        fun sendAction(
            context: Context,
            action: String,
            distro: LinuxDistro? = null,
            forceClean: Boolean = false,
            allowUnverifiedInstall: Boolean = false,
        ) {
            val intent = Intent(context, LinuxEnvironmentService::class.java).apply {
                this.action = action
                if (distro != null) putExtra(EXTRA_DISTRO_ID, distro.id)
                if (forceClean) putExtra(EXTRA_FORCE_CLEAN, true)
                if (allowUnverifiedInstall) putExtra(EXTRA_ALLOW_UNVERIFIED_INSTALL, true)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        /**
         * Confirmed Exit from the in-app warning dialog. The Activity is foreground here, so a
         * plain service start is allowed; it also avoids briefly creating a new FGS notification
         * just to remove it again.
         */
        fun requestConfirmedExit(context: Context, reasons: List<String> = emptyList()) {
            val intent = Intent(context, LinuxEnvironmentService::class.java).apply {
                action = ACTION_EXIT_SERVICE
                putExtra(EXTRA_EXIT_CONFIRMED, true)
                putStringArrayListExtra(EXTRA_EXIT_REASONS, ArrayList(reasons))
            }
            runCatching { context.startService(intent) }
                .onFailure { ContextCompat.startForegroundService(context, intent) }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefsRepo: InstallPreferencesRepository
    private lateinit var prootRunner: ProotRunner
    private lateinit var downloader: ResumableDownloader
    private lateinit var installStateMachine: InstallStateMachine
    private lateinit var installCoordinator: LinuxInstallCoordinator
    private lateinit var diagnosticsRunner: Milestone0DiagnosticsRunner
    private val openCodeClient = OpenCodeClient()

    private val serverStartMutex = Mutex()
    @Volatile
    private var isStartupInFlight: Boolean = false
    @Volatile
    private var statusNotificationsEnabled: Boolean = true
    private var lastNotifiedUptimeMinute: Long = -1L
    private var activeInstallJob: Job? = null
    private var activeInstallDistro: LinuxDistro = LinuxDistro.UBUNTU_24_04
    private var activeInstallProcess: Process? = null
    private var serverJob: Job? = null
    private var serverProcess: Process? = null
    private var healthMonitorJob: Job? = null

    @Volatile
    private var exitInProgress: Boolean = false

    /** Persisted so Exit can also terminate an adopted daemon after app-process recreation. */
    private val serverPidFile: File
        get() = File(filesDir, "opencode-server.pid")

    private val notificationStrings by lazy { AndroidRuntimeNotificationStrings(applicationContext) }
    private val wakeLockHeld = MutableStateFlow(false)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLockTimeoutJob: Job? = null
    private var notificationUpdateJob: Job? = null
    private var statusOverride: String? = null
    private var lastLifecyclePhase: OpenCodeLifecyclePhase? = null

    override fun onCreate() {
        super.onCreate()
        prefsRepo = InstallPreferencesRepository(applicationContext)
        prootRunner = ProotRunner(applicationContext)
        downloader = ResumableDownloader(context = applicationContext)
        installStateMachine = InstallStateMachine(
            dao = InfinityDatabase.getInstance(applicationContext).installStageDao(),
            filesDir = applicationContext.filesDir,
        )
        installCoordinator = LinuxInstallCoordinator(
            context = applicationContext,
            prefsRepo = prefsRepo,
            prootRunner = prootRunner,
            downloader = downloader,
            openCodeClient = openCodeClient,
            installStateMachine = installStateMachine,
            updateNotification = ::updateNotification,
            onActiveProcessChanged = { activeInstallProcess = it },
            startOpenCodeServerAndVerify = { distro, timeoutMs ->
                startOpenCodeServerAndVerify(distro, timeoutMs)
            },
        )
        diagnosticsRunner = Milestone0DiagnosticsRunner(
            context = applicationContext,
            prefsRepo = prefsRepo,
            prootRunner = prootRunner,
            downloader = downloader,
            openCodeClient = openCodeClient,
            installCoordinator = installCoordinator,
            onActiveProcessChanged = { activeInstallProcess = it },
            startOpenCodeServerProcess = { distro -> startOpenCodeServerProcess(distro) },
            isServerProcessAlive = { serverProcess?.isAlive == true },
        )
        ensureNotificationChannel()
        observeRuntimeForNotification()
        startUptimeTicker()
        com.infinitycode.analysis.AnalysisRuntimeBridge.manager =
            com.infinitycode.analysis.AnalysisToolManager(applicationContext)
        com.infinitycode.mcp.local.ReaRuntimeBridge.tools = com.infinitycode.analysis.AnalysisToolCatalog.tools
        com.infinitycode.mcp.local.ReaRuntimeBridge.executor = { name, args ->
            com.infinitycode.analysis.AnalysisRuntimeBridge.manager?.execute(name, args)
                ?: com.infinitycode.mcp.local.McpToolCallResult(
                    isError = true,
                    contentText = "Android Analysis Tools are not available: the foreground service is not running.",
                )
        }
        startLocalMcpServerLocked()
        serviceScope.launch {
            prefsRepo.stateFlow.collect { state ->
                statusNotificationsEnabled = state.notificationsEnabled
            }
        }
        EnvironmentCoordinator.updateRuntimeHealth { it.copy(isServiceRunning = true) }
    }

    private fun startLocalMcpServerLocked() {
        runCatching {
            LocalMcpRuntime.start(applicationContext)
            EnvironmentCoordinator.appendLog(
                "LOCAL-MCP",
                "Started preset MCP tool servers on 127.0.0.1:${LocalMcpRuntime.boundPort} " +
                    "(terminal, notes, theme, language, plugin developer, REA).",
            )
        }.onFailure { t ->
            EnvironmentCoordinator.appendLog(
                "LOCAL-MCP",
                "Failed to start preset MCP tool servers: ${t.message ?: t.javaClass.simpleName}",
                isError = true,
            )
        }
    }

    private fun stopLocalMcpServerLocked() {
        runCatching { LocalMcpRuntime.stop() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_EXIT_SERVICE) {
            // Keep the FGS alive during cleanup so OEM process-freezers cannot pause the Exit
            // sequence; the notification is explicitly removed again below.
            if (!exitInProgress) runCatching { startAsForeground() }
            val confirmed = intent.getBooleanExtra(EXTRA_EXIT_CONFIRMED, false)
            val exitStarted = handleExitRequest(confirmed)
            return if (exitStarted) START_NOT_STICKY else START_STICKY
        }
        if (exitInProgress) return START_NOT_STICKY
        startAsForeground()
        when (intent?.action) {
            ACTION_WAKE_LOCK -> {
                acquireWakeLock()
                return START_STICKY
            }
            ACTION_WAKE_UNLOCK -> {
                releaseWakeLock()
                return START_STICKY
            }
        }
        if (intent == null || intent.action == ACTION_RECOVER_RUNTIME) {
            // Android START_STICKY process-death redelivery or explicit app-start recovery:
            // reconcile desired runtime state against live loopback daemon without coupling to UI lifecycle.
            launchProcessDeathRecovery(fromNullStickyIntent = intent == null)
            return START_STICKY
        }

        val distro = LinuxDistro.fromId(intent.getStringExtra(EXTRA_DISTRO_ID))
        val forceClean = intent.getBooleanExtra(EXTRA_FORCE_CLEAN, false)
        val allowUnverified = intent.getBooleanExtra(EXTRA_ALLOW_UNVERIFIED_INSTALL, false)

        when (intent.action) {
            ACTION_INSTALL_LINUX -> launchLinuxInstall(distro, forceClean)
            ACTION_INSTALL_OPENCODE -> launchOpenCodeInstall(distro, forceClean, allowUnverified)
            ACTION_CANCEL_ACTIVE -> cancelActiveInstallation()
            ACTION_AUTO_START_SERVER -> launchOpenCodeServer(distro, isAutoStart = true)
            ACTION_START_SERVER -> launchOpenCodeServer(distro, isAutoStart = false)
            ACTION_STOP_SERVER -> stopOpenCodeServer()
            ACTION_RESTART_SERVER -> launchRestartOpenCodeServer(distro)
            ACTION_UPDATE_OPENCODE -> launchUpdateOpenCode(distro, allowUnverified)
            ACTION_REPAIR_OPENCODE -> launchRepairOpenCode(distro)
            ACTION_HEALTH_CHECK -> performSingleHealthCheck()
            ACTION_RUN_DIAGNOSTICS -> launchMilestone0Diagnostics()
            ACTION_UNINSTALL_OPENCODE -> launchUninstallOpenCode(distro)
            ACTION_UNINSTALL_LINUX -> launchUninstallLinux(distro)
            ACTION_REPAIR_LINUX -> launchRepairLinux(distro)
            ACTION_PACKAGE_UPDATE -> launchPackageUpdate(distro)
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int) {
        handleForegroundServiceTimeout(startId, fgsType = -1)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleForegroundServiceTimeout(startId, fgsType = fgsType)
    }

    private fun handleForegroundServiceTimeout(startId: Int, fgsType: Int) {
        EnvironmentCoordinator.appendLog(
            "LIFECYCLE",
            "Android requested foreground service timeout (startId=$startId, fgsType=$fgsType). Stopping OpenCode gracefully.",
            isError = true,
        )
        stopOpenCodeServerInternal(setStoppedPhase = true)
        stopLocalMcpServerLocked()
        EnvironmentCoordinator.updateRuntimeHealth {
            it.copy(
                lastError = "Android stopped the background foreground service after timeout. Reopen Infinity Code to restart OpenCode.",
            )
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        FloatingChatBubbleController.onForceStoppedOrTaskRemoved()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        FloatingChatBubbleController.onForceStoppedOrTaskRemoved()
        notificationUpdateJob?.cancel()
        wakeLockTimeoutJob?.cancel()
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wifiLock = null
        cancelActiveInstallation()
        stopOpenCodeServerInternal()
        stopLocalMcpServerLocked()
        EnvironmentCoordinator.updateRuntimeHealth {
            it.copy(
                isServiceRunning = false,
                isServerAlive = false,
                lifecyclePhase = OpenCodeLifecyclePhase.STOPPED,
            )
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Keep CHANNEL_ID stable so existing users keep their channel settings.
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun observeRuntimeForNotification() {
        serviceScope.launch {
            combine(
                EnvironmentCoordinator.runtimeSessions,
                EnvironmentCoordinator.runtimeHealthFlow,
                wakeLockHeld,
            ) { sessions, health, held -> Triple(sessions, health, held) }
                .collect { (_, health, _) ->
                    if (health.lifecyclePhase != lastLifecyclePhase) {
                        lastLifecyclePhase = health.lifecyclePhase
                        statusOverride = null
                    }
                    scheduleNotificationRefresh()
                }
        }
    }

    private fun startUptimeTicker() {
        serviceScope.launch {
            while (isActive) {
                delay(60_000L)
                if (EnvironmentCoordinator.runtimeHealthFlow.value.lifecyclePhase == OpenCodeLifecyclePhase.READY) {
                    scheduleNotificationRefresh(delayMs = 0L)
                }
            }
        }
    }

    private fun currentNotificationState(): RuntimeNotificationState {
        val sessions = EnvironmentCoordinator.runtimeSessions.value
        val health = EnvironmentCoordinator.runtimeHealthFlow.value
        return buildNotificationState(sessions.terminalSessions, sessions.chatSessions, health, wakeLockHeld.value)
    }

    private fun buildNotificationState(
        terminalSessions: Int,
        chatSessions: Int,
        health: RuntimeHealthState,
        held: Boolean,
    ): RuntimeNotificationState {
        val status = when (health.lifecyclePhase) {
            OpenCodeLifecyclePhase.READY -> RuntimeStatus.RUNNING
            OpenCodeLifecyclePhase.STARTING, OpenCodeLifecyclePhase.RECOVERING -> RuntimeStatus.STARTING
            OpenCodeLifecyclePhase.FAILED -> RuntimeStatus.ERROR
            OpenCodeLifecyclePhase.STOPPED -> RuntimeStatus.STOPPED
        }
        val uptimeMinutes = if (health.serverStartedAtMs > 0L) {
            ((System.currentTimeMillis() - health.serverStartedAtMs) / 60_000L).coerceAtLeast(0L)
        } else {
            0L
        }
        return RuntimeNotificationStateBuilder.build(
            RuntimeNotificationInput(
                terminalSessions = terminalSessions,
                chatSessions = chatSessions,
                wakeLockHeld = held,
                status = status,
                port = OpenCodeClient.DEFAULT_PORT,
                uptimeMinutes = uptimeMinutes,
                statusOverride = statusOverride,
            ),
            notificationStrings,
        )
    }

    private fun buildNotification(state: RuntimeNotificationState): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val exitIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_EXIT_FROM_NOTIFICATION, true)
                putExtra(EXTRA_EXIT_NONCE, exitIntentNonce)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val wakeAction = if (state.wakeLockHeld) ACTION_WAKE_UNLOCK else ACTION_WAKE_LOCK
        val wakeIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, LinuxEnvironmentService::class.java).setAction(wakeAction),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val floatIntent = PendingIntent.getActivity(
            this,
            3,
            Intent(this, MainActivity::class.java)
                .putExtra(EXTRA_FLOAT_FROM_NOTIFICATION, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val wakeLabel = if (state.wakeLockHeld) {
            getString(R.string.notification_action_release_wake_lock)
        } else {
            getString(R.string.notification_action_acquire_wake_lock)
        }
        val wakeIcon = if (state.wakeLockHeld) {
            android.R.drawable.ic_lock_idle_lock
        } else {
            android.R.drawable.ic_lock_lock
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(state.contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(state.expandedText))
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .setPriority(
                if (state.priority == RuntimePriority.HIGH) {
                    NotificationCompat.PRIORITY_HIGH
                } else {
                    NotificationCompat.PRIORITY_LOW
                },
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notification_action_exit),
                exitIntent,
            )
            .addAction(wakeIcon, wakeLabel, wakeIntent)
            .addAction(android.R.drawable.ic_menu_view, getString(R.string.notification_action_float), floatIntent)
            .build()
    }

    private fun startAsForeground() {
        if (exitInProgress) return
        val notification = buildNotification(currentNotificationState())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(statusText: String) {
        if (exitInProgress) return
        // Installation/progress text; runtime statuses are derived from the health flow.
        statusOverride = statusText
        scheduleNotificationRefresh()
    }

    private fun scheduleNotificationRefresh(delayMs: Long = 200L) {
        if (!statusNotificationsEnabled || exitInProgress) return
        notificationUpdateJob?.cancel()
        notificationUpdateJob = serviceScope.launch {
            if (delayMs > 0L) delay(delayMs)
            if (exitInProgress) return@launch
            notifyCurrentNotification()
        }
    }

    private fun notifyCurrentNotification() {
        if (exitInProgress) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification(currentNotificationState())) }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        runCatching {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "infinitycode:runtime-wakelock",
            ).apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        }
        runCatching {
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wifiManager.createWifiLock(
                WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                "infinitycode:runtime-wifi",
            ).apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        wakeLockHeld.value = wakeLock?.isHeld == true
        wakeLockTimeoutJob?.cancel()
        wakeLockTimeoutJob = serviceScope.launch {
            delay(WAKE_LOCK_TIMEOUT_MS)
            releaseWakeLock(showToast = false)
        }
        showToast(R.string.notification_wake_lock_acquired)
        scheduleNotificationRefresh(delayMs = 0L)
    }

    private fun releaseWakeLock(showToast: Boolean = true) {
        wakeLockTimeoutJob?.cancel()
        wakeLockTimeoutJob = null
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wifiLock = null
        wakeLockHeld.value = false
        if (showToast) showToast(R.string.notification_wake_lock_released)
        scheduleNotificationRefresh(delayMs = 0L)
    }

    private fun showToast(resId: Int) {
        Handler(Looper.getMainLooper()).post {
            runCatching { Toast.makeText(this, resId, Toast.LENGTH_SHORT).show() }
        }
    }

    /**
     * Notification **Exit app** entry point.
     *
     * Returns true when a full exit was started. Returns false when user work is at risk and the
     * Activity must show the confirmation dialog first.
     */
    private fun handleExitRequest(confirmed: Boolean): Boolean {
        if (exitInProgress) return true
        val session = EnvironmentCoordinator.sessionState.value
        val health = EnvironmentCoordinator.runtimeHealthFlow.value
        val installOrMaintenanceRunning =
            activeInstallJob?.isActive == true ||
                activeInstallProcess?.isAlive == true ||
                session.isLinuxInstalling ||
                session.isOpenCodeInstalling ||
                session.isDiagnosticsRunning ||
                !health.activeMaintenanceTask.isNullOrBlank()
        ExitSafetyRegistry.setInstallOrMaintenanceInProgress(installOrMaintenanceRunning)
        val reasons = ExitSafetyRegistry.riskReasons()
        if (!confirmed && reasons.isNotEmpty()) {
            EnvironmentCoordinator.appendLog(
                "LIFECYCLE",
                "Exit app needs confirmation: ${reasons.joinToString(" ")}",
            )
            launchExitConfirmation(reasons)
            return false
        }
        exitInProgress = true
        // Stop any queued refresh *before* removing the foreground notification, otherwise a
        // delayed runtime-state refresh can re-post it after stopForeground().
        notificationUpdateJob?.cancel()
        notificationUpdateJob = null
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
        serviceScope.launch { performFullExit() }
        return true
    }

    private fun launchExitConfirmation(reasons: List<String>) {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_EXIT_CONFIRM_REQUEST, true)
            putStringArrayListExtra(EXTRA_EXIT_REASONS, ArrayList(reasons))
            putExtra(EXTRA_EXIT_NONCE, exitIntentNonce)
        }
        runCatching {
            startActivity(intent)
        }.onFailure { t ->
            EnvironmentCoordinator.appendLog(
                "LIFECYCLE",
                "Could not open Exit confirmation: ${t.message ?: t.javaClass.simpleName}",
                isError = true,
            )
        }
    }

    private suspend fun performFullExit() {
        EnvironmentCoordinator.appendLog(
            "LIFECYCLE",
            "Exit confirmed: stopping OpenCode, PRoot/Linux children, MCP, notification and app task.",
        )
        runCatching { prefsRepo.setRuntimeDesiredRunning(false) }
        EnvironmentCoordinator.requestRuntimeExit()
        // Let the Activity/ViewModels receive the exit event and close terminal PTYs / streams.
        delay(150L)
        // Remove the task directly too, so Exit closes the app even when MainActivity was
        // already destroyed while the task stayed in Recents.
        runCatching {
            getSystemService(ActivityManager::class.java)
                ?.appTasks
                ?.forEach { it.finishAndRemoveTask() }
        }
        cancelActiveInstallation()
        stopOpenCodeServerForExit()
        releaseWakeLock(showToast = false)
        stopLocalMcpServerLocked()
        EnvironmentCoordinator.updateRuntimeHealth {
            it.copy(
                isServiceRunning = false,
                isServerAlive = false,
                lifecyclePhase = OpenCodeLifecyclePhase.STOPPED,
            )
        }
        FloatingChatBubbleController.onForceStoppedOrTaskRemoved()

        // Never leave a re-posted runtime notification behind after the FGS is removed.
        notificationUpdateJob?.cancel()
        notificationUpdateJob = null
        runCatching { getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }

        // PRoot/OpenCode/terminal children must all be gone, not just the direct Process handle.
        ProcessTreeKiller.killDescendants(android.os.Process.myPid(), graceMs = 0L)
        runCatching { stopSelf() }
        Handler(Looper.getMainLooper()).postDelayed({
            runCatching { android.os.Process.killProcess(android.os.Process.myPid()) }
        }, 300L)
    }

    private fun stopOpenCodeServerForExit() {
        healthMonitorJob?.cancel()
        healthMonitorJob = null
        serverJob?.cancel()
        serverJob = null
        val pid = resolveServerPid(serverProcess) ?: readServerPid()
        serverProcess = null
        if (pid != null && pid > 0) {
            ProcessTreeKiller.killTree(pid, graceMs = 600L)
        }
        clearServerPid()
        lastNotifiedUptimeMinute = -1L
        EnvironmentCoordinator.updateRuntimeHealth {
            it.copy(
                isServerAlive = false,
                serverStartedAtMs = 0L,
                startupStartedAtMs = 0L,
                startupStageLabel = "",
                lifecyclePhase = OpenCodeLifecyclePhase.STOPPED,
            )
        }
    }

    private fun resolveServerPid(process: Process?): Int? {
        if (process == null) return null
        return ProcessTreeKiller.pidOf(process)
            ?: ProcessTreeKiller.findChildPid(
                parentPid = android.os.Process.myPid(),
                requiredCmdlineTokens = listOf("/root/.opencode/bin/opencode", "serve"),
            )
    }

    private fun writeServerPid(pid: Int) {
        runCatching {
            serverPidFile.parentFile?.mkdirs()
            serverPidFile.writeText(pid.toString())
        }
    }

    private fun readServerPid(): Int? =
        runCatching { serverPidFile.readText().trim().toIntOrNull() }.getOrNull()

    private fun clearServerPid() {
        runCatching { serverPidFile.delete() }
    }

    private fun cancelActiveInstallation() {
        activeInstallProcess?.destroyForcibly()
        activeInstallProcess = null
        activeInstallJob?.cancel()
        activeInstallJob = null
        val distro = activeInstallDistro
        serviceScope.launch {
            installStateMachine.markJobCancelled(InstallPipeline.LINUX, distro)
            installStateMachine.markJobCancelled(InstallPipeline.OPENCODE, distro)
        }
        EnvironmentCoordinator.appendLog("CANCEL", "Installation cancelled by user. Partial download preserved for resume.")
        EnvironmentCoordinator.finishLinuxInstall("Installation cancelled by user.")
        EnvironmentCoordinator.finishOpenCodeInstall("Installation cancelled by user.")
        EnvironmentCoordinator.finishDiagnostics()
        updateNotification("Installation cancelled")
    }

    // -------------------------------------------------------------------------
    // Milestone 1 — Linux & OpenCode Installation Pipelines (delegated)
    // -------------------------------------------------------------------------
    private fun launchLinuxInstall(distro: LinuxDistro, forceClean: Boolean = false) {
        if (!forceClean && installStateMachine.isJobActiveInProcess(InstallPipeline.LINUX, distro)) {
            EnvironmentCoordinator.appendLog(
                "LINUX",
                "Ignored duplicate Start request: install job ${installStateMachine.activeJobId(InstallPipeline.LINUX, distro)} is already active.",
            )
            return
        }
        if (forceClean) {
            activeInstallJob?.cancel()
        }
        activeInstallDistro = distro
        activeInstallJob = serviceScope.launch {
            val acquired = installStateMachine.acquireOrResumeJob(
                pipeline = InstallPipeline.LINUX,
                distro = distro,
                forceClean = forceClean,
            )
            if (acquired.joinedExistingActiveJob) {
                EnvironmentCoordinator.appendLog("LINUX", "Joined active Linux install job ${acquired.jobId}.")
                return@launch
            }
            EnvironmentCoordinator.resetLinuxInstallState()
            EnvironmentCoordinator.setActiveLinuxJobId(acquired.jobId)
            EnvironmentCoordinator.updateReconciliationState(
                interruptedLinuxStage = null,
                interruptedOpenCodeStage = EnvironmentCoordinator.sessionState.value.interruptedOpenCodeStage,
                mismatchMessage = null,
            )
            if (forceClean) {
                stopOpenCodeServerInternal()
                prootRunner.rootfsDir(distro).deleteRecursively()
                prootRunner.archiveFile(distro).delete()
                File(prootRunner.archiveFile(distro).parentFile, "${prootRunner.archiveFile(distro).name}.part").delete()
                File(prootRunner.archiveFile(distro).parentFile, "${prootRunner.archiveFile(distro).name}.meta").delete()
                prefsRepo.clearLinuxAndOpenCode()
            }
            prefsRepo.setSelectedDistro(distro)
            try {
                installCoordinator.executeLinuxInstallCore(distro, acquired)
                EnvironmentCoordinator.finishLinuxInstall(null)
                updateNotification("${distro.displayName} ${distro.versionLabel} ready")
            } catch (e: CancellationException) {
                EnvironmentCoordinator.finishLinuxInstall("Installation cancelled.")
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                EnvironmentCoordinator.appendLog("LINUX", "ERROR: $msg", isError = true)
                installCoordinator.markCurrentLinuxStageFailed(msg)
                EnvironmentCoordinator.finishLinuxInstall(msg)
                updateNotification("Linux installation failed")
            } finally {
                installStateMachine.releaseActiveJob(InstallPipeline.LINUX, distro, acquired.jobId)
                EnvironmentCoordinator.setActiveLinuxJobId(null)
            }
        }
    }

    private fun launchOpenCodeInstall(
        distro: LinuxDistro,
        forceClean: Boolean = false,
        allowUnverifiedInstall: Boolean = false,
    ) {
        if (!forceClean && installStateMachine.isJobActiveInProcess(InstallPipeline.OPENCODE, distro)) {
            EnvironmentCoordinator.appendLog(
                "OPENCODE",
                "Ignored duplicate Start request: OpenCode install job ${installStateMachine.activeJobId(InstallPipeline.OPENCODE, distro)} is already active.",
            )
            return
        }
        if (forceClean) {
            activeInstallJob?.cancel()
        }
        activeInstallDistro = distro
        activeInstallJob = serviceScope.launch {
            val acquired = installStateMachine.acquireOrResumeJob(
                pipeline = InstallPipeline.OPENCODE,
                distro = distro,
                forceClean = forceClean,
            )
            if (acquired.joinedExistingActiveJob) {
                EnvironmentCoordinator.appendLog("OPENCODE", "Joined active OpenCode install job ${acquired.jobId}.")
                return@launch
            }
            EnvironmentCoordinator.resetOpenCodeInstallState()
            EnvironmentCoordinator.setActiveOpenCodeJobId(acquired.jobId)
            EnvironmentCoordinator.updateReconciliationState(
                interruptedLinuxStage = EnvironmentCoordinator.sessionState.value.interruptedLinuxStage,
                interruptedOpenCodeStage = null,
                mismatchMessage = null,
            )
            if (forceClean) {
                stopOpenCodeServerInternal()
                val rootfs = prootRunner.rootfsDir(distro)
                File(rootfs, "root/.opencode").deleteRecursively()
                File(rootfs, "usr/local/bin/opencode").delete()
                prefsRepo.clearOpenCodeOnly()
            }
            try {
                installCoordinator.executeOpenCodeInstallCore(distro, allowUnverifiedInstall, acquired)
                EnvironmentCoordinator.finishOpenCodeInstall(null)
                updateNotification("OpenCode installed & running on 127.0.0.1:4096")
            } catch (e: CancellationException) {
                EnvironmentCoordinator.finishOpenCodeInstall("OpenCode installation cancelled.")
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                EnvironmentCoordinator.appendLog("OPENCODE", "ERROR: $msg", isError = true)
                installCoordinator.markCurrentOpenCodeStageFailed(msg)
                EnvironmentCoordinator.finishOpenCodeInstall(msg)
                updateNotification("OpenCode installation failed")
            } finally {
                installStateMachine.releaseActiveJob(InstallPipeline.OPENCODE, distro, acquired.jobId)
                EnvironmentCoordinator.setActiveOpenCodeJobId(null)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Loopback OpenCode Foreground Server (127.0.0.1:4096 + Basic Auth + Watchdog)
    // -------------------------------------------------------------------------
    private fun launchProcessDeathRecovery(fromNullStickyIntent: Boolean) {
        serviceScope.launch {
            if (isStartupInFlight || serverStartMutex.isLocked) {
                EnvironmentCoordinator.appendLog("RECOVERY", "Skipped recovery check: startup already in progress.")
                return@launch
            }
            val prefs = prefsRepo.getSnapshot()
            val password = prefsRepo.ensureServerPassword()
            val health = openCodeClient.checkHealth(password = password)
            val decision = LinuxEnvironmentManager.decideProcessDeathRecovery(
                desiredRunning = prefs.runtimeDesiredRunning,
                linuxInstalled = prefs.linuxInstalled,
                openCodeInstalled = prefs.openCodeInstalled,
                loopbackDaemonHealthy = health.healthy,
            )
            when (decision) {
                RecoveryDecision.ADOPT_EXISTING_DAEMON -> {
                    StartupDiagnosticsStore.beginStartupAttempt(
                        trigger = if (fromNullStickyIntent) "sticky_adopt" else "reconnect_adopt",
                        detail = prefs.selectedDistro.displayName,
                    )
                    StartupDiagnosticsStore.markStageOnce(
                        StartupStage.FIRST_HTTP_RESPONSE,
                        "HTTP ${health.httpCode} ${health.endpoint}",
                    )
                    StartupDiagnosticsStore.markStageOnce(
                        StartupStage.HEALTHY,
                        "Adopted existing daemon",
                    )
                    StartupDiagnosticsStore.markHealthCheckTimestamp()
                    val mem = StartupDiagnosticsStore.capturePostStartupMemory(applicationContext)
                    EnvironmentCoordinator.appendLog(
                        "RECOVERY",
                        "Adopted live OpenCode daemon on 127.0.0.1:${OpenCodeClient.DEFAULT_PORT} (${health.version ?: "healthy"}) after ${if (fromNullStickyIntent) "OS process restart" else "app reconnect"}.",
                    )
                    EnvironmentCoordinator.appendLog("MEMORY", mem.formatSummary())
                    EnvironmentCoordinator.updateRuntimeHealth {
                        it.copy(
                            isServiceRunning = true,
                            isServerAlive = true,
                            lifecyclePhase = OpenCodeLifecyclePhase.READY,
                            watchdogAttempts = 0,
                            serverStartedAtMs = if (it.serverStartedAtMs > 0L) it.serverStartedAtMs else System.currentTimeMillis(),
                            startupStartedAtMs = 0L,
                            startupStageLabel = "",
                            lastHttpCode = health.httpCode,
                            lastHealthBody = health.rawBody,
                            lastError = null,
                            lastStartupLogExcerpt = "",
                            recoveredAfterProcessDeath = true,
                        )
                    }
                    lastNotifiedUptimeMinute = -1L
                    updateNotification("OpenCode ready on 127.0.0.1:${OpenCodeClient.DEFAULT_PORT}")
                    startPeriodicHealthMonitor(prefs.selectedDistro, password)
                }
                RecoveryDecision.RESTART_DESIRED_DAEMON -> {
                    EnvironmentCoordinator.appendLog(
                        "RECOVERY",
                        "Recovering ${prefs.selectedDistro.displayName} + OpenCode runtime after process death…",
                    )
                    val ok = startOpenCodeServerAndVerify(
                        distro = prefs.selectedDistro,
                        timeoutMs = OpenCodeManagerEngine.DEFAULT_STARTUP_TIMEOUT_MS,
                        trigger = if (fromNullStickyIntent) "sticky_recovery" else "reconnect_recovery",
                    )
                    if (ok) {
                        EnvironmentCoordinator.updateRuntimeHealth { it.copy(recoveredAfterProcessDeath = true) }
                    }
                }
                RecoveryDecision.STAY_STOPPED -> {
                    if (fromNullStickyIntent) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
    }

    private fun isInstallOrMaintenanceActive(): Boolean {
        val session = EnvironmentCoordinator.sessionState.value
        return !EnvironmentCoordinator.runtimeHealthFlow.value.activeMaintenanceTask.isNullOrBlank() ||
            session.isLinuxInstalling ||
            session.isOpenCodeInstalling
    }

    private fun launchRestartOpenCodeServer(distro: LinuxDistro) {
        serviceScope.launch {
            if (isInstallOrMaintenanceActive()) {
                EnvironmentCoordinator.appendLog(
                    "LIFECYCLE",
                    "Ignored restart request while another install or maintenance task is active.",
                )
                return@launch
            }
            val phase = EnvironmentCoordinator.runtimeHealthFlow.value.lifecyclePhase
            if (!OpenCodeManagerEngine.canManualRestartOrRepair(
                    lifecyclePhase = phase,
                    isStartupInFlight = isStartupInFlight || serverStartMutex.isLocked,
                )
            ) {
                EnvironmentCoordinator.appendLog(
                    "LIFECYCLE",
                    "Ignored restart request while OpenCode startup is still in progress.",
                )
                return@launch
            }
            EnvironmentCoordinator.updateRuntimeHealth {
                it.copy(
                    activeMaintenanceTask = "Restarting OpenCode…",
                    lifecyclePhase = OpenCodeLifecyclePhase.STARTING,
                    startupStartedAtMs = System.currentTimeMillis(),
                    startupStageLabel = "Restarting server",
                    watchdogAttempts = 0,
                )
            }
            EnvironmentCoordinator.appendLog("LIFECYCLE", "Restarting ${distro.displayName} OpenCode server…")
            stopOpenCodeServerInternal(setStoppedPhase = false)
            delay(400L)
            try {
                startOpenCodeServerAndVerify(
                    distro = distro,
                    timeoutMs = OpenCodeManagerEngine.DEFAULT_STARTUP_TIMEOUT_MS,
                    trigger = "manual_restart",
                )
            } finally {
                EnvironmentCoordinator.updateRuntimeHealth { it.copy(activeMaintenanceTask = null) }
            }
        }
    }

    private fun launchOpenCodeServer(distro: LinuxDistro, isAutoStart: Boolean = false) {
        serviceScope.launch {
            if (isInstallOrMaintenanceActive()) {
                EnvironmentCoordinator.appendLog(
                    "SERVER",
                    "Start skipped: an install or maintenance task is currently active.",
                )
                return@launch
            }
            if (!com.infinitycode.engine.DevicePreflightChecker.currentArch().isOpenCodeSupported) {
                // No 32-bit ARM OpenCode build exists; never spawn (or retry-loop) the server here.
                EnvironmentCoordinator.appendLog(
                    "SERVER",
                    "Linux-only mode: OpenCode is unavailable on 32-bit ARM devices (no armv7 build is published); Linux terminal/editor remain available.",
                )
                EnvironmentCoordinator.updateRuntimeHealth {
                    it.copy(
                        isServerAlive = false,
                        lifecyclePhase = OpenCodeLifecyclePhase.STOPPED,
                        lastError = null,
                    )
                }
                return@launch
            }
            val prefs = prefsRepo.getSnapshot()
            if (isAutoStart && (!prefs.linuxInstalled || !prefs.openCodeInstalled)) {
                EnvironmentCoordinator.appendLog("SERVER", "Auto-start skipped: Linux or OpenCode is not installed yet.")
                return@launch
            }
            if (isStartupInFlight || serverStartMutex.isLocked) {
                EnvironmentCoordinator.appendLog("SERVER", "Start skipped: OpenCode startup already in progress.")
                return@launch
            }
            val currentHealth = EnvironmentCoordinator.runtimeHealthFlow.value
            if (isAutoStart && currentHealth.isServerAlive && serverProcess?.isAlive == true) {
                return@launch
            }
            if (isAutoStart) {
                EnvironmentCoordinator.appendLog("SERVER", "Auto-starting OpenCode in foreground service for ${distro.displayName}…")
            }
            prefsRepo.setRuntimeDesiredRunning(true)
            startOpenCodeServerAndVerify(
                distro = distro,
                timeoutMs = OpenCodeManagerEngine.DEFAULT_STARTUP_TIMEOUT_MS,
                trigger = if (isAutoStart) "auto_start" else "manual_start",
            )
        }
    }

    /**
     * Mutex-guarded startup that:
     * 1. Prevents duplicate servers by probing `127.0.0.1:4096` and adopting an existing healthy daemon.
     * 2. Spawns `opencode serve --hostname 127.0.0.1 --port 4096` with Basic Auth if none is running.
     * 3. Polls real `/api/info` / `/global/health` with backoff (1s, 2s, 3s...) up to 180s while alive.
     * 4. Records timeline stages, post-startup memory, and real failure excerpts into diagnostics.
     */
    private suspend fun startOpenCodeServerAndVerify(
        distro: LinuxDistro,
        timeoutMs: Long = OpenCodeManagerEngine.DEFAULT_STARTUP_TIMEOUT_MS,
        trigger: String = "server_start",
    ): Boolean = serverStartMutex.withLock {
        healthMonitorJob?.cancel()
        healthMonitorJob = null
        StartupDiagnosticsStore.beginStartupAttempt(trigger = trigger, detail = distro.displayName)

        val password = prefsRepo.ensureServerPassword()
        val existingHealth = openCodeClient.checkHealth(password = password)
        if (existingHealth.healthy) {
            StartupDiagnosticsStore.markStageOnce(
                StartupStage.FIRST_HTTP_RESPONSE,
                "HTTP ${existingHealth.httpCode} ${existingHealth.endpoint}",
            )
            StartupDiagnosticsStore.markStageOnce(
                StartupStage.HEALTHY,
                "Adopted existing OpenCode server",
            )
            StartupDiagnosticsStore.markHealthCheckTimestamp()
            val mem = StartupDiagnosticsStore.capturePostStartupMemory(applicationContext)
            EnvironmentCoordinator.appendLog(
                "SERVER",
                "Adopted healthy OpenCode server on 127.0.0.1:${OpenCodeClient.DEFAULT_PORT} (v${existingHealth.version ?: "?"}) — no duplicate started.",
            )
            EnvironmentCoordinator.appendLog("MEMORY", mem.formatSummary())
            EnvironmentCoordinator.flushLogsNow()
            EnvironmentCoordinator.updateRuntimeHealth {
                it.copy(
                    isServiceRunning = true,
                    isServerAlive = true,
                    lifecyclePhase = OpenCodeLifecyclePhase.READY,
                    watchdogAttempts = 0,
                    serverStartedAtMs = if (it.serverStartedAtMs > 0L) it.serverStartedAtMs else System.currentTimeMillis(),
                    startupStartedAtMs = 0L,
                    startupStageLabel = "",
                    lastHttpCode = existingHealth.httpCode,
                    lastHealthBody = existingHealth.rawBody,
                    lastError = null,
                    lastStartupLogExcerpt = "",
                )
            }
            lastNotifiedUptimeMinute = -1L
            updateNotification("OpenCode ready on 127.0.0.1:${OpenCodeClient.DEFAULT_PORT}")
            startPeriodicHealthMonitor(distro, password)
            return@withLock true
        }

        isStartupInFlight = true
        val startWall = System.currentTimeMillis()
        EnvironmentCoordinator.updateRuntimeHealth {
            it.copy(
                isServiceRunning = true,
                isServerAlive = false,
                lifecyclePhase = if (it.lifecyclePhase == OpenCodeLifecyclePhase.RECOVERING) {
                    OpenCodeLifecyclePhase.RECOVERING
                } else {
                    OpenCodeLifecyclePhase.STARTING
                },
                startupStartedAtMs = if (it.startupStartedAtMs > 0L) it.startupStartedAtMs else startWall,
                startupStageLabel = "Preparing PRoot & config",
                lastError = null,
            )
        }
        updateNotification("Starting OpenCode on 127.0.0.1:${OpenCodeClient.DEFAULT_PORT}…")

        return@withLock try {
            startOpenCodeServerProcess(distro)
            EnvironmentCoordinator.updateRuntimeHealth {
                it.copy(startupStageLabel = "Waiting for HTTP 127.0.0.1:${OpenCodeClient.DEFAULT_PORT}")
            }

            val waitResult = OpenCodeManagerEngine.awaitServerHealthWithBackoff(
                timeoutMs = timeoutMs,
                isProcessAlive = { serverProcess?.isAlive == true },
                checkHealth = { openCodeClient.checkHealth(password = password) },
                onFirstHttpResponse = { resp ->
                    StartupDiagnosticsStore.markStageOnce(
                        StartupStage.FIRST_HTTP_RESPONSE,
                        "HTTP ${resp.httpCode} ${resp.endpoint}",
                    )
                    EnvironmentCoordinator.updateRuntimeHealth {
                        it.copy(startupStageLabel = "Initializing OpenCode API")
                    }
                },
            )
            val health = waitResult.lastHealth
            if (waitResult.healthy && health != null) {
                StartupDiagnosticsStore.markStageOnce(
                    StartupStage.HEALTHY,
                    "HTTP ${health.httpCode} ${health.endpoint} in ${waitResult.waitedMs}ms (${waitResult.attemptsUsed} probes)",
                )
                StartupDiagnosticsStore.markHealthCheckTimestamp()
                val mem = StartupDiagnosticsStore.capturePostStartupMemory(applicationContext)
                EnvironmentCoordinator.appendLog(
                    "HEALTH",
                    "OpenCode READY on 127.0.0.1:${OpenCodeClient.DEFAULT_PORT}${health.endpoint} (HTTP ${health.httpCode}, v${health.version ?: "?"}, ${waitResult.waitedMs / 1000}s)",
                )
                EnvironmentCoordinator.appendLog("MEMORY", mem.formatSummary())
                EnvironmentCoordinator.flushLogsNow()
                EnvironmentCoordinator.updateRuntimeHealth {
                    it.copy(
                        isServiceRunning = true,
                        isServerAlive = true,
                        lifecyclePhase = OpenCodeLifecyclePhase.READY,
                        watchdogAttempts = 0,
                        startupStartedAtMs = 0L,
                        startupStageLabel = "",
                        lastHttpCode = health.httpCode,
                        lastHealthBody = health.rawBody,
                        lastError = null,
                        lastStartupLogExcerpt = "",
                    )
                }
                lastNotifiedUptimeMinute = -1L
                updateNotification("OpenCode ready on 127.0.0.1:${OpenCodeClient.DEFAULT_PORT}")
                startPeriodicHealthMonitor(distro, password)
                true
            } else {
                val err = if (waitResult.exitedPrematurely) {
                    "OpenCode process exited during startup (${health?.error ?: "check logs"})."
                } else {
                    health?.error ?: "OpenCode did not pass health check within ${timeoutMs / 1000}s."
                }
                StartupDiagnosticsStore.markStageOnce(StartupStage.FAILED, err)
                val mem = StartupDiagnosticsStore.capturePostStartupMemory(applicationContext)
                EnvironmentCoordinator.appendLog("SERVER", "Startup health check failed: $err", isError = true)
                EnvironmentCoordinator.appendLog("MEMORY", "Post-failure memory: ${mem.formatSummary()}")
                EnvironmentCoordinator.flushLogsNow()
                val excerpt = EnvironmentCoordinator.getRecentServerLogExcerpt(8)
                EnvironmentCoordinator.updateRuntimeHealth {
                    it.copy(
                        isServerAlive = false,
                        lifecyclePhase = OpenCodeLifecyclePhase.FAILED,
                        startupStartedAtMs = 0L,
                        startupStageLabel = "",
                        lastHttpCode = health?.httpCode,
                        lastError = err,
                        lastStartupLogExcerpt = excerpt,
                    )
                }
                updateNotification("OpenCode failed to start — tap to retry or repair")
                false
            }
        } catch (t: Throwable) {
            val msg = t.message ?: t.javaClass.simpleName
            StartupDiagnosticsStore.markStageOnce(StartupStage.FAILED, msg)
            EnvironmentCoordinator.appendLog("SERVER", "Failed to start OpenCode server: $msg", isError = true)
            EnvironmentCoordinator.flushLogsNow()
            val excerpt = EnvironmentCoordinator.getRecentServerLogExcerpt(8)
            EnvironmentCoordinator.updateRuntimeHealth {
                it.copy(
                    isServerAlive = false,
                    lifecyclePhase = OpenCodeLifecyclePhase.FAILED,
                    startupStartedAtMs = 0L,
                    startupStageLabel = "",
                    lastError = msg,
                    lastStartupLogExcerpt = excerpt,
                )
            }
            updateNotification("OpenCode failed to start — tap to retry or repair")
            false
        } finally {
            isStartupInFlight = false
        }
    }

    private suspend fun startOpenCodeServerProcess(distro: LinuxDistro) {
        prefsRepo.ensureBundledAgentsSeeded()
        val prefs = prefsRepo.getSnapshot()
        val password = prefsRepo.ensureServerPassword()
        prefsRepo.setRuntimeDesiredRunning(true)
        val rootfs = prootRunner.rootfsDir(distro)
        if (rootfs.exists()) {
            val dnsSynced = runCatching { prootRunner.syncGuestDns(distro) }.getOrDefault(false)
            if (dnsSynced) {
                EnvironmentCoordinator.appendLog(
                    "ENV",
                    "Synced guest /etc/resolv.conf with active network DNS (${prootRunner.readActiveNetworkDnsServers().joinToString(", ")})",
                )
            }
            val db = InfinityDatabase.getInstance(applicationContext)
            val providerRepo = ProviderRepository(db.providerDao())
            val allMcpServers = db.mcpServerDao().getAll()
            openCodeClient.writeOpenCodeConfig(
                rootfsDir = rootfs,
                providers = providerRepo.getAll(),
                customAgents = prefs.customAgents,
            ).onFailure { t ->
                EnvironmentCoordinator.appendLog(
                    "CONFIG",
                    "Could not update opencode.json: ${t.message ?: t.javaClass.simpleName}",
                    isError = true,
                )
            }
            McpConfigSync.sync(
                repository = OpenCodeMcpRepository(OpenCodeConfigPaths.defaultConfig(rootfs)),
                servers = allMcpServers,
            ).onFailure { t ->
                EnvironmentCoordinator.appendLog(
                    "MCP",
                    "Could not sync MCP servers to opencode.json: ${t.message ?: t.javaClass.simpleName}",
                    isError = true,
                )
            }
        }
        if (serverProcess?.isAlive == true) {
            EnvironmentCoordinator.appendLog("SERVER", "OpenCode server process is already running.")
            return
        }
        val mergedEnv = prefs.customEnvVars + mapOf(
            "OPENCODE_SERVER_USERNAME" to OpenCodeClient.DEFAULT_USERNAME,
            "OPENCODE_SERVER_PASSWORD" to password,
            "OPENCODE_PASSWORD" to password,
        )
        val pb = prootRunner.buildProcessBuilder(
            distro = distro,
            guestCommand = listOf(
                "/root/.opencode/bin/opencode",
                "serve",
                "--hostname", OpenCodeClient.LOOPBACK_HOST,
                "--port", OpenCodeClient.DEFAULT_PORT.toString(),
            ),
            extraEnv = mergedEnv,
        )
        StartupDiagnosticsStore.markStageOnce(
            StartupStage.PROOT_READY,
            "${distro.displayName} rootfs & config ready",
        )
        EnvironmentCoordinator.updateRuntimeHealth {
            it.copy(startupStageLabel = "Spawning OpenCode")
        }

        val process = pb.start()
        serverProcess = process
        resolveServerPid(process)?.let(::writeServerPid)
        val startedAt = System.currentTimeMillis()
        StartupDiagnosticsStore.markStageOnce(
            StartupStage.PROCESS_SPAWNED,
            "Spawned opencode serve (${distro.displayName})",
        )
        EnvironmentCoordinator.appendLog(
            "SERVER",
            "Started opencode serve on 127.0.0.1:${OpenCodeClient.DEFAULT_PORT} (Basic Auth enabled, ${prefs.customEnvVars.size} custom env vars)",
        )
        EnvironmentCoordinator.updateRuntimeHealth {
            it.copy(
                isServiceRunning = true,
                serverStartedAtMs = startedAt,
                startupStageLabel = "Waiting for stdout",
                lastError = null,
            )
        }

        serverJob?.cancel()
        serverJob = serviceScope.launch {
            var sawFirstStdoutLine = false
            try {
                BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                    var line: String? = null
                    while (isActive && reader.readLine().also { line = it } != null) {
                        val currentLine = line ?: continue
                        if (!sawFirstStdoutLine && currentLine.isNotBlank()) {
                            sawFirstStdoutLine = true
                            StartupDiagnosticsStore.markStageOnce(StartupStage.FIRST_STDOUT_LINE, currentLine.take(140))
                            EnvironmentCoordinator.updateRuntimeHealth { state ->
                                if (state.lifecyclePhase == OpenCodeLifecyclePhase.STARTING ||
                                    state.lifecyclePhase == OpenCodeLifecyclePhase.RECOVERING
                                ) {
                                    state.copy(startupStageLabel = "Starting HTTP server")
                                } else state
                            }
                        }
                        EnvironmentCoordinator.appendLog("OPENCODE-SRV", currentLine)
                    }
                }
                val code = process.waitFor()
                EnvironmentCoordinator.appendLog("SERVER", "OpenCode server exited with code $code", isError = code != 0)
            } catch (_: CancellationException) {
                // Normal shutdown
            } catch (t: Throwable) {
                EnvironmentCoordinator.appendLog("SERVER", "Server stream closed: ${t.message}")
            } finally {
                val stillDesired = runCatching { prefsRepo.getSnapshot().runtimeDesiredRunning }.getOrDefault(false)
                if (!stillDesired) {
                    EnvironmentCoordinator.updateRuntimeHealth {
                        it.copy(
                            isServerAlive = false,
                            lifecyclePhase = OpenCodeLifecyclePhase.STOPPED,
                            startupStartedAtMs = 0L,
                            startupStageLabel = "",
                        )
                    }
                }
            }
        }
    }

    /**
     * Watchdog health monitor:
     * - Probes `127.0.0.1:4096` every 10 seconds while desired running and never interferes mid-startup.
     * - If health check fails after READY, automatically runs up to 3 restart attempts using the
     *   full 180s backoff probe window so slow restarts are never killed prematurely.
     */
    private fun startPeriodicHealthMonitor(distro: LinuxDistro, password: String) {
        healthMonitorJob?.cancel()
        healthMonitorJob = serviceScope.launch {
            while (isActive) {
                delay(10_000L)
                val prefs = prefsRepo.getSnapshot()
                if (!prefs.runtimeDesiredRunning) break

                val currentPhase = EnvironmentCoordinator.runtimeHealthFlow.value.lifecyclePhase
                if (!OpenCodeManagerEngine.canWatchdogIntervene(
                        lifecyclePhase = currentPhase,
                        isStartupInFlight = isStartupInFlight || serverStartMutex.isLocked,
                    )
                ) {
                    continue
                }

                val res = openCodeClient.checkHealth(password = password)
                StartupDiagnosticsStore.markHealthCheckTimestamp()
                if (res.healthy) {
                    EnvironmentCoordinator.updateRuntimeHealth {
                        it.copy(
                            isServiceRunning = true,
                            isServerAlive = true,
                            lifecyclePhase = OpenCodeLifecyclePhase.READY,
                            watchdogAttempts = 0,
                            startupStartedAtMs = 0L,
                            startupStageLabel = "",
                            lastHttpCode = res.httpCode,
                            lastHealthBody = res.rawBody,
                            lastError = null,
                        )
                    }
                    val startedAt = EnvironmentCoordinator.runtimeHealthFlow.value.serverStartedAtMs
                    val elapsedMin = if (startedAt > 0L) (System.currentTimeMillis() - startedAt) / 60_000L else 0L
                    if (elapsedMin != lastNotifiedUptimeMinute) {
                        lastNotifiedUptimeMinute = elapsedMin
                        updateNotification("OpenCode ready on 127.0.0.1:${OpenCodeClient.DEFAULT_PORT} (${elapsedMin}m uptime)")
                    }
                    continue
                }

                if (isStartupInFlight || serverStartMutex.isLocked) {
                    continue
                }

                // Health check failed while READY & desired running -> engage Watchdog with 3-try backoff!
                EnvironmentCoordinator.appendLog(
                    "WATCHDOG",
                    "Health check failed (${res.error ?: "unreachable"}). Starting automatic recovery (up to ${OpenCodeManagerEngine.MAX_WATCHDOG_ATTEMPTS} retries)…",
                    isError = true,
                )
                val outcome = OpenCodeManagerEngine.runWatchdogRecovery(
                    onAttemptStart = { attempt, maxAttempts, waitMs ->
                        EnvironmentCoordinator.appendLog(
                            "WATCHDOG",
                            "Restart attempt $attempt/$maxAttempts in ${waitMs / 1000}s…",
                        )
                        EnvironmentCoordinator.updateRuntimeHealth {
                            it.copy(
                                isServerAlive = false,
                                lifecyclePhase = OpenCodeLifecyclePhase.RECOVERING,
                                startupStartedAtMs = System.currentTimeMillis(),
                                startupStageLabel = "Watchdog attempt $attempt/$maxAttempts",
                                watchdogAttempts = attempt,
                                maxWatchdogAttempts = maxAttempts,
                                lastError = "Recovering OpenCode ($attempt/$maxAttempts)…",
                            )
                        }
                        updateNotification("Recovering OpenCode (attempt $attempt/$maxAttempts)…")
                    },
                    restartAndProbe = { attempt ->
                        if (!prefsRepo.getSnapshot().runtimeDesiredRunning) {
                            return@runWatchdogRecovery false to "Stopped by user"
                        }
                        // Hold the same start mutex as manual/auto startup for the whole
                        // kill + respawn + probe. Checking isLocked and then spawning
                        // without the lock raced a concurrent manual start: both could
                        // spawn servers, or the watchdog could kill the process the
                        // manual start had just launched. tryLock (not withLock) keeps
                        // the old semantics: if a startup is already running, this
                        // attempt reports it instead of queueing behind it and then
                        // restarting the freshly started server.
                        if (!serverStartMutex.tryLock()) {
                            return@runWatchdogRecovery false to "Startup already running"
                        }
                        try {
                            if (isStartupInFlight) {
                                return@runWatchdogRecovery false to "Startup already running"
                            }
                            serverJob?.cancel()
                            serverProcess?.destroyForcibly()
                            serverProcess = null
                            startOpenCodeServerProcess(distro)
                            val waitRes = OpenCodeManagerEngine.awaitServerHealthWithBackoff(
                                timeoutMs = OpenCodeManagerEngine.DEFAULT_STARTUP_TIMEOUT_MS,
                                isProcessAlive = { serverProcess?.isAlive == true },
                                checkHealth = { openCodeClient.checkHealth(password = password) },
                                onFirstHttpResponse = { resp ->
                                    StartupDiagnosticsStore.markStageOnce(
                                        StartupStage.FIRST_HTTP_RESPONSE,
                                        "HTTP ${resp.httpCode} ${resp.endpoint}",
                                    )
                                },
                            )
                            if (waitRes.healthy) {
                                EnvironmentCoordinator.appendLog("WATCHDOG", "Recovered OpenCode on attempt $attempt.")
                                true to null
                            } else {
                                false to (waitRes.lastHealth?.error ?: "Unhealthy after restart attempt $attempt")
                            }
                        } finally {
                            serverStartMutex.unlock()
                        }
                    },
                )

                if (outcome.recovered) {
                    val fresh = openCodeClient.checkHealth(password = password)
                    StartupDiagnosticsStore.markHealthCheckTimestamp()
                    val mem = StartupDiagnosticsStore.capturePostStartupMemory(applicationContext)
                    EnvironmentCoordinator.appendLog("MEMORY", "Post-recovery memory: ${mem.formatSummary()}")
                    EnvironmentCoordinator.updateRuntimeHealth {
                        it.copy(
                            isServiceRunning = true,
                            isServerAlive = true,
                            lifecyclePhase = OpenCodeLifecyclePhase.READY,
                            watchdogAttempts = 0,
                            startupStartedAtMs = 0L,
                            startupStageLabel = "",
                            lastHttpCode = fresh.httpCode,
                            lastHealthBody = fresh.rawBody,
                            lastError = null,
                            lastStartupLogExcerpt = "",
                        )
                    }
                    lastNotifiedUptimeMinute = -1L
                    updateNotification("OpenCode recovered on 127.0.0.1:${OpenCodeClient.DEFAULT_PORT}")
                } else {
                    val excerpt = EnvironmentCoordinator.getRecentServerLogExcerpt(8)
                    val finalErr = outcome.lastError ?: "OpenCode failed after ${outcome.attemptsUsed} automatic retries."
                    EnvironmentCoordinator.appendLog("WATCHDOG", "Recovery exhausted: $finalErr", isError = true)
                    EnvironmentCoordinator.flushLogsNow()
                    EnvironmentCoordinator.updateRuntimeHealth {
                        it.copy(
                            isServerAlive = false,
                            lifecyclePhase = OpenCodeLifecyclePhase.FAILED,
                            watchdogAttempts = outcome.attemptsUsed,
                            startupStartedAtMs = 0L,
                            startupStageLabel = "",
                            lastError = finalErr,
                            lastStartupLogExcerpt = excerpt,
                        )
                    }
                    updateNotification("OpenCode failed after ${outcome.attemptsUsed} retries — tap to repair")
                    break
                }
            }
        }
    }

    private fun performSingleHealthCheck() {
        serviceScope.launch { performSingleHealthCheckInternal() }
    }

    private suspend fun performSingleHealthCheckInternal() {
        val password = prefsRepo.ensureServerPassword()
        val res = openCodeClient.checkHealth(password = password)
        StartupDiagnosticsStore.markHealthCheckTimestamp()
        EnvironmentCoordinator.appendLog(
            "HEALTH",
            if (res.healthy) "HTTP ${res.httpCode} ${res.rawBody}" else "Health check failed: ${res.error}",
            isError = !res.healthy,
        )
        EnvironmentCoordinator.updateRuntimeHealth {
            it.copy(
                isServerAlive = res.healthy,
                lifecyclePhase = when {
                    res.healthy -> OpenCodeLifecyclePhase.READY
                    it.lifecyclePhase == OpenCodeLifecyclePhase.STOPPED -> OpenCodeLifecyclePhase.STOPPED
                    it.lifecyclePhase == OpenCodeLifecyclePhase.STARTING ||
                        it.lifecyclePhase == OpenCodeLifecyclePhase.RECOVERING -> it.lifecyclePhase
                    else -> OpenCodeLifecyclePhase.FAILED
                },
                lastHttpCode = res.httpCode,
                lastHealthBody = res.rawBody,
                lastError = res.error,
                lastStartupLogExcerpt = if (res.healthy) "" else EnvironmentCoordinator.getRecentServerLogExcerpt(8),
            )
        }
    }

    private fun stopOpenCodeServer() {
        serviceScope.launch {
            prefsRepo.setRuntimeDesiredRunning(false)
            stopOpenCodeServerInternal(setStoppedPhase = true)
            EnvironmentCoordinator.appendLog("LIFECYCLE", "Linux/OpenCode runtime stopped by user.")
            updateNotification("OpenCode server stopped")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun stopOpenCodeServerInternal(setStoppedPhase: Boolean = true) {
        healthMonitorJob?.cancel()
        healthMonitorJob = null
        serverJob?.cancel()
        serverJob = null
        val pid = resolveServerPid(serverProcess) ?: readServerPid()
        runCatching { serverProcess?.destroyForcibly() }
        serverProcess = null
        if (pid != null && pid > 0) ProcessTreeKiller.killTree(pid, graceMs = 0L)
        clearServerPid()
        lastNotifiedUptimeMinute = -1L
        EnvironmentCoordinator.updateRuntimeHealth {
            it.copy(
                isServerAlive = false,
                serverStartedAtMs = 0L,
                startupStartedAtMs = if (setStoppedPhase) 0L else it.startupStartedAtMs,
                startupStageLabel = if (setStoppedPhase) "" else it.startupStageLabel,
                lifecyclePhase = if (setStoppedPhase) OpenCodeLifecyclePhase.STOPPED else it.lifecyclePhase,
            )
        }
    }

    // -------------------------------------------------------------------------
    // OpenCode Update & Non-Destructive Repair (Preserves Linux & Projects)
    // -------------------------------------------------------------------------

    private fun launchUpdateOpenCode(
        distro: LinuxDistro,
        allowUnverifiedInstall: Boolean = false,
    ) {
        serviceScope.launch {
            val currentSession = EnvironmentCoordinator.sessionState.value
            if (
                !EnvironmentCoordinator.runtimeHealthFlow.value.activeMaintenanceTask.isNullOrBlank() ||
                currentSession.isLinuxInstalling ||
                currentSession.isOpenCodeInstalling
            ) {
                EnvironmentCoordinator.appendLog("OPENCODE-UPD", "Ignored update request while another install or maintenance task is active.")
                return@launch
            }
            if (!com.infinitycode.engine.DevicePreflightChecker.currentArch().isOpenCodeSupported) {
                EnvironmentCoordinator.appendLog(
                    "OPENCODE-UPD",
                    "OpenCode cannot be installed on 32-bit ARM: no armv7 build is published. Linux terminal/editor remain available.",
                    isError = true,
                )
                return@launch
            }
            EnvironmentCoordinator.updateRuntimeHealth {
                it.copy(
                    activeMaintenanceTask = if (allowUnverifiedInstall) {
                        "Installing OpenCode (user-confirmed unverified)…"
                    } else {
                        "Checking and verifying the latest stable OpenCode release…"
                    },
                )
            }
            try {
                val rootfs = prootRunner.rootfsDir(distro)
                if (!rootfs.exists()) throw IOException("Linux rootfs is missing.")

                val archRes = prootRunner.runCommand(distro, listOf("/bin/sh", "-c", "uname -m"))
                val guestArch = archRes.output.trim()
                val openCodeArch = when (guestArch) {
                    "aarch64", "arm64" -> "arm64"
                    "x86_64", "amd64" -> "x64"
                    else -> throw IOException("Unsupported architecture: $guestArch")
                }
                val compatRes = prootRunner.runCommand(
                    distro,
                    listOf("/bin/sh", "-c", "if [ -f /etc/alpine-release ]; then echo musl; else echo glibc; fi"),
                )
                val libc = compatRes.output.trim().ifBlank { "glibc" }

                if (allowUnverifiedInstall) {
                    EnvironmentCoordinator.appendLog(
                        "OPENCODE",
                        "WARNING: User explicitly confirmed unverified OpenCode install script.",
                    )
                    stopOpenCodeServerInternal(setStoppedPhase = false)
                    val res = prootRunner.runCommand(
                        distro = distro,
                        guestCommand = listOf(
                            "/bin/bash",
                            "-c",
                            "curl -fsSL https://opencode.ai/v2/install | bash && ln -sf /root/.opencode/bin/opencode /usr/local/bin/opencode",
                        ),
                        timeoutSeconds = 240L,
                        onLine = { EnvironmentCoordinator.appendLog("OPENCODE-UPD", it) },
                    )
                    if (res.exitCode != 0) throw IOException("Update install failed (exit ${res.exitCode}): ${res.output.takeLast(240)}")
                } else {
                    // Verified archive stays in host-private cache and is installed
                    // host-side; guest /tmp is guest-writable and must never hold the
                    // archive between checksum verification and extraction.
                    val (_, archive) = installCoordinator.downloadAndVerifyLatestOpenCodeArchive(
                        openCodeArch = openCodeArch,
                        libc = libc,
                        onProgress = { },
                        onLog = { EnvironmentCoordinator.appendLog("OPENCODE-UPD", it) },
                    )
                    stopOpenCodeServerInternal(setStoppedPhase = false)
                    installCoordinator.installVerifiedOpenCodeArchive(
                        archiveFile = archive,
                        rootfs = rootfs,
                        onLog = { EnvironmentCoordinator.appendLog("OPENCODE-UPD", it) },
                    )
                    val linkRes = prootRunner.runCommand(
                        distro = distro,
                        guestCommand = listOf(
                            "/bin/sh",
                            "-c",
                            "ln -sf /root/.opencode/bin/opencode /usr/local/bin/opencode",
                        ),
                        timeoutSeconds = 60L,
                        onLine = { EnvironmentCoordinator.appendLog("OPENCODE-UPD", it) },
                    )
                    if (linkRes.exitCode != 0) throw IOException("Update install failed (exit ${linkRes.exitCode}): ${linkRes.output.takeLast(240)}")
                }

                val verRes = prootRunner.runCommand(distro, listOf("/bin/sh", "-c", "/root/.opencode/bin/opencode --version"))
                val newVersion = verRes.output.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                if (newVersion.isNotBlank()) {
                    prefsRepo.markOpenCodeInstalled(newVersion)
                    EnvironmentCoordinator.appendLog("OPENCODE", "Updated OpenCode to $newVersion (Linux & projects untouched).")
                }
                startOpenCodeServerAndVerify(distro)
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                EnvironmentCoordinator.appendLog("OPENCODE", "Update failed: $msg", isError = true)
                EnvironmentCoordinator.updateRuntimeHealth {
                    it.copy(lastError = msg, lastStartupLogExcerpt = EnvironmentCoordinator.getRecentServerLogExcerpt(8))
                }
            } finally {
                EnvironmentCoordinator.updateRuntimeHealth { it.copy(activeMaintenanceTask = null) }
            }
        }
    }

    private fun launchRepairOpenCode(distro: LinuxDistro) {
        serviceScope.launch {
            val currentSession = EnvironmentCoordinator.sessionState.value
            if (
                !EnvironmentCoordinator.runtimeHealthFlow.value.activeMaintenanceTask.isNullOrBlank() ||
                currentSession.isLinuxInstalling ||
                currentSession.isOpenCodeInstalling
            ) {
                EnvironmentCoordinator.appendLog("REPAIR-OC", "Ignored repair request while another install or maintenance task is active.")
                return@launch
            }
            val phase = EnvironmentCoordinator.runtimeHealthFlow.value.lifecyclePhase
            if (!OpenCodeManagerEngine.canManualRestartOrRepair(
                    lifecyclePhase = phase,
                    isStartupInFlight = isStartupInFlight || serverStartMutex.isLocked,
                )
            ) {
                EnvironmentCoordinator.appendLog(
                    "REPAIR-OC",
                    "Ignored repair request while OpenCode startup is still in progress.",
                )
                return@launch
            }
            EnvironmentCoordinator.updateRuntimeHealth {
                it.copy(
                    activeMaintenanceTask = "Repairing OpenCode…",
                    lifecyclePhase = OpenCodeLifecyclePhase.STARTING,
                    startupStartedAtMs = System.currentTimeMillis(),
                    startupStageLabel = "Repairing OpenCode",
                )
            }
            try {
                stopOpenCodeServerInternal(setStoppedPhase = false)
                val report = OpenCodeManagerEngine.repairOpenCodeFilesystemOnly(
                    filesDir = applicationContext.filesDir,
                    distro = distro,
                )
                report.actionsPerformed.forEach { EnvironmentCoordinator.appendLog("REPAIR-OC", it) }

                val linkRes = prootRunner.runCommand(
                    distro = distro,
                    guestCommand = listOf(
                        "/bin/sh",
                        "-c",
                        "ln -sf /root/.opencode/bin/opencode /usr/local/bin/opencode && /root/.opencode/bin/opencode --version",
                    ),
                    timeoutSeconds = 45L,
                    onLine = { EnvironmentCoordinator.appendLog("REPAIR-OC", it) },
                )
                if (linkRes.exitCode != 0) {
                    throw IOException("OpenCode executable verification failed (exit ${linkRes.exitCode}): ${linkRes.output.takeLast(200)}")
                }
                val ver = linkRes.output.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                if (ver.isNotBlank()) prefsRepo.markOpenCodeInstalled(ver)

                EnvironmentCoordinator.appendLog("REPAIR-OC", "OpenCode verified ($ver); restarting loopback server…")
                startOpenCodeServerAndVerify(distro)
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                EnvironmentCoordinator.appendLog("REPAIR-OC", "OpenCode repair failed: $msg", isError = true)
                EnvironmentCoordinator.updateRuntimeHealth {
                    it.copy(
                        isServerAlive = false,
                        lifecyclePhase = OpenCodeLifecyclePhase.FAILED,
                        lastError = msg,
                        lastStartupLogExcerpt = EnvironmentCoordinator.getRecentServerLogExcerpt(8),
                    )
                }
            } finally {
                EnvironmentCoordinator.updateRuntimeHealth { it.copy(activeMaintenanceTask = null) }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Repair, Package Update & Uninstall Helpers
    // -------------------------------------------------------------------------

    private fun launchRepairLinux(distro: LinuxDistro) {
        serviceScope.launch {
            if (isInstallOrMaintenanceActive()) {
                EnvironmentCoordinator.appendLog("REPAIR", "Ignored repair request while another install or maintenance task is active.")
                return@launch
            }
            EnvironmentCoordinator.updateRuntimeHealth { it.copy(activeMaintenanceTask = "Repairing ${distro.displayName}…") }
            try {
                val outcome = LinuxEnvironmentManager.repairRootfsInPlace(
                    filesDir = applicationContext.filesDir,
                    cacheDir = applicationContext.cacheDir,
                    distro = distro,
                )
                outcome.actionsPerformed.forEach {
                    EnvironmentCoordinator.appendLog("REPAIR", it)
                }
                EnvironmentCoordinator.appendLog(
                    "REPAIR",
                    "Preserved ${outcome.preservedWorkspaceFiles} user files under /root/workspace.",
                )
                val smoke = prootRunner.runCommand(
                    distro = distro,
                    guestCommand = listOf("/bin/sh", "-c", "uname -m && head -n 1 /etc/resolv.conf"),
                    timeoutSeconds = 45L,
                    onLine = { EnvironmentCoordinator.appendLog("REPAIR", it) },
                )
                if (smoke.exitCode != 0) {
                    throw IOException("Repair smoke test failed (exit ${smoke.exitCode}): ${smoke.output}")
                }
                EnvironmentCoordinator.appendLog("REPAIR", "${distro.displayName} repair succeeded.")
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                EnvironmentCoordinator.appendLog("REPAIR", "Repair failed: $msg", isError = true)
                EnvironmentCoordinator.updateRuntimeHealth { it.copy(lastError = msg) }
            } finally {
                EnvironmentCoordinator.updateRuntimeHealth { it.copy(activeMaintenanceTask = null) }
            }
        }
    }

    private fun launchPackageUpdate(distro: LinuxDistro) {
        serviceScope.launch {
            if (isInstallOrMaintenanceActive()) {
                EnvironmentCoordinator.appendLog("PKG", "Ignored package update while another install or maintenance task is active.")
                return@launch
            }
            EnvironmentCoordinator.updateRuntimeHealth { it.copy(activeMaintenanceTask = "Updating ${distro.displayName} packages…") }
            try {
                val freeBytes = WorkspacePathGuard.availableBytes(applicationContext.filesDir) ?: 0L
                LinuxEnvironmentManager.requireSufficientStorage(
                    freeBytes = freeBytes,
                    requiredBytes = LinuxEnvironmentManager.MIN_FREE_FOR_PKG_UPDATE_BYTES,
                    operationName = "updating ${distro.displayName} packages",
                )
                val prefs = prefsRepo.getSnapshot()
                val updateCmd = if (distro.usesApt) {
                    "apt-get update && apt-get upgrade -y"
                } else {
                    "apk update && apk upgrade"
                }
                EnvironmentCoordinator.appendLog("PKG", "Running `$updateCmd` in ${distro.displayName}…")
                val res = prootRunner.runCommand(
                    distro = distro,
                    guestCommand = listOf("/bin/sh", "-c", updateCmd),
                    extraEnv = prefs.customEnvVars,
                    timeoutSeconds = 420L,
                    onLine = { EnvironmentCoordinator.appendLog("PKG", it) },
                )
                if (res.exitCode != 0) {
                    throw IOException("Package update exited with code ${res.exitCode}")
                }
                EnvironmentCoordinator.appendLog("PKG", "${distro.displayName} packages updated cleanly.")
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                EnvironmentCoordinator.appendLog("PKG", "Package update failed: $msg", isError = true)
                EnvironmentCoordinator.updateRuntimeHealth { it.copy(lastError = msg) }
            } finally {
                EnvironmentCoordinator.updateRuntimeHealth { it.copy(activeMaintenanceTask = null) }
            }
        }
    }

    private fun launchUninstallOpenCode(distro: LinuxDistro) {
        serviceScope.launch {
            if (isInstallOrMaintenanceActive()) {
                EnvironmentCoordinator.appendLog("UNINSTALL", "Ignored OpenCode uninstall while another install or maintenance task is active.")
                return@launch
            }
            prefsRepo.setRuntimeDesiredRunning(false)
            stopOpenCodeServerInternal()
            val rootfs = prootRunner.rootfsDir(distro)
            File(rootfs, "root/.opencode").deleteRecursively()
            File(rootfs, "usr/local/bin/opencode").delete()
            prefsRepo.clearOpenCodeOnly()
            EnvironmentCoordinator.appendLog("UNINSTALL", "Removed OpenCode binaries while preserving ${distro.displayName} rootfs.")
        }
    }

    private fun launchUninstallLinux(distro: LinuxDistro) {
        serviceScope.launch {
            if (isInstallOrMaintenanceActive()) {
                EnvironmentCoordinator.appendLog("UNINSTALL", "Ignored Linux uninstall while another install or maintenance task is active.")
                return@launch
            }
            val wasSelected = prefsRepo.getSnapshot().selectedDistro == distro
            prefsRepo.setRuntimeDesiredRunning(false)
            stopOpenCodeServerInternal()
            LinuxEnvironmentManager.wipeDistroFiles(applicationContext.filesDir, applicationContext.cacheDir, distro)
            if (wasSelected) {
                prefsRepo.clearLinuxAndOpenCode()
            } else {
                // Uninstalling a non-active distro must not clear the active distro's
                // installed state (that stranded users on a FAILED dashboard while the
                // active distro was still installed and healthy).
                EnvironmentCoordinator.appendLog(
                    "UNINSTALL",
                    "Kept active distro installed state (uninstalled non-active ${distro.displayName}).",
                )
            }
            EnvironmentCoordinator.appendLog("UNINSTALL", "Removed ${distro.displayName} rootfs and cached downloads.")
        }
    }

    // -------------------------------------------------------------------------
    // Milestone 0 — Sequential Feasibility Diagnostics Runner (delegated)
    // -------------------------------------------------------------------------
    private fun launchMilestone0Diagnostics() {
        activeInstallJob?.cancel()
        activeInstallJob = serviceScope.launch {
            diagnosticsRunner.runAllSteps()
        }
    }
}
