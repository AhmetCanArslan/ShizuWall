package com.arslan.shizuwall.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.arslan.shizuwall.R
import com.arslan.shizuwall.WorkingMode
import com.arslan.shizuwall.shell.ShellExecutorProvider
import com.arslan.shizuwall.trackers.TrackerScanner
import com.arslan.shizuwall.trackers.UadRegistry
import com.arslan.shizuwall.utils.AppIds
import com.arslan.shizuwall.utils.AppKey
import com.arslan.shizuwall.utils.CrossUserAppInfo
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

object AppInfoDialog {

    private val UAD_LEVELS = listOf(
        R.string.uad_recommended to R.color.uad_recommended,
        R.string.uad_advanced to R.color.uad_advanced,
        R.string.uad_expert to R.color.uad_expert,
        R.string.uad_unsafe to R.color.uad_unsafe
    )

    fun show(context: Context, owner: LifecycleOwner, packageName: String, appName: String, userId: Int = 0) {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_app_info, null)

        val iconView = view.findViewById<ImageView>(R.id.infoAppIcon)
        val nameView = view.findViewById<TextView>(R.id.infoAppName)
        val packageView = view.findViewById<TextView>(R.id.infoPackageName)
        val metaView = view.findViewById<TextView>(R.id.infoMeta)
        val loadingView = view.findViewById<View>(R.id.infoTrackerLoading)
        val summaryView = view.findViewById<TextView>(R.id.infoTrackerSummary)
        val listView = view.findViewById<TextView>(R.id.infoTrackerList)
        val noteView = view.findViewById<TextView>(R.id.infoTrackerNote)

        val pm = context.packageManager
        val packageInfo: PackageInfo? = try {
            pm.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }

        nameView.text = appName
        packageView.text = packageName
        iconView.setImageDrawable(CrossUserAppInfo.icon(context, packageName, userId))
        metaView.text = buildMeta(context, packageInfo)
        bindBlockedAttempts(context, view.findViewById(R.id.infoBlockedAttempts), AppKey.of(userId, packageName))

        owner.lifecycleScope.launch {
            val uad = withContext(Dispatchers.IO) { UadRegistry.lookup(context, packageName) } ?: return@launch
            val levelView = view.findViewById<TextView>(R.id.infoUadLevel)
            val descriptionView = view.findViewById<TextView>(R.id.infoUadDescription)
            levelView.text = context.getString(UAD_LEVELS[uad.level].first)
            levelView.setTextColor(context.getColor(UAD_LEVELS[uad.level].second))
            levelView.visibility = View.VISIBLE
            descriptionView.text = uad.description
            descriptionView.visibility = if (uad.description.isEmpty()) View.GONE else View.VISIBLE
        }

        val cachedResult = TrackerScanner.cachedResult(context, packageName, userId)
        if (cachedResult != null) {
            renderTrackers(context, cachedResult, loadingView, summaryView, listView, noteView)
        }

        val dialog = MaterialAlertDialogBuilder(context)
            .setView(view)
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.app_info_open_settings) { _, _ ->
                openDetails(context, owner, packageName, userId)
            }
            .create()
        dialog.show()

        if (cachedResult != null) return

        owner.lifecycleScope.launch {
            val result = TrackerScanner.scan(context, packageName, userId)
            if (!dialog.isShowing) return@launch
            renderTrackers(context, result, loadingView, summaryView, listView, noteView)
        }
    }

    private fun bindBlockedAttempts(context: Context, switch: MaterialSwitch, key: String) {
        val prefs = context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val muted = { prefs.getStringSet(MainActivity.KEY_MUTED_ATTEMPT_APPS, emptySet()).orEmpty() }
        switch.isVisible = WorkingMode.of(context) == WorkingMode.VPN && prefs.getBoolean(MainActivity.KEY_NOTIFY_BLOCKED_ATTEMPTS, false)
        switch.isChecked = key !in muted()
        switch.setOnCheckedChangeListener { _, notify ->
            prefs.edit().putStringSet(MainActivity.KEY_MUTED_ATTEMPT_APPS, if (notify) muted() - key else muted() + key).apply()
        }
    }

    private fun openDetails(context: Context, owner: LifecycleOwner, packageName: String, userId: Int) {
        if (userId == 0) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                        .setData(Uri.fromParts("package", packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
            return
        }
        owner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ShellExecutorProvider.forContext(context)
                        .exec("am start --user $userId -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:$packageName")
                }.getOrNull()
            }
            if (result?.success != true || result.stdout.contains("Error")) {
                Toast.makeText(context, R.string.app_info_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun renderTrackers(
        context: Context,
        result: TrackerScanner.ScanResult,
        loadingView: View,
        summaryView: TextView,
        listView: TextView,
        noteView: TextView
    ) {
        loadingView.visibility = View.GONE
        summaryView.visibility = View.VISIBLE

        when (result) {
            is TrackerScanner.ScanResult.Failed -> {
                summaryView.text = context.getString(R.string.app_info_trackers_failed)
            }

            is TrackerScanner.ScanResult.Success -> {
                val trackers = result.trackers
                if (trackers.isEmpty()) {
                    summaryView.text = context.getString(R.string.app_info_trackers_none)
                } else {
                    summaryView.text =
                        context.getString(R.string.app_info_trackers_count, trackers.size)
                    listView.text = trackers.joinToString("\n") { tracker ->
                        if (tracker.categories.isEmpty()) {
                            "• ${tracker.name}"
                        } else {
                            "• ${tracker.name} (${tracker.categories.joinToString(", ")})"
                        }
                    }
                    listView.visibility = View.VISIBLE
                }
                noteView.text = listOfNotNull(
                    context.getString(R.string.app_info_trackers_note).takeIf { trackers.isNotEmpty() },
                    context.getString(R.string.tracker_data_attribution)
                ).joinToString("\n")
                noteView.visibility = View.VISIBLE
            }
        }
    }

    private fun buildMeta(context: Context, packageInfo: PackageInfo?): String {
        if (packageInfo == null) return context.getString(R.string.app_info_unavailable)

        val dateFormat = DateFormat.getDateInstance(DateFormat.MEDIUM)
        val lines = mutableListOf<String>()

        val version = packageInfo.versionName
        if (!version.isNullOrBlank()) {
            lines.add(context.getString(R.string.app_info_version, version))
        }
        lines.add(
            context.getString(
                R.string.app_info_installed,
                dateFormat.format(Date(packageInfo.firstInstallTime))
            )
        )
        if (packageInfo.lastUpdateTime > packageInfo.firstInstallTime) {
            lines.add(
                context.getString(
                    R.string.app_info_updated,
                    dateFormat.format(Date(packageInfo.lastUpdateTime))
                )
            )
        }
        packageInfo.applicationInfo?.let { appInfo ->
            lines.add(context.getString(R.string.app_info_uid, appInfo.uid))
            lines.add(context.getString(R.string.app_info_sdk, appInfo.targetSdkVersion, appInfo.minSdkVersion))
        }

        val hasInternet = packageInfo.requestedPermissions
            ?.contains(android.Manifest.permission.INTERNET) == true
        lines.add(
            context.getString(
                if (hasInternet) R.string.app_info_internet_yes else R.string.app_info_internet_no
            )
        )

        val uid = packageInfo.applicationInfo?.uid
        if (hasInternet && uid != null && !AppIds.isBlockable(uid) && WorkingMode.of(context) != WorkingMode.VPN) {
            lines.add(context.getString(R.string.app_unsupported_system_uid))
        }

        return lines.joinToString("\n")
    }
}
