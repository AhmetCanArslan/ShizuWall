package com.arslan.shizuwall.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.arslan.shizuwall.FirewallMode
import com.arslan.shizuwall.R
import com.arslan.shizuwall.receivers.FirewallControlReceiver
import com.arslan.shizuwall.receivers.ScreenLockModeReceiver
import com.arslan.shizuwall.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ScreenLockMonitorService : Service() {

    companion object {
        private const val TAG = "ScreenLockMonitorSvc"
        private const val UNLOCK_CHECK_INTERVAL_MS = 500L
        private const val CHANNEL_ID = "screen_lock_mode_channel"
        private const val NOTIFICATION_ID = 4003

        fun sync(context: Context) {
            val appContext = context.applicationContext
            val prefs = appContext.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)

            val enabled = prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false)
            val mode = FirewallMode.fromName(
                prefs.getString(MainActivity.KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name)
            )
            val shouldRun = enabled && mode.watchesScreenLock()

            ScreenLockModeWatchdogWorker.sync(appContext, shouldRun)

            val serviceIntent = Intent(appContext, ScreenLockMonitorService::class.java)
            try {
                if (shouldRun) {
                    appContext.startForegroundService(serviceIntent)
                } else {
                    appContext.stopService(serviceIntent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to sync screen lock monitor service", e)
            }
        }
    }

    private lateinit var prefs: SharedPreferences
    private var receiverRegistered = false
    private val serviceJob = SupervisorJob()
    private val serviceScope = CoroutineScope(Dispatchers.Main.immediate + serviceJob)
    private var pendingLockJob: Job? = null

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            MainActivity.KEY_FIREWALL_ENABLED, MainActivity.KEY_FIREWALL_MODE -> if (!isModeActive()) stopSelf()
            MainActivity.KEY_APP_MODES -> reconcileCurrentState()
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (!isModeActive()) return
            pendingLockJob?.cancel()
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> startLockDelay()
                Intent.ACTION_USER_PRESENT -> setLockBlocked(false)
                Intent.ACTION_SCREEN_ON -> pendingLockJob = serviceScope.launch {
                    while (ScreenLockModeReceiver.isDeviceLocked(context)) delay(UNLOCK_CHECK_INTERVAL_MS)
                    setLockBlocked(false)
                }
            }
        }
    }

    private fun startLockDelay() {
        val delaySeconds = prefs
            .getInt(MainActivity.KEY_SCREEN_LOCK_DELAY_SECONDS, MainActivity.DEFAULT_SCREEN_LOCK_DELAY_SECONDS)
            .coerceIn(2, 10)
        pendingLockJob = serviceScope.launch {
            delay(delaySeconds * 1000L)
            if (isModeActive() && ScreenLockModeReceiver.isDeviceLocked(this@ScreenLockMonitorService)) setLockBlocked(true)
        }
    }

    private fun reconcileCurrentState() {
        if (!isModeActive()) return
        val locked = ScreenLockModeReceiver.isDeviceLocked(this)
        val blocked = ScreenLockModeReceiver.lockTargets(prefs, MainActivity.KEY_ACTIVE_PACKAGES).isNotEmpty()
        if (locked != blocked) setLockBlocked(locked)
    }

    private fun setLockBlocked(block: Boolean) {
        val keys = ScreenLockModeReceiver.lockTargets(prefs, if (block) MainActivity.KEY_SELECTED_APPS else MainActivity.KEY_ACTIVE_PACKAGES)
        if (keys.isEmpty()) return
        sendBroadcast(Intent(this, FirewallControlReceiver::class.java).apply {
            action = MainActivity.ACTION_FIREWALL_CONTROL
            putExtra(MainActivity.EXTRA_FIREWALL_ENABLED, block)
            putExtra(MainActivity.EXTRA_PACKAGES_CSV, keys.joinToString(","))
            putExtra(FirewallControlReceiver.EXTRA_AUTOMATION_EVENT, true)
        })
    }

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
        receiverRegistered = true

        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        Log.d(TAG, "Screen lock monitor started")

        if (!isModeActive()) {
            stopSelf()
        } else {
            reconcileCurrentState()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isModeActive()) {
            stopSelf()
            return START_NOT_STICKY
        }
        reconcileCurrentState()
        return START_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        try {
            prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        } catch (_: Exception) {
        }
        if (receiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (_: Exception) {
            }
        }
        Log.d(TAG, "Screen lock monitor stopped")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun isModeActive(): Boolean {
        val enabled = prefs.getBoolean(MainActivity.KEY_FIREWALL_ENABLED, false)
        val mode = FirewallMode.fromName(
            prefs.getString(MainActivity.KEY_FIREWALL_MODE, FirewallMode.DEFAULT.name)
        )
        return enabled && mode.watchesScreenLock()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.screen_lock_mode_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.screen_lock_mode_notification_channel_description)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_quick_tile)
            .setContentTitle(getString(R.string.screen_lock_mode_notification_title))
            .setContentText(getString(R.string.notification_hold_to_disable))
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}
