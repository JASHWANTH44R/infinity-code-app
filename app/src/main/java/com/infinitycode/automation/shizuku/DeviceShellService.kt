package com.infinitycode.automation.shizuku

import android.os.Binder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Parcelable
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Helper started by Shizuku in its own process as the shell user (uid 2000) or root, then bound by
 * [ShizukuShell]. It runs `sh -c <script>` and hands back pipes; it holds no app state and is
 * self-contained. Transactions are hand-written instead of AIDL because the app is its only client.
 *
 * Ported from AntiGem's `DeviceShellService`.
 */
class DeviceShellService : Binder() {

    private class Running(val process: Process) {
        @Volatile var pid: Int = -1
    }

    private val running = ConcurrentHashMap<Int, Running>()
    private val nextId = AtomicInteger(1)

    init {
        attachInterface(null, DESCRIPTOR)
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        when (code) {
            TRANSACTION_DESTROY -> {
                running.values.forEach { kill(it) }
                exitProcess(0)
            }
            TRANSACTION_RUN -> {
                data.enforceInterface(DESCRIPTOR)
                val script = data.readString().orEmpty()
                try {
                    val (id, fds) = start(script)
                    reply?.writeNoException()
                    reply?.writeInt(id)
                    reply?.writeTypedArray(fds, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
                } catch (e: Exception) {
                    reply?.writeException(IllegalStateException(e.message ?: e.javaClass.simpleName))
                }
                return true
            }
            TRANSACTION_KILL -> {
                data.enforceInterface(DESCRIPTOR)
                running.remove(data.readInt())?.let { kill(it) }
                reply?.writeNoException()
                return true
            }
            TRANSACTION_PING -> {
                data.enforceInterface(DESCRIPTOR)
                reply?.writeNoException()
                reply?.writeInt(android.os.Process.myUid())
                return true
            }
        }
        return super.onTransact(code, data, reply, flags)
    }

    private fun start(script: String): Pair<Int, Array<ParcelFileDescriptor>> {
        val process = ProcessBuilder("/system/bin/sh", "-c", "echo \$\$\n$script")
            .redirectErrorStream(true)
            .start()
        val run = Running(process)
        val id = nextId.getAndIncrement()
        running[id] = run
        val input = ParcelFileDescriptor.createPipe()
        val output = ParcelFileDescriptor.createPipe()
        val status = ParcelFileDescriptor.createPipe()

        thread(name = "device-shell-in-$id", isDaemon = true) {
            try {
                ParcelFileDescriptor.AutoCloseInputStream(input[0]).use { it.copyTo(process.outputStream) }
            } catch (_: Exception) {
            } finally {
                runCatching { process.outputStream.close() }
            }
        }
        thread(name = "device-shell-out-$id", isDaemon = true) {
            val stream = process.inputStream
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(output[1]).use { out ->
                    val first = readFirstLine(stream)
                    val pid = first.trim().toIntOrNull()
                    if (pid != null) run.pid = pid else if (first.isNotEmpty()) out.write((first + "\n").toByteArray())
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        out.flush()
                    }
                }
            } catch (_: Exception) {
                kill(run)
            }
            val exit = runCatching { process.waitFor() }.getOrDefault(-1)
            running.remove(id)
            runCatching {
                ParcelFileDescriptor.AutoCloseOutputStream(status[1]).use { it.write("$exit\n".toByteArray()) }
            }
        }
        return id to arrayOf(input[1], output[0], status[0])
    }

    private fun kill(run: Running) {
        val pid = run.pid
        if (pid > 0) {
            runCatching {
                Runtime.getRuntime()
                    .exec(arrayOf("/system/bin/sh", "-c", "pkill -9 -P $pid; kill -9 $pid"))
                    .waitFor()
            }
        }
        runCatching { run.process.destroy() }
    }

    companion object {
        const val DESCRIPTOR = "com.infinitycode.automation.shizuku.DeviceShellService"
        const val TRANSACTION_DESTROY = 16777115
        const val TRANSACTION_RUN = FIRST_CALL_TRANSACTION + 1
        const val TRANSACTION_KILL = FIRST_CALL_TRANSACTION + 2
        const val TRANSACTION_PING = FIRST_CALL_TRANSACTION + 3

        fun readFirstLine(stream: InputStream): String {
            val line = java.io.ByteArrayOutputStream()
            while (line.size() < 32) {
                val b = stream.read()
                if (b < 0 || b == '\n'.code) break
                line.write(b)
            }
            return String(line.toByteArray(), Charsets.UTF_8)
        }
    }
}