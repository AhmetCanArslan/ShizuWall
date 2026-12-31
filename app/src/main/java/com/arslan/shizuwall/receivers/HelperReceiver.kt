package com.arslan.shizuwall.receivers

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import com.arslan.shizuwall.ui.HelperActivity
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.content.SharedPreferences
import com.arslan.shizuwall.daemon.DaemonShellExecutor
import com.arslan.shizuwall.daemon.PersistentDaemonManager
import com.arslan.shizuwall.shell.RootShellExecutor
import com.arslan.shizuwall.shell.ShellExecutor
import com.arslan.shizuwall.shell.ShellResult
import com.arslan.shizuwall.shizuku.ShizukuShellExecutor
import com.arslan.shizuwall.utils.AppKey
import com.arslan.shizuwall.utils.MultiUserApps
import kotlinx.coroutines.suspendCancellableCoroutine
import rikka.shizuku.Shizuku
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import com.arslan.shizuwall.R
import com.arslan.shizuwall.WorkingMode
import com.arslan.shizuwall.ui.MainActivity
import com.arslan.shizuwall.utils.AppIds
import com.arslan.shizuwall.utils.FirewallUtils
import com.arslan.shizuwall.vpn.BlockedAttemptNotifier
import com.arslan.shizuwall.vpn.FirewallVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

class HelperReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        if (Process.myUid() < AppIds.PER_USER_RANGE) {
            val key = intent.getStringExtra(EXTRA_ATTEMPT_KEY) ?: return
            if (prefs.getBoolean(MainActivity.KEY_NOTIFY_BLOCKED_ATTEMPTS, false) && covers(prefs, key)) {
                BlockedAttemptNotifier.report(context, key, intent.getStringExtra(EXTRA_ATTEMPT_TARGET).orEmpty())
            }
            return
        }
        val keys = intent.getStringArrayExtra(MainActivity.EXTRA_PACKAGES_CSV)?.filterTo(mutableSetOf()) { it.isNotBlank() }
        if (keys == null) {
            resultCode = when {
                !prefs.getBoolean(MainActivity.KEY_HELPER, false) -> RESULT_NOT_HELPER
                FirewallUtils.loadFirewallEnabled(prefs) -> Activity.RESULT_OK
                else -> Activity.RESULT_FIRST_USER
            }
            if (intent.getBooleanExtra(EXTRA_APPS, false)) setResultExtras(Bundle().apply {
                putStringArray(EXTRA_APPS, context.packageManager.getInstalledApplications(0)
                    .filter { it.enabled && it.packageName != context.packageName }
                    .map { "${it.uid}:${if (it.flags and ApplicationInfo.FLAG_SYSTEM != 0) 1 else 0}:${it.packageName}:${it.sourceDir}" }
                    .toTypedArray())
            })
            return
        }
        listOf(MainActivity::class.java to PackageManager.COMPONENT_ENABLED_STATE_DISABLED, HelperActivity::class.java to PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
            .forEach { (cls, state) -> context.packageManager.setComponentEnabledSetting(ComponentName(context, cls), state, PackageManager.DONT_KILL_APP) }
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                FirewallUtils.stateLock.withLock {
                    FirewallUtils.setWorkingMode(context, prefs, WorkingMode.VPN)
                    prefs.edit()
                        .putBoolean(MainActivity.KEY_HELPER, true)
                        .putBoolean(MainActivity.KEY_NOTIFY_BLOCKED_ATTEMPTS, intent.getBooleanExtra(MainActivity.KEY_NOTIFY_BLOCKED_ATTEMPTS, false))
                        .putStringSet(MainActivity.KEY_SELECTED_APPS, keys)
                        .putInt(MainActivity.KEY_SELECTED_COUNT, keys.size)
                        .commit()
                    FirewallUtils.saveActivePackages(prefs, keys)
                    if (keys.isNotEmpty()) VpnService.prepare(context)
                    val ok = FirewallVpnService.apply(context, keys.isNotEmpty()) { it.clear(); it.addAll(keys) }
                    FirewallUtils.saveFirewallEnabled(context, prefs, ok && keys.isNotEmpty())
                    pending.resultCode = if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val EXTRA_APPS = "apps"
        private const val EXTRA_ATTEMPT_KEY = "attempt_key"
        private const val EXTRA_ATTEMPT_TARGET = "attempt_target"
        private const val INTERACT_ACROSS_USERS = "android.permission.INTERACT_ACROSS_USERS"
        private const val RESULT_NOT_HELPER = Activity.RESULT_FIRST_USER + 1
        private val sent = HashMap<Int, Set<String>>()

        private fun users(prefs: SharedPreferences): Set<String> =
            prefs.getStringSet(MainActivity.KEY_HELPER_USERS, emptySet()).orEmpty()

        fun covers(prefs: SharedPreferences, key: String): Boolean = AppKey.userIdOf(key).toString() in users(prefs)

        fun clones(context: Context, keys: Collection<String>, userIds: Set<String>? = null): List<String> {
            if (MultiUserApps.isEnabled(context)) return emptyList()
            val targets = userIds ?: users(context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE))
            return MultiUserApps.cachedSnapshot(context).apps
                .filter { it.packageName in keys && it.userId.toString() in targets }.map { it.key }
        }

        suspend fun update(context: Context, userId: Int, transform: (MutableSet<String>) -> Unit): Boolean {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            val current = synchronized(sent) {
                sent[userId] ?: FirewallUtils.loadActivePackages(prefs).let { it + clones(context, it) }
                    .filter { AppKey.userIdOf(it) == userId }.mapTo(mutableSetOf()) { AppKey.packageOf(it) }
            }
            val next = current.toMutableSet().apply(transform)
            val ok = send(context, userId, next).first == Activity.RESULT_OK
            if (ok) synchronized(sent) { sent[userId] = next } else if (!installed(context, userId)) forget(context, prefs, userId)
            return ok
        }

        suspend fun sync(context: Context): Boolean {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            var stopped = false
            users(prefs).map { it.toInt() }.forEach { userId ->
                val expected = synchronized(sent) { sent[userId] } ?: FirewallUtils.loadActivePackages(prefs).filter { AppKey.userIdOf(it) == userId }
                val (code, extras) = send(context, userId, null, apps = true)
                extras?.getStringArray(EXTRA_APPS)?.let { MultiUserApps.replaceUser(context, userId, it) }
                if (code != Activity.RESULT_CANCELED && prefs.getBoolean(MainActivity.KEY_NOTIFY_BLOCKED_ATTEMPTS, false) && !canForward(context, userId)) {
                    withContext(Dispatchers.IO) { privileged(context, grant(userId, context.packageName)) }
                }
                when (code) {
                    Activity.RESULT_FIRST_USER -> if (expected.isNotEmpty()) {
                        synchronized(sent) { sent[userId] = emptySet() }
                        dropKeys(prefs, userId, MainActivity.KEY_ACTIVE_PACKAGES, MainActivity.KEY_SELECTED_APPS)
                        stopped = true
                    }
                    RESULT_NOT_HELPER -> if (!restore(context, userId)) update(context, userId) {}
                    Activity.RESULT_CANCELED -> if (!installed(context, userId) && !restore(context, userId)) forget(context, prefs, userId)
                }
            }
            return stopped
        }

        suspend fun status(context: Context, userId: Int): Int {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            if (userId.toString() !in users(prefs)) return R.string.helper_status_missing
            return when (send(context, userId, null).first) {
                Activity.RESULT_OK -> R.string.helper_status_running
                Activity.RESULT_FIRST_USER -> R.string.helper_status_idle
                RESULT_NOT_HELPER -> R.string.helper_status_missing
                else -> if (installed(context, userId)) R.string.helper_status_unreachable else R.string.helper_status_missing
            }
        }

        private fun installed(context: Context, userId: Int): Boolean = !unlocked(context, userId) || runCatching {
            context.getSystemService(LauncherApps::class.java)
                .getApplicationInfo(context.packageName, 0, UserHandle.getUserHandleForUid(userId * AppIds.PER_USER_RANGE))
        }.exceptionOrNull() !is PackageManager.NameNotFoundException

        private fun forget(context: Context, prefs: SharedPreferences, userId: Int) {
            synchronized(sent) { sent.remove(userId) }
            prefs.edit().putStringSet(MainActivity.KEY_HELPER_USERS, users(prefs) - userId.toString()).commit()
            dropKeys(prefs, userId, MainActivity.KEY_ACTIVE_PACKAGES)
            FirewallUtils.setWorkingMode(context, prefs, WorkingMode.of(context))
        }

        private fun dropKeys(prefs: SharedPreferences, userId: Int, vararg names: String) {
            val edit = prefs.edit()
            names.forEach { name ->
                val kept = prefs.getStringSet(name, emptySet()).orEmpty().filterTo(mutableSetOf()) { AppKey.userIdOf(it) != userId }
                edit.putStringSet(name, kept)
                if (name == MainActivity.KEY_SELECTED_APPS) edit.putInt(MainActivity.KEY_SELECTED_COUNT, kept.size)
            }
            edit.commit()
        }

        suspend fun resendAll(context: Context) {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            if (FirewallUtils.loadFirewallEnabled(prefs)) users(prefs).forEach { update(context, it.toInt()) {} }
        }

        suspend fun clearAll(context: Context) {
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            users(prefs).forEach { update(context, it.toInt()) { keys -> keys.clear() } }
        }

        private fun unlocked(context: Context, userId: Int): Boolean = runCatching {
            context.getSystemService(UserManager::class.java).isUserUnlocked(UserHandle.getUserHandleForUid(userId * AppIds.PER_USER_RANGE))
        }.getOrDefault(true)

        fun installError(context: Context, userId: Int): Int =
            if (unlocked(context, userId)) R.string.helper_install_failed else R.string.helper_install_locked

        suspend fun install(context: Context, userId: Int): Boolean = withContext(Dispatchers.IO) {
            if (runCatching { Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED }.getOrDefault(false)) {
                runCatching { Shizuku.requestPermission(0) }
                return@withContext false
            }
            val pkg = context.packageName
            val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            val result = privileged(context, setup(userId, pkg) + " && pm list users") ?: return@withContext false
            MultiUserApps.saveUserNames(context, result.stdout)
            val parked = prefs.getStringSet(MainActivity.KEY_VPN_PARKED_APPS, emptySet()).orEmpty().filterTo(mutableSetOf()) { AppKey.userIdOf(it) == userId }
            val keys = if (FirewallUtils.loadFirewallEnabled(prefs)) parked else emptySet()
            send(context, userId, null, apps = true).second?.getStringArray(EXTRA_APPS)?.let { MultiUserApps.replaceUser(context, userId, it) }
            val active = if (FirewallUtils.loadFirewallEnabled(prefs)) FirewallUtils.loadActivePackages(prefs) else emptySet()
            val packages = (keys + clones(context, active, setOf(userId.toString()))).mapTo(mutableSetOf()) { AppKey.packageOf(it) }
            if (send(context, userId, packages).first != Activity.RESULT_OK) return@withContext false
            synchronized(sent) { sent[userId] = packages }
            val selected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty() + parked
            prefs.edit()
                .putStringSet(MainActivity.KEY_HELPER_USERS, users(prefs) + userId.toString())
                .putStringSet(MainActivity.KEY_VPN_PARKED_APPS, prefs.getStringSet(MainActivity.KEY_VPN_PARKED_APPS, emptySet()).orEmpty() - parked)
                .putStringSet(MainActivity.KEY_SELECTED_APPS, selected)
                .putInt(MainActivity.KEY_SELECTED_COUNT, selected.size)
                .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, FirewallUtils.loadActivePackages(prefs) + keys)
                .commit()
        }

        fun forwardAttempt(context: Context, key: String, target: String) = context.sendBroadcastAsUser(
            Intent(context, HelperReceiver::class.java).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra(EXTRA_ATTEMPT_KEY, key).putExtra(EXTRA_ATTEMPT_TARGET, target),
            UserHandle.getUserHandleForUid(0)
        )

        private fun canForward(context: Context, userId: Int): Boolean = context.checkPermission(
            INTERACT_ACROSS_USERS, -1, userId * AppIds.PER_USER_RANGE + AppIds.appIdOf(Process.myUid())
        ) == PackageManager.PERMISSION_GRANTED

        private fun grant(userId: Int, pkg: String) = "pm grant --user $userId $pkg $INTERACT_ACROSS_USERS"

        private fun setup(userId: Int, pkg: String) = "pm install-existing --user $userId $pkg && appops set --user $userId $pkg ACTIVATE_VPN allow" +
            " && appops write-settings && pm grant $pkg $INTERACT_ACROSS_USERS && " + grant(userId, pkg)

        private suspend fun restore(context: Context, userId: Int): Boolean = withContext(Dispatchers.IO) {
            privileged(context, setup(userId, context.packageName)) != null && update(context, userId) {}
        }

        private suspend fun privileged(context: Context, command: String): ShellResult? {
            suspend fun run(shell: ShellExecutor) = runCatching { shell.exec(command) }.getOrNull()?.takeIf { it.success }
            return run(ShizukuShellExecutor())
                ?: (if (PersistentDaemonManager(context).isDaemonRunning()) run(DaemonShellExecutor(context)) else null)
                ?: (if (RootShellExecutor.hasRootAccess()) run(RootShellExecutor()) else null)
        }

        suspend fun uninstall(context: Context, userId: Int): Boolean = withContext(Dispatchers.IO) {
            privileged(context, "pm uninstall --user $userId ${context.packageName}") ?: return@withContext false
            forget(context, context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE), userId)
            true
        }

        private suspend fun send(context: Context, userId: Int, keys: Set<String>?, apps: Boolean = false): Pair<Int, Bundle?> {
            val intent = Intent(context, HelperReceiver::class.java)
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
            keys?.let {
                intent.putExtra(MainActivity.EXTRA_PACKAGES_CSV, it.toTypedArray())
                    .putExtra(MainActivity.KEY_NOTIFY_BLOCKED_ATTEMPTS, context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE).getBoolean(MainActivity.KEY_NOTIFY_BLOCKED_ATTEMPTS, false))
            }
            if (apps) intent.putExtra(EXTRA_APPS, true)
            return withTimeoutOrNull(10_000) {
                suspendCancellableCoroutine { cont ->
                    val reply = object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            if (cont.isActive) cont.resume(resultCode to getResultExtras(false))
                        }
                    }
                    runCatching {
                        context.sendOrderedBroadcastAsUser(
                            intent, UserHandle.getUserHandleForUid(userId * AppIds.PER_USER_RANGE), null,
                            reply, Handler(Looper.getMainLooper()), Activity.RESULT_CANCELED, null, null
                        )
                    }.onFailure { if (cont.isActive) cont.resume(Activity.RESULT_CANCELED to null) }
                }
            } ?: (Activity.RESULT_CANCELED to null)
        }
    }
}
