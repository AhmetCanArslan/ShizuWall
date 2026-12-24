package com.arslan.shizuwall.ui

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.arslan.shizuwall.R
import com.arslan.shizuwall.adapters.SelectedAppsAdapter
import com.arslan.shizuwall.model.AppInfo
import com.arslan.shizuwall.utils.AppKey
import com.arslan.shizuwall.utils.CrossUserAppInfo
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MutedAppsActivity : BaseActivity() {

    private val prefs by lazy { getSharedPreferences(MainActivity.PREF_NAME, MODE_PRIVATE) }
    private val checked = mutableSetOf<String>()
    private lateinit var initial: Set<String>

    private fun mutedKeys(): Set<String> = prefs.getStringSet(MainActivity.KEY_MUTED_ATTEMPT_APPS, emptySet()).orEmpty().toSet()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_muted_apps)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setupSettingsChrome(R.id.mutedAppsRoot, toolbar)
        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }

        initial = savedInstanceState?.getStringArrayList(STATE_INITIAL)?.toSet() ?: mutedKeys()
        checked += savedInstanceState?.getStringArrayList(STATE_CHECKED) ?: initial

        val save = findViewById<MaterialButton>(R.id.btnSaveMutedApps)
        val leave = onBackPressedDispatcher.addCallback(this, enabled = checked != initial) {
            MaterialAlertDialogBuilder(this@MutedAppsActivity)
                .setMessage(R.string.unsaved_changes_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.leave) { _, _ -> finish() }
                .show()
        }
        save.isEnabled = leave.isEnabled
        save.setOnClickListener {
            prefs.edit().putStringSet(MainActivity.KEY_MUTED_ATTEMPT_APPS, mutedKeys() - (initial - checked)).apply()
            finish()
        }

        lifecycleScope.launch {
            val apps = withContext(Dispatchers.IO) {
                initial.map {
                    val pkg = AppKey.packageOf(it)
                    val userId = AppKey.userIdOf(it)
                    AppInfo(CrossUserAppInfo.label(this@MutedAppsActivity, pkg, userId) ?: pkg, pkg, userId = userId)
                }.sortedBy { it.appName.lowercase() }
            }
            findViewById<View>(R.id.mutedAppsLoading).visibility = View.GONE
            if (apps.isEmpty()) findViewById<TextView>(R.id.mutedAppsDescription).setText(R.string.empty_app_list_title)
            findViewById<RecyclerView>(R.id.mutedAppsList).adapter = SelectedAppsAdapter(apps, checked) {
                if (!checked.remove(it.key)) checked += it.key
                leave.isEnabled = checked != initial
                save.isEnabled = leave.isEnabled
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(STATE_INITIAL, ArrayList(initial))
        outState.putStringArrayList(STATE_CHECKED, ArrayList(checked))
    }

    private companion object {
        const val STATE_INITIAL = "initial"
        const val STATE_CHECKED = "checked"
    }
}
