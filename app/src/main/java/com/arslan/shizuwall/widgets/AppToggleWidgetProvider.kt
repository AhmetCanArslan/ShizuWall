package com.arslan.shizuwall.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.arslan.shizuwall.R
import com.arslan.shizuwall.ui.MainActivity
import com.arslan.shizuwall.utils.AppKey
import com.arslan.shizuwall.utils.CrossUserAppInfo
import com.arslan.shizuwall.utils.FirewallUtils
import com.arslan.shizuwall.utils.UiUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class AppToggleWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetIds.forEach { updateWidget(context, appWidgetManager, it) }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val editor = prefs(context).edit()
        appWidgetIds.forEach { editor.remove(prefKey(it)) }
        editor.apply()
        WidgetTheme.clear(context, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != ACTION_WIDGET_CLICK) return
        val appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)
        val key = prefs(context).getString(prefKey(appWidgetId), null) ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                FirewallUtils.toggleApp(context, prefs(context), key)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private const val ACTION_WIDGET_CLICK = "com.arslan.shizuwall.ACTION_APP_WIDGET_CLICK"

        private fun prefs(context: Context) =
            context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)

        private fun prefKey(appWidgetId: Int) = "app_widget_$appWidgetId"

        fun setApp(context: Context, appWidgetId: Int, key: String) {
            prefs(context).edit().putString(prefKey(appWidgetId), key).apply()
        }

        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            manager.getAppWidgetIds(ComponentName(context, AppToggleWidgetProvider::class.java))
                .forEach { updateWidget(context, manager, it) }
        }

        fun stateIcon(blocked: Boolean): Int =
            if (blocked) R.drawable.ic_widget_network_blocked else R.drawable.ic_widget_network_allowed

        fun updateWidget(context: Context, manager: AppWidgetManager, appWidgetId: Int) {
            val prefs = prefs(context)
            val key = prefs.getString(prefKey(appWidgetId), null) ?: return
            val pkg = AppKey.packageOf(key)
            val userId = AppKey.userIdOf(key)
            val theme = WidgetTheme.of(context, appWidgetId)
            val views = RemoteViews(context.packageName, R.layout.widget_app)

            views.setInt(R.id.widget_profile_layout, "setBackgroundResource", theme.backgroundRes)
            CrossUserAppInfo.icon(context, pkg, userId)?.let {
                views.setImageViewBitmap(R.id.widget_profile_icon, UiUtils.drawableToBitmap(it))
            }
            views.setContentDescription(R.id.widget_profile_icon, CrossUserAppInfo.label(context, pkg, userId) ?: pkg)
            views.setImageViewResource(R.id.widget_icon, stateIcon(FirewallUtils.isBlockListed(prefs, key)))
            views.setInt(R.id.widget_icon, "setImageAlpha", if (FirewallUtils.loadFirewallEnabled(prefs)) 255 else 100)
            theme.applyContent(context, views, R.id.widget_icon)

            val intent = Intent(context, AppToggleWidgetProvider::class.java)
                .setAction(ACTION_WIDGET_CLICK)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            views.setOnClickPendingIntent(
                R.id.widget_profile_layout,
                PendingIntent.getBroadcast(context, appWidgetId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            )
            manager.updateAppWidget(appWidgetId, views)
        }
    }
}
