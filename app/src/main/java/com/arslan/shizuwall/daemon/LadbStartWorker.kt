package com.arslan.shizuwall.daemon

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import com.arslan.shizuwall.receivers.BootReceiver
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.arslan.shizuwall.AdbPortFinder
import com.arslan.shizuwall.AdbPortListener
import com.arslan.shizuwall.WorkingMode
import com.arslan.shizuwall.ladb.LadbManager
import com.arslan.shizuwall.ui.MainActivity
import com.arslan.shizuwall.utils.FirewallUtils
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.NetworkInterface
import kotlin.coroutines.resume

class LadbStartWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        NotificationManagerCompat.from(context).cancel(BootReceiver.NOTIFICATION_ID)
        if (WorkingMode.of(context) != WorkingMode.LADB) return Result.success()
        val daemon = PersistentDaemonManager(context)
        if (!daemon.isDaemonRunning() && !start(context, daemon)) {
            return if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
        if (inputData.getBoolean(KEY_ENABLE, false)) {
            FirewallUtils.toggle(context, context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE), true)
        }
        return Result.success()
    }

    private suspend fun start(context: Context, daemon: PersistentDaemonManager): Boolean {
        Settings.Global.putInt(context.contentResolver, Settings.Global.ADB_ENABLED, 1)
        Settings.Global.putInt(context.contentResolver, ADB_WIFI_ENABLED, 1)
        val (host, port) = withTimeoutOrNull(DISCOVERY_TIMEOUT_MS) { discover(context) } ?: return false
        LadbManager.getInstance(context).saveConnectConfig(host, port)
        return daemon.installDaemon {}
    }

    private suspend fun discover(context: Context): Pair<String, Int> = suspendCancellableCoroutine { cont ->
        val local = NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }.mapNotNull { it.hostAddress }.toSet()
        lateinit var finder: AdbPortFinder
        finder = AdbPortFinder(context, object : AdbPortListener {
            override fun onPairingPortFound(host: String, port: Int) = Unit
            override fun onConnectPortFound(host: String, port: Int) {
                if (host !in local || !cont.isActive) return
                finder.stopDiscovery()
                cont.resume(host to port)
            }
        })
        cont.invokeOnCancellation { finder.stopDiscovery() }
        finder.startDiscovery()
    }

    companion object {
        private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
        private const val KEY_ENABLE = "enable"
        private const val MAX_ATTEMPTS = 5
        private const val DISCOVERY_TIMEOUT_MS = 30_000L

        private fun canWrite(context: Context) =
            context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

        suspend fun grantSecureSettings(context: Context): Boolean {
            if (canWrite(context) || !PersistentDaemonManager(context).isDaemonRunning()) return canWrite(context)
            DaemonShellExecutor(context).exec("pm grant ${context.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}")
            return canWrite(context)
        }

        fun enqueue(context: Context, workingMode: String, enabled: Boolean, enableFirewall: Boolean): Boolean {
            if (!enabled || WorkingMode.fromName(workingMode) != WorkingMode.LADB || !canWrite(context)) return false
            val request = OneTimeWorkRequestBuilder<LadbStartWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                .setInputData(workDataOf(KEY_ENABLE to enableFirewall))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("ladb-start", ExistingWorkPolicy.REPLACE, request)
            return true
        }
    }
}
