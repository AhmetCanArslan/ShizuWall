package com.arslan.shizuwall.daemon

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.IBinder
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.arslan.shizuwall.AdbPortFinder
import com.arslan.shizuwall.AdbPortListener
import com.arslan.shizuwall.R
import com.arslan.shizuwall.WorkingMode
import com.arslan.shizuwall.ladb.LadbManager
import com.arslan.shizuwall.ui.MainActivity
import com.arslan.shizuwall.utils.FirewallUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.NetworkInterface
import kotlin.coroutines.resume

class LadbStartService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var attempt: Job? = null
    private var enableFirewall = false

    private val wifi = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (attempt?.isActive != true) attempt = scope.launch { run() }
        }

        override fun onLost(network: Network) {
            attempt?.cancel()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, getString(R.string.ladb_waiting_wifi_title), NotificationManager.IMPORTANCE_LOW))
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.ladb_waiting_wifi_title))
            .setContentText(getString(R.string.ladb_waiting_wifi_message))
            .setStyle(NotificationCompat.BigTextStyle().bigText(getString(R.string.ladb_waiting_wifi_message)))
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        getSystemService(ConnectivityManager::class.java).registerNetworkCallback(request, wifi)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        enableFirewall = enableFirewall || intent?.getBooleanExtra(EXTRA_ENABLE, false) == true
        return START_REDELIVER_INTENT
    }

    override fun onDestroy() {
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(wifi) }
        scope.cancel()
        super.onDestroy()
    }

    private fun wanted() = WorkingMode.of(this) == WorkingMode.LADB &&
        getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE).getBoolean(MainActivity.KEY_APPLY_ROOT_RULES_AFTER_REBOOT, false)

    private suspend fun run() {
        val daemon = PersistentDaemonManager(this)
        var rounds = 0
        while (wanted() && !daemon.isDaemonRunning() && !start(daemon) && ++rounds < START_ROUNDS) delay(RETRY_DELAY_MS)
        if (enableFirewall && wanted() && daemon.isDaemonRunning()) {
            FirewallUtils.toggle(this, getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE), true)
        }
        stopSelf()
    }

    private suspend fun start(daemon: PersistentDaemonManager): Boolean {
        Settings.Global.putInt(contentResolver, Settings.Global.ADB_ENABLED, 1)
        Settings.Global.putLong(contentResolver, ADB_ALLOWED_CONNECTION_TIME, 0L)
        Settings.Global.putInt(contentResolver, ADB_WIFI_ENABLED, 1)
        val refused = mutableSetOf<Int>()
        repeat(CONNECT_ATTEMPTS) { attempt ->
            delay(attempt * CONNECT_BACKOFF_MS)
            if (!wanted()) return false
            val (host, port) = withTimeoutOrNull(DISCOVERY_TIMEOUT_MS) { discover(refused) } ?: return false
            LadbManager.getInstance(this).saveConnectConfig(host, port)
            if (daemon.installDaemon {}) return true
            refused += port
        }
        return false
    }

    private suspend fun discover(refused: Set<Int>): Pair<String, Int> = suspendCancellableCoroutine { cont ->
        val local = NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }.mapNotNull { it.hostAddress }.toSet()
        lateinit var finder: AdbPortFinder
        finder = AdbPortFinder(this, object : AdbPortListener {
            override fun onPairingPortFound(host: String, port: Int) = Unit
            override fun onConnectPortFound(host: String, port: Int) {
                if (host !in local || port in refused || !cont.isActive) return
                finder.stopDiscovery()
                cont.resume(host to port)
            }
        })
        cont.invokeOnCancellation { finder.stopDiscovery() }
        finder.startDiscovery()
    }

    companion object {
        private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
        private const val ADB_ALLOWED_CONNECTION_TIME = "adb_allowed_connection_time"
        private const val CONNECT_ATTEMPTS = 5
        private const val CONNECT_BACKOFF_MS = 2_000L
        private const val EXTRA_ENABLE = "enable"
        private const val CHANNEL_ID = "ladb_start"
        private const val NOTIFICATION_ID = 1002
        private const val START_ROUNDS = 8
        private const val RETRY_DELAY_MS = 15_000L
        private const val DISCOVERY_TIMEOUT_MS = 30_000L

        private fun canWrite(context: Context) =
            context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

        suspend fun grantSecureSettings(context: Context): Boolean {
            if (!LadbManager.getInstance(context).isPaired()) return false
            if (canWrite(context) || !PersistentDaemonManager(context).isDaemonRunning()) return canWrite(context)
            DaemonShellExecutor(context).exec("pm grant ${context.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}")
            return canWrite(context)
        }

        fun start(context: Context, workingMode: String, enabled: Boolean, enableFirewall: Boolean): Boolean {
            if (!enabled || WorkingMode.fromName(workingMode) != WorkingMode.LADB || !canWrite(context) || !LadbManager.getInstance(context).isPaired()) return false
            context.startForegroundService(Intent(context, LadbStartService::class.java).putExtra(EXTRA_ENABLE, enableFirewall))
            return true
        }
    }
}
