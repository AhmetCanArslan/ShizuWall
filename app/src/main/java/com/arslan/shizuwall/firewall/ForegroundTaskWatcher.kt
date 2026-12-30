package com.arslan.shizuwall.firewall

import android.content.Context
import android.util.Log
import com.arslan.shizuwall.WorkingMode
import com.arslan.shizuwall.daemon.PersistentDaemonManager
import com.arslan.shizuwall.shell.RootForegroundWatchSession
import com.arslan.shizuwall.shizuku.IShizuWallForegroundListener
import com.arslan.shizuwall.shizuku.ShizukuUserServiceManager
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

object ForegroundTaskWatcher {

    private const val TAG = "ForegroundTaskWatcher"
    private const val WATCH_COMMAND = "fg-watch"
    private const val KEEPALIVE = "."

    private val lock = Mutex()
    private val listeners = ConcurrentHashMap<Any, (String) -> Unit>()

    @Volatile
    private var isActive = false

    @Volatile
    private var last: String? = null
    private var mode: WorkingMode? = null
    private var socket: Socket? = null
    private var reader: Thread? = null
    private var shizukuListener: IShizuWallForegroundListener? = null

    suspend fun start(context: Context, owner: Any, onTask: (String) -> Unit): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val isNew = listeners.put(owner, onTask) == null
            val working = WorkingMode.of(context)
            if (isStreaming(working)) {
                if (isNew) last?.let(onTask)
                true
            } else {
                close()
                open(context, working)
            }
        }
    }

    suspend fun stop(owner: Any) = withContext(NonCancellable + Dispatchers.IO) {
        lock.withLock {
            listeners.remove(owner)
            if (listeners.isEmpty()) close()
        }
    }

    private fun isStreaming(working: WorkingMode): Boolean =
        isActive && mode == working && (working == WorkingMode.LADB || working == WorkingMode.ROOT || ShizukuUserServiceManager.peek() != null)

    private suspend fun open(context: Context, working: WorkingMode): Boolean {
        isActive = true
        mode = working
        val started = try {
            when (working) {
                WorkingMode.SHIZUKU, WorkingMode.VPN -> startShizuku()
                WorkingMode.LADB -> startDaemon(context)
                WorkingMode.ROOT -> RootForegroundWatchSession.start(
                    PerUidFirewall.extractHelperDex(context).absolutePath,
                    ::dispatch
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Foreground watch failed to start", t)
            false
        }
        if (!started) close()
        return started && isActive
    }

    private fun close() {
        isActive = false
        last = null
        when (mode) {
            WorkingMode.SHIZUKU, WorkingMode.VPN -> runCatching { ShizukuUserServiceManager.peek()?.stopForegroundWatch() }
            WorkingMode.LADB -> {
                runCatching { socket?.close() }
                socket = null
                reader = null
            }
            WorkingMode.ROOT -> RootForegroundWatchSession.stop()
            null -> Unit
        }
        shizukuListener = null
        mode = null
    }

    private suspend fun startShizuku(): Boolean {
        if (!Shizuku.pingBinder()) return false
        val service = ShizukuUserServiceManager.obtain() ?: return false
        val listener = object : IShizuWallForegroundListener.Stub() {
            override fun onForegroundTask(task: String?) {
                dispatch(task)
            }
        }
        shizukuListener = listener
        service.startForegroundWatch(listener)
        return true
    }

    private fun startDaemon(context: Context): Boolean {
        val opened = PersistentDaemonManager(context).openStreamingCommand(WATCH_COMMAND)
        socket = opened
        reader = Thread {
            try {
                opened.getInputStream().bufferedReader().forEachLine(::dispatch)
            } catch (_: Exception) {
            } finally {
                if (socket === opened) {
                    isActive = false
                    runCatching { opened.close() }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        return true
    }

    private fun dispatch(line: String?) {
        val value = line?.trim().orEmpty()
        if (value.isEmpty() || value == KEEPALIVE) return
        if (value.startsWith("Error", ignoreCase = true)) {
            Log.w(TAG, "Foreground watch helper stopped: $value")
            isActive = false
            return
        }
        val key = ForegroundTaskProbe.parse(value) ?: return
        last = key
        listeners.values.forEach { it(key) }
    }
}
