package com.arslan.shizuwall.receivers

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.content.SharedPreferences
import com.arslan.shizuwall.daemon.DaemonShellExecutor
import com.arslan.shizuwall.daemon.PersistentDaemonManager
import com.arslan.shizuwall.shell.RootShellExecutor
import com.arslan.shizuwall.shell.ShellExecutor
import com.arslan.shizuwall.shizuku.ShizukuShellExecutor
import com.arslan.shizuwall.utils.AppKey
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import com.arslan.shizuwall.WorkingMode
import com.arslan.shizuwall.ui.MainActivity
import com.arslan.shizuwall.utils.AppIds
import com.arslan.shizuwall.utils.FirewallUtils
import com.arslan.shizuwall.vpn.FirewallVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

class HelperReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (Process.myUid() < AppIds.PER_USER_RANGE) return
        val keys = intent.getStringArrayExtra(MainActivity.EXTRA_PACKAGES_CSV)?.filterTo(mutableSetOf()) { it.isNotBlank() } ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
                FirewallUtils.stateLock.withLock {
                    FirewallUtils.setWorkingMode(prefs, WorkingMode.VPN)
                    prefs.edit()
                        .putBoolean(MainActivity.KEY_HELPER, true)
                        .putStringSet(MainActivity.KEY_SELECTED_APPS, keys)
                        .putInt(MainActivity.KEY_SELECTED_COUNT, keys.size)
                        .commit()
                    FirewallUtils.saveActivePackages(prefs, keys)
                    if (keys.isNotEmpty()) VpnService.prepare(context)
                    val ok = FirewallVpnService.apply(context) { it.clear(); it.addAll(keys) }
                    FirewallUtils.saveFirewallEnabled(context, prefs, ok && keys.isNotEmpty())
                    pending.resultCode = if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val sent = HashMap<Int, Set<String>>()

        private fun users(prefs: SharedPreferences): Set<String> =
            prefs.getStringSet(MainActivity.KEY_HELPER_USERS, emptySet()).orEmpty()

        fun covers(prefs: SharedPreferences, key: String): Boolean = AppKey.userIdOf(key).toString() in users(prefs)

        suspend fun update(context: Context, userId: Int, transform: (MutableSet<String>) -> Unit): Boolean {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            val current = synchronized(sent) {
                sent[userId] ?: FirewallUtils.loadActivePackages(prefs)
                    .filter { AppKey.userIdOf(it) == userId }.mapTo(mutableSetOf()) { AppKey.packageOf(it) }
            }
            val next = current.toMutableSet().apply(transform)
            return send(context, userId, next).also { if (it) synchronized(sent) { sent[userId] = next } }
        }

        suspend fun clearAll(context: Context) {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            users(prefs).forEach { update(context, it.toInt()) { keys -> keys.clear() } }
        }

        suspend fun install(context: Context, userId: Int): Boolean = withContext(Dispatchers.IO) {
            val pkg = context.packageName
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            val setup = "pm install-existing --user $userId $pkg && appops set --user $userId $pkg ACTIVATE_VPN allow" +
                " && appops write-settings && pm grant $pkg android.permission.INTERACT_ACROSS_USERS"
            suspend fun run(shell: ShellExecutor) = runCatching { shell.exec(setup).success }.getOrDefault(false)
            val installed = run(ShizukuShellExecutor()) ||
                (PersistentDaemonManager(context).isDaemonRunning() && run(DaemonShellExecutor(context))) ||
                (RootShellExecutor.hasRootAccess() && run(RootShellExecutor()))
            if (!installed) return@withContext false
            if (!send(context, userId, emptySet())) return@withContext false
            prefs.edit().putStringSet(MainActivity.KEY_HELPER_USERS, users(prefs) + userId.toString()).commit()
        }

        private suspend fun send(context: Context, userId: Int, keys: Set<String>): Boolean {
            val intent = Intent(context, HelperReceiver::class.java)
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra(MainActivity.EXTRA_PACKAGES_CSV, keys.toTypedArray())
            return withTimeoutOrNull(10_000) {
                suspendCancellableCoroutine { cont ->
                    val reply = object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            if (cont.isActive) cont.resume(resultCode == Activity.RESULT_OK)
                        }
                    }
                    runCatching {
                        context.sendOrderedBroadcastAsUser(
                            intent, UserHandle.getUserHandleForUid(userId * AppIds.PER_USER_RANGE), null,
                            reply, Handler(Looper.getMainLooper()), Activity.RESULT_CANCELED, null, null
                        )
                    }.onFailure { if (cont.isActive) cont.resume(false) }
                }
            } ?: false
        }
    }
}
