package com.arslan.shizuwall.receivers

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Process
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
}
