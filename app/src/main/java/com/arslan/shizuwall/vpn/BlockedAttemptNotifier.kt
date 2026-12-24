package com.arslan.shizuwall.vpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.SystemClock
import android.os.UserHandle
import androidx.core.app.NotificationCompat
import com.arslan.shizuwall.R
import com.arslan.shizuwall.receivers.NotificationActionReceiver
import com.arslan.shizuwall.ui.MainActivity
import com.arslan.shizuwall.utils.AppIds
import com.arslan.shizuwall.utils.AppKey
import com.arslan.shizuwall.utils.MultiUserApps
import com.arslan.shizuwall.utils.UiUtils

object BlockedAttemptNotifier {

    private const val CHANNEL_ID = "blocked_attempts"
    private const val NOTIFICATION_ID_BASE = 4000
    private const val MAX_ACTIVE = 40
    private const val COOLDOWN_MS = 60_000L

    private val notified = HashMap<String, Long>()

    @Synchronized
    fun report(context: Context, key: String, target: String) {
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        if (key in prefs.getStringSet(MainActivity.KEY_MUTED_ATTEMPT_APPS, emptySet()).orEmpty()) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val id = NOTIFICATION_ID_BASE + key.hashCode()
        val now = SystemClock.elapsedRealtime()
        val active = manager.activeNotifications
        val visible = active.any { it.id == id }
        val cooling = notified[key]?.let { now - it < COOLDOWN_MS } ?: false
        if (!visible && (cooling || active.size >= MAX_ACTIVE || !manager.areNotificationsEnabled())) return
        notified[key] = now
        if (!visible) show(context, manager, id, key, target)
    }

    private fun show(context: Context, manager: NotificationManager, id: Int, key: String, target: String) {
        val pm = context.packageManager
        val userId = AppKey.userIdOf(key)
        val user = UserHandle.getUserHandleForUid(userId * AppIds.PER_USER_RANGE)
        val app = runCatching {
            context.getSystemService(LauncherApps::class.java).getApplicationInfo(AppKey.packageOf(key), 0, user)
        }.getOrNull()
        val openIntent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_FOCUS_APP, key)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val action = { name: String ->
            PendingIntent.getBroadcast(
                context, id,
                Intent(context, NotificationActionReceiver::class.java).setAction(name)
                    .putExtra(NotificationActionReceiver.EXTRA_PACKAGE_NAME, key)
                    .putExtra("notification_id", id),
                flags
            )
        }
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.blocked_attempts), NotificationManager.IMPORTANCE_LOW)
        )
        manager.notify(
            id,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_quick_tile)
                .setLargeIcon(app?.let { UiUtils.drawableToBitmap(pm.getUserBadgedIcon(pm.getApplicationIcon(it), user)) })
                .setContentTitle(context.getString(R.string.blocked_attempt_title, app?.let { pm.getApplicationLabel(it) } ?: AppKey.packageOf(key)))
                .setContentText(if (userId == 0) target else "${MultiUserApps.userLabel(context, userId)} · $target")
                .setContentIntent(PendingIntent.getActivity(context, id, openIntent, flags))
                .setAutoCancel(true)
                .addAction(0, context.getString(R.string.allow_app), action(NotificationActionReceiver.ACTION_ALLOW_BLOCKED))
                .addAction(0, context.getString(R.string.blocked_attempt_mute), action(NotificationActionReceiver.ACTION_MUTE_ATTEMPTS))
                .build()
        )
    }
}
