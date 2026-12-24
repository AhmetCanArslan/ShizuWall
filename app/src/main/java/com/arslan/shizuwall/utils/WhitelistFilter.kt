package com.arslan.shizuwall.utils

import com.arslan.shizuwall.model.AppInfo
import com.arslan.shizuwall.ui.MainActivity
import com.arslan.shizuwall.receivers.HelperReceiver
import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.arslan.shizuwall.WorkingMode

object WhitelistFilter {

    data class WhitelistResult(
        val toBlock: List<String>,
        val toAllow: List<String>
    )

    fun isManageable(
        uid: Int,
        enabled: Boolean,
        hasInternet: Boolean,
        isSystem: Boolean,
        showSystemApps: Boolean
    ): Boolean = enabled &&
        hasInternet &&
        AppIds.isBlockable(uid) &&
        (showSystemApps || !isSystem)

    fun compute(context: Context, selectedPkgs: List<String>, showSystemApps: Boolean): WhitelistResult {
        val pm = context.packageManager
        val packages = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS or PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS)
        val selfPkg = context.packageName
        val toBlock = mutableListOf<String>()
        val toAllow = mutableListOf<String>()

        for (pInfo in packages) {
            val appInfo = pInfo.applicationInfo ?: continue
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0

            if (pInfo.packageName == selfPkg) continue
            if (ShizukuPackageResolver.isShizukuPackage(context, pInfo.packageName)) continue

            val hasInet = pInfo.requestedPermissions?.contains(Manifest.permission.INTERNET) == true
            if (!isManageable(appInfo.uid, appInfo.enabled, hasInet, isSystem, showSystemApps)) continue

            if (selectedPkgs.contains(pInfo.packageName)) {
                toAllow.add(pInfo.packageName)
            } else {
                toBlock.add(pInfo.packageName)
            }
        }

        val perProfileSelection = MultiUserApps.isEnabled(context)
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val vpn = WorkingMode.of(context) == WorkingMode.VPN
        val secondary = MultiUserApps.cachedSnapshot(context).apps.filter { !vpn || HelperReceiver.covers(prefs, it.key) }
        for (app in secondary) {
            if (!AppIds.isBlockable(app.uid)) continue
            if (isSelected(selectedPkgs, app, perProfileSelection)) toAllow.add(app.key)
            else toBlock.add(app.key)
        }

        return WhitelistResult(toBlock, toAllow)
    }

    fun isSelected(
        selectedPkgs: List<String>,
        app: MultiUserApps.SecondaryApp,
        perProfileSelection: Boolean
    ): Boolean =
        if (perProfileSelection) selectedPkgs.contains(app.key)
        else selectedPkgs.contains(app.packageName)

    fun blockableApps(context: Context, extraKeys: Set<String> = emptySet()): List<AppInfo> {
        val showSystem = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(MainActivity.KEY_SHOW_SYSTEM_APPS, false)
        val showProfiles = MultiUserApps.isEnabled(context)
        return (compute(context, emptyList(), showSystem).toBlock.filter { showProfiles || !AppKey.isSecondary(it) } + extraKeys)
            .distinct()
            .map {
                val pkg = AppKey.packageOf(it)
                val userId = AppKey.userIdOf(it)
                AppInfo(CrossUserAppInfo.label(context, pkg, userId) ?: pkg, pkg, userId = userId)
            }
            .sortedBy { it.appName.lowercase() }
    }
}
