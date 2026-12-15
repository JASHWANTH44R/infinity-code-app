package com.infinitycode.automation.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.util.Log
import com.infinitycode.BuildConfig
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

/**
 * Shizuku transport: commands run as the shell user (or root when Shizuku runs as root) through a
 * helper process Shizuku starts from this APK. AntiGem asks Shizuku for permission once.
 *
 * Ported from AntiGem's `ShizukuShell` (virtual-screen parts removed).
 */
object ShizukuShell {

    private const val TAG = "ShizukuShell"
    const val PACKAGE = "moe.shizuku.privileged.api"
    private const val PERMISSION_REQUEST = 4320
    const val DOWNLOAD_URL = "https://shizuku.rikka.app/download/"

    data class Status(
        val installed: Boolean = false,
        val appOff: Boolean = false,
        val running: Boolean = false,
        val tooOld: Boolean = false,
        val granted: Boolean = false,
        val denied: Boolean = false,
        val uid: Int = -1,
        val version: Int = 0,
    ) {
        val ready: Boolean get() = running && !tooOld && granted
        val userLabel: String get() = when (uid) {
            0 -> "root"
            2000 -> "shell"
            -1 -> "unknown"
            else -> "uid $uid"
        }
    }

    interface RunningCommand {
        val input: OutputStream
        val output: InputStream
        fun waitFor(): Int
        fun kill()
    }

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private var appContext: Context? = null
    private val bindLock = Mutex()

    @Volatile
    private var service: IBinder? = null
    private var connection: ServiceConnection? = null

    fun init(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        runCatching {
            Shizuku.addBinderReceivedListenerSticky { refresh() }
            Shizuku.addBinderDeadListener {
                service = null
                refresh()
            }
            Shizuku.addRequestPermissionResultListener { requestCode, result ->
                if (requestCode == PERMISSION_REQUEST) {
                    refresh(denied = result != PackageManager.PERMISSION_GRANTED)
                }
            }
        }.onFailure { Log.w(TAG, "Shizuku listeners: ${it.message}") }
        refresh()
    }

    fun refresh(denied: Boolean? = null) {
        val context = appContext ?: return
        val app = appState(context)
        val appOff = app == AppState.OFF
        val running = !appOff && runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val tooOld = running && runCatching { Shizuku.isPreV11() }.getOrDefault(false)
        val usable = running && !tooOld
        val granted = usable &&
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        _status.value = Status(
            installed = app != AppState.MISSING,
            appOff = appOff,
            running = running,
            tooOld = tooOld,
            granted = granted,
            denied = !granted && (denied ?: _status.value.denied),
            uid = if (usable) runCatching { Shizuku.getUid() }.getOrDefault(-1) else -1,
            version = if (usable) runCatching { Shizuku.getVersion() }.getOrDefault(0) else 0,
        )
    }

    /** Shows Shizuku's permission dialog. False when Shizuku isn't running. */
    fun requestPermission(): Boolean {
        refresh(denied = false)
        val current = _status.value
        if (!current.running || current.tooOld) return false
        if (current.granted) return true
        return runCatching { Shizuku.requestPermission(PERMISSION_REQUEST); true }
            .onFailure { Log.w(TAG, "requestPermission: ${it.message}") }
            .getOrDefault(false)
    }

    fun openShizuku(context: Context) {
        val intent = when (appState(context)) {
            AppState.ON -> context.packageManager.getLaunchIntentForPackage(PACKAGE)
            AppState.OFF -> Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", PACKAGE, null),
            )
            AppState.MISSING -> null
        } ?: Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_URL))
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun notReadyMessage(): String? {
        refresh()
        val current = _status.value
        return when {
            current.appOff -> "The Shizuku app is frozen or turned off. Turn it back on and start Shizuku."
            !current.running && !current.installed -> "No Shizuku service found. Install Shizuku and start it."
            !current.running -> "Shizuku is not running. Open the Shizuku app and start it."
            current.tooOld -> "This Shizuku is too old (before v11). Update Shizuku."
            !current.granted -> "Infinity Code has no Shizuku permission yet. Tap Grant in ADB Connect."
            else -> null
        }
    }

    suspend fun helperUid(): Int = withContext(Dispatchers.IO) {
        val binder = helper()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DeviceShellService.DESCRIPTOR)
            binder.transact(DeviceShellService.TRANSACTION_PING, data, reply, 0)
            reply.readException()
            reply.readInt()
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /** Starts `sh -c <script>` in the Shizuku helper. */
    suspend fun start(script: String): RunningCommand = withContext(Dispatchers.IO) {
        val binder = helper()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        val (id, fds) = try {
            data.writeInterfaceToken(DeviceShellService.DESCRIPTOR)
            data.writeString(script)
            binder.transact(DeviceShellService.TRANSACTION_RUN, data, reply, 0)
            reply.readException()
            val runId = reply.readInt()
            runId to (reply.createTypedArray(ParcelFileDescriptor.CREATOR)
                ?: throw IllegalStateException("The Shizuku helper returned no pipes"))
        } finally {
            data.recycle()
            reply.recycle()
        }
        val statusStream = ParcelFileDescriptor.AutoCloseInputStream(fds[2])
        object : RunningCommand {
            override val input: OutputStream = ParcelFileDescriptor.AutoCloseOutputStream(fds[0])
            override val output: InputStream = ParcelFileDescriptor.AutoCloseInputStream(fds[1])
            override fun waitFor(): Int =
                statusStream.use { it.bufferedReader().readLine()?.trim()?.toIntOrNull() ?: -1 }
            override fun kill() {
                val killData = Parcel.obtain()
                val killReply = Parcel.obtain()
                try {
                    killData.writeInterfaceToken(DeviceShellService.DESCRIPTOR)
                    killData.writeInt(id)
                    binder.transact(DeviceShellService.TRANSACTION_KILL, killData, killReply, 0)
                } catch (_: Exception) {
                } finally {
                    killData.recycle()
                    killReply.recycle()
                }
            }
        }
    }

    fun stopHelper() {
        val current = connection ?: return
        connection = null
        service = null
        runCatching { Shizuku.unbindUserService(serviceArgs(), current, true) }
    }

    private suspend fun helper(): IBinder = bindLock.withLock {
        notReadyMessage()?.let { throw IllegalStateException(it) }
        service?.takeIf { it.pingBinder() }?.let { return it }
        bindUserService(serviceArgs())
    }

    private fun serviceArgs(): Shizuku.UserServiceArgs {
        val context = appContext ?: throw IllegalStateException("ShizukuShell.init was not called")
        val updated = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        }.getOrDefault(0L)
        return Shizuku.UserServiceArgs(ComponentName(context.packageName, DeviceShellService::class.java.name))
            .tag("device_shell")
            .processNameSuffix("device_shell")
            .daemon(false)
            .debuggable(BuildConfig.DEBUG)
            .version(((updated / 1000) % Int.MAX_VALUE).toInt())
    }

    private suspend fun bindUserService(args: Shizuku.UserServiceArgs): IBinder {
        notReadyMessage()?.let { throw IllegalStateException(it) }
        val binder = withTimeoutOrNull(20_000) {
            suspendCancellableCoroutine<IBinder> { cont ->
                val conn = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                        if (binder == null || !binder.pingBinder()) return
                        service = binder
                        if (cont.isActive) cont.resume(binder)
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        service = null
                    }
                }
                connection = conn
                Handler(Looper.getMainLooper()).post {
                    runCatching { Shizuku.bindUserService(args, conn) }
                        .onFailure { error ->
                            if (cont.isActive) {
                                cont.resumeWith(Result.failure(IllegalStateException("Shizuku: ${error.message}")))
                            }
                        }
                }
            }
        }
        return binder ?: throw IllegalStateException("Shizuku didn't start the helper within 20 seconds.")
    }

    private enum class AppState { MISSING, OFF, ON }

    @Suppress("DEPRECATION")
    private fun appState(context: Context): AppState {
        val pm = context.packageManager
        val info = runCatching { pm.getApplicationInfo(PACKAGE, PackageManager.MATCH_UNINSTALLED_PACKAGES) }
            .getOrNull() ?: return AppState.MISSING
        if (info.flags and android.content.pm.ApplicationInfo.FLAG_INSTALLED == 0) return AppState.MISSING
        val hidden = runCatching { pm.getApplicationInfo(PACKAGE, 0) }.isFailure
        val setting = runCatching { pm.getApplicationEnabledSetting(PACKAGE) }
            .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        val disabled = !info.enabled ||
            setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
            setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
        val suspended = info.flags and android.content.pm.ApplicationInfo.FLAG_SUSPENDED != 0
        return if (hidden || disabled || suspended) AppState.OFF else AppState.ON
    }
}