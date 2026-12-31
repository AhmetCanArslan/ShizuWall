package com.arslan.shizuwall.utils

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.SystemClock
import android.widget.Toast
import com.arslan.shizuwall.FirewallMode
import com.arslan.shizuwall.WorkingMode
import com.arslan.shizuwall.R
import com.arslan.shizuwall.daemon.PersistentDaemonManager
import com.arslan.shizuwall.firewall.FirewallCommands
import com.arslan.shizuwall.firewall.FirewallTargets
import com.arslan.shizuwall.firewall.PerUidFirewall
import com.arslan.shizuwall.ladb.LadbLogStore
import com.arslan.shizuwall.profiles.ProfileTileSlots
import com.arslan.shizuwall.profiles.ProfilesStore
import com.arslan.shizuwall.receivers.FirewallControlReceiver
import com.arslan.shizuwall.receivers.HelperReceiver
import com.arslan.shizuwall.receivers.ScreenLockModeReceiver
import com.arslan.shizuwall.services.FloatingButtonService
import com.arslan.shizuwall.services.ForegroundDetectionService
import com.arslan.shizuwall.services.ScreenLockMonitorService
import com.arslan.shizuwall.shell.RootShellExecutor
import com.arslan.shizuwall.shell.ShellExecutorProvider
import com.arslan.shizuwall.shell.ShellResult
import com.arslan.shizuwall.ui.MainActivity
import com.arslan.shizuwall.vpn.FirewallVpnService
import com.arslan.shizuwall.widgets.FirewallWidgetProvider
import com.arslan.shizuwall.widgets.ProfileWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

object FirewallUtils {

    data class EnableTargets(val block: List<String>, val allow: List<String>)

    val stateLock = Mutex()

    fun firewallMode(prefs: SharedPreferences): FirewallMode =
        FirewallMode.fromName(prefs.getString(MainActivity.KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name))

    fun loadFirewallEnabled(prefs: SharedPreferences): Boolean {
        val enabled = prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false)
        if (!enabled) return false
        val savedElapsed = prefs.getLong(MainActivity.KEY_FIREWALL_SAVED_ELAPSED, -1L)
        if (savedElapsed == -1L) return false
        return SystemClock.elapsedRealtime() >= savedElapsed ||
            WorkingMode.fromName(prefs.getString(MainActivity.KEY_WORKING_MODE, null)) == WorkingMode.VPN
    }

    fun loadSelectedApps(context: Context, prefs: SharedPreferences): List<String> {
        val selfPkg = context.packageName
        return prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet())
            ?.filterNot { ShizukuPackageResolver.isShizukuPackage(context, it) || it == selfPkg }
            ?.toList() ?: emptyList()
    }

    fun applyNewAppPolicy(context: Context, key: String): Boolean {
        val packageName = AppKey.normalize(key)
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false)
        val mode = firewallMode(prefs)
        val autoFirewalled = enabled &&
            prefs.getBoolean(MainActivity.KEY_AUTO_FIREWALL_NEW_APPS, false) &&
            mode != FirewallMode.WHITELIST
        if (autoFirewalled) {
            val selected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet())?.toMutableSet() ?: mutableSetOf()
            if (selected.add(packageName)) {
                prefs.edit()
                    .putStringSet(MainActivity.KEY_SELECTED_APPS, selected)
                    .putInt(MainActivity.KEY_SELECTED_COUNT, selected.size)
                    .apply()
            }
        }
        if (autoFirewalled || (enabled && mode == FirewallMode.WHITELIST)) {
            context.sendBroadcast(Intent(context, FirewallControlReceiver::class.java).apply {
                action = MainActivity.ACTION_FIREWALL_CONTROL
                putExtra(MainActivity.EXTRA_FIREWALL_ENABLED, true)
                putExtra(MainActivity.EXTRA_PACKAGES_CSV, packageName)
                putExtra(FirewallControlReceiver.EXTRA_AUTOMATION_EVENT, true)
            })
        }
        return autoFirewalled
    }

    fun reapply(context: Context, prefs: SharedPreferences, key: String? = null) {
        val selected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty()
        if (!loadFirewallEnabled(prefs) || (firewallMode(prefs) != FirewallMode.WHITELIST && key !in selected)) return
        context.sendBroadcast(Intent(context, FirewallControlReceiver::class.java).apply {
            action = MainActivity.ACTION_FIREWALL_CONTROL
            putExtra(MainActivity.EXTRA_FIREWALL_ENABLED, true)
        })
    }

    fun loadActivePackages(prefs: SharedPreferences): Set<String> {
        return prefs.getStringSet(MainActivity.KEY_ACTIVE_PACKAGES, emptySet()) ?: emptySet()
    }

    fun saveFirewallEnabled(context: Context, prefs: SharedPreferences, enabled: Boolean) {
        val elapsed = SystemClock.elapsedRealtime()
        val now = System.currentTimeMillis()
        val write: SharedPreferences.Editor.() -> Unit = {
            putBoolean(MainActivity.KEY_FIREWALL_ENABLED, enabled)
            if (enabled) putLong(MainActivity.KEY_FIREWALL_SAVED_ELAPSED, elapsed) else remove(MainActivity.KEY_FIREWALL_SAVED_ELAPSED)
            putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, now)
            apply()
        }
        prefs.edit().write()
        try {
            context.createDeviceProtectedStorageContext()
                .getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
                .edit().write()
        } catch (_: Exception) {
        }

        val intent = Intent(context, FirewallWidgetProvider::class.java)
        intent.action = MainActivity.ACTION_FIREWALL_STATE_CHANGED
        context.sendBroadcast(intent)

        notifyProfileSurfaces(context)

        ScreenLockMonitorService.sync(context)
        ForegroundDetectionService.sync(context)
    }

    fun notifyProfileSurfaces(context: Context) {
        ProfileTileSlots.refreshTiles(context)
        ProfileWidgetProvider.refreshAll(context)
    }

    fun saveActivePackages(prefs: SharedPreferences, packages: Set<String>) {
        prefs.edit()
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, packages)
            .putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, System.currentTimeMillis())
            .apply()
    }

    private fun enableTargets(context: Context, prefs: SharedPreferences): EnableTargets? {
        val selected = loadSelectedApps(context, prefs)
        val mode = firewallMode(prefs)
        val targets = if (mode == FirewallMode.WHITELIST) {
            val result = WhitelistFilter.compute(context, selected, prefs.getBoolean(MainActivity.KEY_SHOW_SYSTEM_APPS, false))
            EnableTargets(result.toBlock, result.toAllow)
        } else {
            EnableTargets(selected, emptyList())
        }
        if (targets.block.isEmpty() && !mode.allowsDynamicSelection()) {
            Toast.makeText(context, context.getString(R.string.no_apps_selected), Toast.LENGTH_SHORT).show()
            return null
        }
        return targets
    }

    suspend fun toggle(context: Context, prefs: SharedPreferences, enable: Boolean, strict: Boolean = false): Boolean {
        val targets = withContext(Dispatchers.Main) {
            when {
                !checkBackendReady(context) -> null
                !enable -> EnableTargets(emptyList(), emptyList())
                else -> enableTargets(context, prefs)
            }
        } ?: return false
        return if (enable) enable(context, prefs, targets, strict) else disable(context, prefs)
    }

    suspend fun applyDelta(
        context: Context,
        prefs: SharedPreferences,
        keys: List<String>,
        block: Boolean,
        syncSelection: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val targets = deltaTargets(context, prefs, keys, block)
        if (targets.isEmpty()) return@withContext false
        val toApply = if (block && syncSelection) modeAdapted(context, prefs, targets) else targets
        stateLock.withLock {
            val executor = ShellExecutorProvider.forContext(context)
            if (block && !executor.exec(FirewallCommands.CHAIN3_ENABLE).isEffectivelySuccess) {
                return@withLock false
            }
            val results = executor.execBatch(FirewallCommands.networkingAll(toApply, !block))
            logFailures(context, toApply, results)
            val applied = toApply.filterIndexed { index, _ -> results[index].isEffectivelySuccess }
            writeSets(prefs, applied, targets - (toApply - applied.toSet()).toSet(), block, syncSelection)
            if (syncSelection) ProfilesStore.reconcileActive(context)
            if (block && syncSelection && !loadFirewallEnabled(prefs)) {
                saveFirewallEnabled(context, prefs, true)
            }
            if (!block && !loadFirewallEnabled(prefs)) {
                executor.exec(FirewallCommands.CHAIN3_DISABLE)
            }
            applied.size == toApply.size
        }
    }

    private fun deltaTargets(context: Context, prefs: SharedPreferences, keys: List<String>, block: Boolean): List<String> {
        val vpn = WorkingMode.of(context) == WorkingMode.VPN
        val candidates = keys.map { AppKey.normalize(it) }.flatMap { sharedUidKeys(context, it) }.distinct()
            .filterNot { isSelfOrBackend(context, it) || (vpn && AppKey.isSecondary(it) && !HelperReceiver.covers(prefs, it)) }
        return if (block) candidates.filter { PerUidFirewall.isBlockableKey(context, it) } else candidates
    }

    fun isBlockListed(prefs: SharedPreferences, key: String): Boolean =
        (key in prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty()) != (firewallMode(prefs) == FirewallMode.WHITELIST)

    fun isToggleable(context: Context, prefs: SharedPreferences, key: String): Boolean =
        deltaTargets(context, prefs, listOf(key), true).isNotEmpty()

    suspend fun toggleApp(context: Context, prefs: SharedPreferences, key: String) {
        val block = !isBlockListed(prefs, key)
        val enabled = stateLock.withLock {
            loadFirewallEnabled(prefs).also { on ->
                if (!on) prefs.edit().putSelection(prefs, deltaTargets(context, prefs, listOf(key), block), block).apply()
            }
        }
        if (!enabled) {
            ProfilesStore.reconcileActive(context)
            return
        }
        context.sendBroadcast(Intent(context, FirewallControlReceiver::class.java).apply {
            action = MainActivity.ACTION_FIREWALL_CONTROL
            putExtra(MainActivity.EXTRA_FIREWALL_ENABLED, block)
            putExtra(MainActivity.EXTRA_PACKAGES_CSV, key)
        })
    }

    suspend fun setBlockScope(context: Context, prefs: SharedPreferences, key: String, scope: String?): Boolean = withContext(Dispatchers.IO) {
        stateLock.withLock {
            val edit = prefs.edit()
            listOf(MainActivity.KEY_MOBILE_ONLY_APPS, MainActivity.KEY_WIFI_ONLY_APPS).forEach {
                val keys = prefs.getStringSet(it, emptySet()).orEmpty()
                edit.putStringSet(it, if (it == scope) keys + key else keys - key)
            }
            edit.apply()
            val affected = loadActivePackages(prefs).filter { AppKey.packageOf(it) == AppKey.packageOf(key) }
            if (affected.isEmpty()) return@withLock true
            if (WorkingMode.of(context) == WorkingMode.VPN) return@withLock FirewallVpnService.apply(context) {}
            val executor = ShellExecutorProvider.forContext(context)
            val cleared = executor.execBatch(FirewallCommands.unblockAll(affected))
            val unblocked = affected.filterIndexed { index, _ -> cleared[index].isEffectivelySuccess }
            val blocked = executor.execBatch(FirewallCommands.blockAll(unblocked))
            val lost = unblocked.filterIndexed { index, _ -> !blocked[index].isEffectivelySuccess }
            if (lost.isNotEmpty()) saveActivePackages(prefs, loadActivePackages(prefs) - lost.toSet())
            lost.isEmpty() && unblocked.size == affected.size
        }
    }

    private fun modeAdapted(context: Context, prefs: SharedPreferences, keys: List<String>): List<String> =
        FirewallTargets.effectiveBlockList(
            firewallMode(prefs),
            keys,
            ScreenLockModeReceiver.isDeviceLocked(context),
            FirewallTargets.parseAppModes(prefs.getString(MainActivity.KEY_APP_MODES, "{}"))
        )

    private fun writeSets(prefs: SharedPreferences, applied: List<String>, selection: List<String>, block: Boolean, syncSelection: Boolean) {
        val active = loadActivePackages(prefs).toMutableSet()
        if (block) active.addAll(applied) else active.removeAll(applied.toSet())
        val edit = prefs.edit()
            .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, active)
            .putLong(MainActivity.KEY_FIREWALL_SAVED_ELAPSED, SystemClock.elapsedRealtime())
            .putLong(MainActivity.KEY_FIREWALL_UPDATE_TS, System.currentTimeMillis())
        if (syncSelection) edit.putSelection(prefs, selection, block)
        edit.apply()
    }

    private fun SharedPreferences.Editor.putSelection(prefs: SharedPreferences, keys: List<String>, block: Boolean): SharedPreferences.Editor {
        val selected = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty()
        val next = if (block != (firewallMode(prefs) == FirewallMode.WHITELIST)) selected + keys else selected - keys.toSet()
        return putStringSet(MainActivity.KEY_SELECTED_APPS, next).putInt(MainActivity.KEY_SELECTED_COUNT, next.size)
    }

    private suspend fun enable(context: Context, prefs: SharedPreferences, targets: EnableTargets, strict: Boolean): Boolean = withContext(Dispatchers.IO) {
        val mode = firewallMode(prefs)
        val executor = ShellExecutorProvider.forContext(context)
        val successful = mutableListOf<String>()
        val stuck = mutableListOf<String>()
        var nothingApplied = false
        stateLock.withLock {
            val chainOk = executor.exec(FirewallCommands.CHAIN3_ENABLE).isEffectivelySuccess
            if (chainOk) {
                val toBlock = modeAdapted(context, prefs, targets.block).distinct().filterNot { isSelfOrBackend(context, it) }
                val toAllow = targets.allow.filterNot { isSelfOrBackend(context, it) }
                val stale = (loadActivePackages(prefs) - toBlock.toSet()).toList()
                val cleared = executor.execBatch(FirewallCommands.unblockAll(stale + toAllow))
                stale.forEachIndexed { index, pkg -> if (!cleared[index].isEffectivelySuccess) stuck.add(pkg) }
                val results = executor.execBatch(FirewallCommands.blockAll(toBlock))
                logFailures(context, toBlock, results)
                toBlock.forEachIndexed { index, pkg -> if (results[index].isEffectivelySuccess) successful.add(pkg) }
                nothingApplied = toBlock.isNotEmpty() && successful.isEmpty()
            }

            if (chainOk && !(strict && nothingApplied) && (successful.isNotEmpty() || mode.allowsDynamicSelection())) {
                saveFirewallEnabled(context, prefs, true)
                saveActivePackages(prefs, (successful + stuck).toSet())
                if (prefs.getBoolean(FloatingButtonService.KEY_FLOATING_BUTTON_ENABLED, false)) {
                    withContext(Dispatchers.Main) { FloatingButtonService.start(context) }
                }
                true
            } else {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, context.getString(R.string.failed_to_enable_firewall), Toast.LENGTH_SHORT).show()
                }
                false
            }
        }
    }

    private suspend fun disable(context: Context, prefs: SharedPreferences): Boolean = withContext(Dispatchers.IO) {
        val mode = firewallMode(prefs)
        stateLock.withLock {
            val toUnblock = loadActivePackages(prefs).toMutableList()
            if (mode.requiresForegroundDetection()) {
                val currentFgApp = prefs.getString(MainActivity.KEY_SMART_FOREGROUND_APP, null)
                if (!currentFgApp.isNullOrEmpty() && !toUnblock.contains(currentFgApp)) toUnblock.add(currentFgApp)
            }
            val executor = ShellExecutorProvider.forContext(context)
            val targets = toUnblock.filterNot { isSelfOrBackend(context, it) }
            val results = executor.execBatch(FirewallCommands.unblockAll(targets))
            logFailures(context, targets, results)
            val chainOk = executor.exec(FirewallCommands.CHAIN3_DISABLE).isEffectivelySuccess
            if (mode.requiresForegroundDetection()) {
                prefs.edit()
                    .putString(MainActivity.KEY_SMART_FOREGROUND_APP, "")
                    .putStringSet(MainActivity.KEY_ACTIVE_PACKAGES, emptySet())
                    .apply()
            }

            val ok = chainOk && results.all { it.isEffectivelySuccess }
            if (ok) {
                saveFirewallEnabled(context, prefs, false)
                saveActivePackages(prefs, emptySet())
            } else {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, context.getString(R.string.failed_to_disable_firewall), Toast.LENGTH_SHORT).show()
                }
            }
            ok
        }
    }

    private fun sharedUidKeys(context: Context, key: String): List<String> {
        val pm = context.packageManager
        val uid = runCatching { pm.getApplicationInfo(AppKey.packageOf(key), 0).uid }.getOrNull() ?: return listOf(key)
        val packages = pm.getPackagesForUid(AppIds.appIdOf(uid)) ?: return listOf(key)
        return packages.map { AppKey.of(AppKey.userIdOf(key), it) }
    }

    private fun isSelfOrBackend(context: Context, key: String): Boolean =
        key == context.packageName || ShizukuPackageResolver.isShizukuPackage(context, key)

    private fun logFailures(context: Context, keys: List<String>, results: List<ShellResult>) {
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(MainActivity.KEY_WORKING_MODE, null) != "LADB") return
        keys.forEachIndexed { index, key ->
            val result = results[index]
            if (result.isEffectivelySuccess) return@forEachIndexed
            val detail = result.stderr.ifBlank { result.stdout }.trim().ifEmpty { "exit=${result.exitCode}" }
            LadbLogStore.append(context, "Firewall daemon failure: $key | $detail")
        }
    }

    suspend fun switchWorkingMode(context: Context, prefs: SharedPreferences, mode: WorkingMode): Boolean {
        val old = WorkingMode.of(context)
        val live = loadFirewallEnabled(prefs) && WorkingMode.VPN in listOf(old, mode)
        if (live && !(checkBackendReady(context, mode = mode) && toggle(context, prefs, false))) return false
        val previousMode = prefs.getString(MainActivity.KEY_FIREWALL_MODE, null)
        setWorkingMode(context, prefs, mode)
        if (mode == WorkingMode.VPN && old != mode && lockedInVpn(firewallMode(prefs))) {
            prefs.edit().putString(MainActivity.KEY_FIREWALL_MODE, FirewallMode.ADAPTIVE.name)
                .putBoolean(MainActivity.KEY_SKIP_ENABLE_CONFIRM, true)
                .apply()
        }
        if (!live || toggle(context, prefs, true, strict = true)) return true
        setWorkingMode(context, prefs, old)
        prefs.edit().putString(MainActivity.KEY_FIREWALL_MODE, previousMode).apply()
        toggle(context, prefs, true)
        return false
    }

    fun setWorkingMode(context: Context, prefs: SharedPreferences, mode: WorkingMode) {
        val vpn = mode == WorkingMode.VPN
        val all = prefs.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty() +
            prefs.getStringSet(MainActivity.KEY_VPN_PARKED_APPS, emptySet()).orEmpty()
        val parked = all.filterTo(mutableSetOf()) {
            if (vpn) AppKey.isSecondary(it) && !HelperReceiver.covers(prefs, it) else PerUidFirewall.requiresUidPath(context, it)
        }
        val next = all - parked
        val edit = prefs.edit()
            .putString(MainActivity.KEY_WORKING_MODE, mode.name)
            .putStringSet(MainActivity.KEY_SELECTED_APPS, next)
            .putInt(MainActivity.KEY_SELECTED_COUNT, next.size)
            .putStringSet(MainActivity.KEY_VPN_PARKED_APPS, parked)
        if (vpn && !loadFirewallEnabled(prefs)) edit.remove(MainActivity.KEY_FIREWALL_ENABLED)
        edit.apply()
    }

    fun shizukuReady(): Boolean = runCatching {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun lockedInVpn(mode: FirewallMode): Boolean = mode.unavailableInVpn() && !shizukuReady()

    fun checkBackendReady(context: Context, showToast: Boolean = true, mode: WorkingMode = WorkingMode.of(context)): Boolean {
        val error = when (mode.name) {
            "ROOT" -> if (RootShellExecutor.hasRootAccess()) 0 else R.string.root_not_found_message
            "LADB" -> if (PersistentDaemonManager(context).isDaemonRunning()) 0 else R.string.daemon_not_running
            "VPN" -> 0
            else -> when {
                !runCatching { Shizuku.pingBinder() }.getOrDefault(false) -> R.string.shizuku_not_running
                runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false) -> 0
                else -> R.string.shizuku_permission_required
            }
        }
        if (error != 0 && showToast) Toast.makeText(context, context.getString(error), Toast.LENGTH_SHORT).show()
        return error == 0
    }
}
