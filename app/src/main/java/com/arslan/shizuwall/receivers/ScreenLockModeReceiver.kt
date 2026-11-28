package com.arslan.shizuwall.receivers

import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import com.arslan.shizuwall.FirewallMode
import com.arslan.shizuwall.firewall.FirewallTargets
import com.arslan.shizuwall.ui.MainActivity

object ScreenLockModeReceiver {

    fun isDeviceLocked(context: Context): Boolean =
        (context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isDeviceLocked ?: false

    fun lockTargets(prefs: SharedPreferences, key: String): List<String> {
        val mode = FirewallMode.fromName(prefs.getString(MainActivity.KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name))
        val appModes = FirewallTargets.parseAppModes(prefs.getString(MainActivity.KEY_APP_MODES, "{}"))
        return (prefs.getStringSet(key, emptySet()) ?: emptySet())
            .map { it.trim() }
            .filter { it.isNotEmpty() && FirewallTargets.followsScreenLock(mode, appModes[it] ?: FirewallTargets.APP_MODE_INHERIT) }
    }
}
