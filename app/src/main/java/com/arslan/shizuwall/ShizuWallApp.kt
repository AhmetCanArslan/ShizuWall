package com.arslan.shizuwall

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.net.VpnService
import android.os.SystemClock
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import com.arslan.shizuwall.receivers.FirewallControlReceiver
import com.arslan.shizuwall.receivers.HelperReceiver
import com.arslan.shizuwall.shizuku.ShizukuShellExecutor
import com.arslan.shizuwall.ui.MainActivity
import com.arslan.shizuwall.utils.FirewallUtils
import com.arslan.shizuwall.vpn.FirewallVpnService
import com.arslan.shizuwall.widgets.AppToggleWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import rikka.shizuku.Shizuku

class ShizuWallApp : Application() {

    @Volatile private var startedActivities = 0

    private val appWidgetListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            MainActivity.KEY_SELECTED_APPS, MainActivity.KEY_FIREWALL_ENABLED, MainActivity.KEY_FIREWALL_MODE -> AppToggleWidgetProvider.refreshAll(this)
        }
    }

    override fun onCreate() {
        super.onCreate()
        AppCompatDelegate.setDefaultNightMode(getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE).getInt(MainActivity.KEY_NIGHT_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM))
        if (WorkingMode.of(this) == WorkingMode.VPN) {
            val prefs = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
            if (FirewallUtils.loadFirewallEnabled(prefs) && SystemClock.elapsedRealtime() < prefs.getLong(MainActivity.KEY_FIREWALL_SAVED_ELAPSED, 0L)) VpnService.prepare(this)
            FirewallVpnService.apply(this, FirewallUtils.loadFirewallEnabled(prefs)) {}
        }
        getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(appWidgetListener)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { startedActivities++ }
            override fun onActivityStopped(activity: Activity) { startedActivities-- }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val pkg = intent.data?.schemeSpecificPart ?: return
                val returned = when (intent.action) {
                    Intent.ACTION_PACKAGE_CHANGED -> intent.getStringArrayExtra(Intent.EXTRA_CHANGED_COMPONENT_NAME_LIST)?.contains(pkg) == true
                    else -> !intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                }
                if (returned) FirewallUtils.reapply(context, getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE), pkg)
            }
        }, IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (WorkingMode.of(context) != WorkingMode.VPN) return
                CoroutineScope(Dispatchers.IO).launch { FirewallUtils.stateLock.withLock { HelperReceiver.resendAll(context) } }
            }
        }, IntentFilter(Intent.ACTION_PROFILE_ACCESSIBLE))
        try {
            Shizuku.addBinderReceivedListenerSticky {
                CoroutineScope(Dispatchers.IO).launch {
                    runCatching { enableIfShizukuStarted() }.onFailure { Log.w(TAG, "Shizuku start check failed", it) }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to register Shizuku binder listener", t)
        }
    }

    private suspend fun enableIfShizukuStarted() {
        val prefs = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(MainActivity.KEY_WORKING_MODE, WorkingMode.SHIZUKU.name) != WorkingMode.SHIZUKU.name) return
        if (!prefs.getBoolean(MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START, false)) return
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return
        val serverPid = ShizukuShellExecutor().exec("echo \$PPID").stdout.trim()
        if (serverPid.isEmpty()) return
        val serverId = "${Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, 0)}:$serverPid"
        if (prefs.getString(MainActivity.KEY_SHIZUKU_SERVER_ID, null) == serverId) return
        prefs.edit().putString(MainActivity.KEY_SHIZUKU_SERVER_ID, serverId).apply()
        if (startedActivities > 0 || FirewallUtils.loadFirewallEnabled(prefs)) return

        Log.d(TAG, "Shizuku server $serverId started, enabling firewall")
        sendBroadcast(
            Intent(this, FirewallControlReceiver::class.java).apply {
                action = MainActivity.ACTION_FIREWALL_CONTROL
                putExtra(MainActivity.EXTRA_FIREWALL_ENABLED, true)
                putExtra(FirewallControlReceiver.EXTRA_AUTOMATION_EVENT, true)
            }
        )
    }

    companion object {
        private const val TAG = "ShizuWallApp"
    }
}
