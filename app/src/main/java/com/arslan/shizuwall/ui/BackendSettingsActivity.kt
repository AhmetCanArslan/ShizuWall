package com.arslan.shizuwall.ui

import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import androidx.activity.result.contract.ActivityResultContracts
import android.net.VpnService
import com.arslan.shizuwall.daemon.LadbStartService
import com.arslan.shizuwall.utils.MultiUserApps
import com.arslan.shizuwall.receivers.HelperReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import androidx.lifecycle.lifecycleScope
import android.widget.LinearLayout
import android.util.TypedValue
import android.os.UserManager
import android.os.Process
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.ScaleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.isVisible
import com.arslan.shizuwall.R
import com.arslan.shizuwall.WorkingMode
import com.arslan.shizuwall.shell.RootShellExecutor
import com.arslan.shizuwall.utils.FirewallUtils
import com.arslan.shizuwall.vpn.FirewallVpnService
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.roundToInt

class BackendSettingsActivity : BaseActivity() {

    private lateinit var sharedPreferences: SharedPreferences
    private lateinit var rootView: ViewGroup

    private lateinit var radioGroupWorkingMode: RadioGroup
    private lateinit var radioShizukuMode: RadioButton
    private lateinit var radioLadbMode: RadioButton
    private lateinit var radioRootMode: RadioButton
    private lateinit var cardSetLadb: com.google.android.material.card.MaterialCardView
    private lateinit var layoutSetLadb: android.widget.LinearLayout
    private lateinit var switchAutoEnableOnShizukuStart: androidx.appcompat.widget.SwitchCompat
    private lateinit var cardAutoEnableOnShizukuStart: com.google.android.material.card.MaterialCardView
    private lateinit var switchApplyRootRulesAfterReboot: androidx.appcompat.widget.SwitchCompat
    private lateinit var cardApplyRootRulesAfterReboot: com.google.android.material.card.MaterialCardView
    private lateinit var switchBlockedAttempts: androidx.appcompat.widget.SwitchCompat

    private var autoEnablePreviousState: Boolean = false
    private var rootReapplyPreviousState: Boolean = false
    private var suppressWorkingModeListener = false

    private val modeRadios = mapOf(
        WorkingMode.SHIZUKU to R.id.radioShizukuMode,
        WorkingMode.LADB to R.id.radioLadbMode,
        WorkingMode.ROOT to R.id.radioRootMode,
        WorkingMode.VPN to R.id.radioVpnMode
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        sharedPreferences = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)

        enableEdgeToEdge()
        setContentView(R.layout.activity_settings_backend)

        rootView = findViewById(R.id.backendSettingsRoot)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setupSettingsChrome(R.id.backendSettingsRoot, toolbar)

        radioGroupWorkingMode = findViewById(R.id.radioGroupWorkingMode)
        radioShizukuMode = findViewById(R.id.radioShizukuMode)
        radioLadbMode = findViewById(R.id.radioLadbMode)
        radioRootMode = findViewById(R.id.radioRootMode)
        cardSetLadb = findViewById(R.id.cardSetLadb)
        layoutSetLadb = findViewById(R.id.layoutSetLadb)
        switchAutoEnableOnShizukuStart = findViewById(R.id.switchAutoEnableOnShizukuStart)
        cardAutoEnableOnShizukuStart = findViewById(R.id.cardAutoEnableOnShizukuStart)
        switchApplyRootRulesAfterReboot = findViewById(R.id.switchApplyRootRulesAfterReboot)
        cardApplyRootRulesAfterReboot = findViewById(R.id.cardApplyRootRulesAfterReboot)
        switchBlockedAttempts = findViewById(R.id.switchBlockedAttempts)

        loadSettings()
        setupModeIcons()
        setupListeners()
    }

    private val vpnConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode != RESULT_OK) return@registerForActivityResult
        checkWorkingModeRadio(WorkingMode.VPN)
        commitWorkingMode(WorkingMode.VPN)
    }

    private fun loadSettings() {
        switchAutoEnableOnShizukuStart.isChecked = sharedPreferences.getBoolean(MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START, false)
        switchApplyRootRulesAfterReboot.isChecked = sharedPreferences.getBoolean(MainActivity.KEY_APPLY_ROOT_RULES_AFTER_REBOOT, false)
        switchBlockedAttempts.isChecked = sharedPreferences.getBoolean(MainActivity.KEY_NOTIFY_BLOCKED_ATTEMPTS, false)
        if (switchApplyRootRulesAfterReboot.isChecked && WorkingMode.of(this) == WorkingMode.LADB) lifecycleScope.launch {
            if (!LadbStartService.grantSecureSettings(this@BackendSettingsActivity)) switchApplyRootRulesAfterReboot.isChecked = false
        }

        val workingMode = WorkingMode.of(this)
        checkWorkingModeRadio(workingMode)
        updateWorkingModeDependentUi(workingMode, restoreAutoEnable = false)
    }

    private fun setupListeners() {
        switchAutoEnableOnShizukuStart.setOnCheckedChangeListener { _, isChecked ->
            sharedPreferences.edit().putBoolean(MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START, isChecked).apply()
            setResult(RESULT_OK)
        }

        switchApplyRootRulesAfterReboot.setOnCheckedChangeListener { _, isChecked ->
            sharedPreferences.edit().putBoolean(MainActivity.KEY_APPLY_ROOT_RULES_AFTER_REBOOT, isChecked).apply()
            setResult(RESULT_OK)
            if (!isChecked) stopService(Intent(this, LadbStartService::class.java))
            if (isChecked && WorkingMode.of(this) == WorkingMode.LADB) lifecycleScope.launch {
                if (!LadbStartService.grantSecureSettings(this@BackendSettingsActivity)) {
                    Toast.makeText(this@BackendSettingsActivity, R.string.ladb_start_on_boot_needs_daemon, Toast.LENGTH_LONG).show()
                    switchApplyRootRulesAfterReboot.isChecked = false
                }
            }
        }

        switchBlockedAttempts.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) checkAndRequestNotificationPermission()
            sharedPreferences.edit()
                .putBoolean(MainActivity.KEY_NOTIFY_BLOCKED_ATTEMPTS, isChecked)
                .apply()
            lifecycleScope.launch(Dispatchers.IO) {
                FirewallVpnService.apply(applicationContext) {}
                FirewallUtils.stateLock.withLock { HelperReceiver.resendAll(applicationContext) }
            }
        }

        findViewById<View>(R.id.btnMutedApps).setOnClickListener {
            startActivity(Intent(this, MutedAppsActivity::class.java))
        }

        radioGroupWorkingMode.setOnCheckedChangeListener { _, checkedId ->
            if (suppressWorkingModeListener) return@setOnCheckedChangeListener

            val currentMode = WorkingMode.of(this)
            val mode = modeRadios.entries.first { it.value == checkedId }.key
            if (mode == currentMode) return@setOnCheckedChangeListener

            if (mode == WorkingMode.ROOT && !RootShellExecutor.hasRootAccess()) {
                showRootNotFoundDialog()
                checkWorkingModeRadio(currentMode)
                return@setOnCheckedChangeListener
            }

            commitWorkingMode(mode)
        }

        layoutSetLadb.setOnClickListener {
            if (!radioLadbMode.isChecked) {
                Toast.makeText(this, getString(R.string.working_mode_select_ladb_prompt), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            try {
                startActivity(Intent(this, com.arslan.shizuwall.LadbSetupActivity::class.java))
            } catch (e: Exception) {
                Toast.makeText(this, getString(R.string.open_ladb_setup), Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.btnBackendMatrix).setOnClickListener { showBackendMatrix() }
        makeCardClickableForSwitch(switchAutoEnableOnShizukuStart)
        makeCardClickableForSwitch(switchApplyRootRulesAfterReboot)
        makeCardClickableForSwitch(switchBlockedAttempts)
    }

    private fun showHelpers() {
        val list = findViewById<LinearLayout>(R.id.layoutVpnHelpers)
        val own = Process.myUserHandle()
        val users = getSystemService(UserManager::class.java).userProfiles.filter { it != own }.map { it.hashCode() }.toSet() +
            sharedPreferences.getStringSet(MainActivity.KEY_HELPER_USERS, emptySet()).orEmpty().map { it.toInt() }
        lifecycleScope.launch {
            val rows = users.sorted().map { it to HelperReceiver.status(this@BackendSettingsActivity, it) }
            findViewById<View>(R.id.tvNoProfiles).isVisible = rows.isEmpty()
            list.removeViews(2, list.childCount - 2)
            rows.forEach { (userId, status) -> list.addView(helperRow(userId, status)) }
        }
    }

    private fun helperRow(userId: Int, status: Int): View {
        val pad = (16 * resources.displayMetrics.density).roundToInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = (64 * resources.displayMetrics.density).roundToInt()
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        listOf(MultiUserApps.userLabel(this, userId) to com.google.android.material.R.style.TextAppearance_Material3_BodyLarge, getString(status) to com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            .forEach { (text, style) -> row.addView(TextView(this).apply { this.text = text; setTextAppearance(style) }) }
        if (status == R.string.helper_status_missing) {
            row.setBackgroundResource(TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId)
            row.setOnClickListener {
                row.isEnabled = false
                lifecycleScope.launch {
                    if (!HelperReceiver.install(this@BackendSettingsActivity, userId)) {
                        Toast.makeText(this@BackendSettingsActivity, HelperReceiver.installError(this@BackendSettingsActivity, userId), Toast.LENGTH_LONG).show()
                    }
                    showHelpers()
                }
            }
        }
        if (status == R.string.helper_status_missing) return row
        row.setPadding(pad, pad / 2, 0, pad / 2)
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(row, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(android.widget.ImageButton(this@BackendSettingsActivity).apply {
                setImageResource(R.drawable.ic_delete_24px)
                contentDescription = getString(R.string.profile_delete)
                setBackgroundResource(TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true) }.resourceId)
                setPadding(pad, pad, pad, pad)
                setOnClickListener {
                    MaterialAlertDialogBuilder(this@BackendSettingsActivity)
                        .setMessage(getString(R.string.helper_remove_confirm, MultiUserApps.userLabel(this@BackendSettingsActivity, userId)))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.profile_delete) { _, _ -> removeHelper(this, userId) }
                        .show()
                }
            })
        }
    }

    private fun removeHelper(button: View, userId: Int) {
        button.isEnabled = false
        lifecycleScope.launch {
            if (!HelperReceiver.uninstall(this@BackendSettingsActivity, userId)) {
                Toast.makeText(this@BackendSettingsActivity, HelperReceiver.installError(this@BackendSettingsActivity, userId), Toast.LENGTH_LONG).show()
            }
            showHelpers()
        }
    }

    private fun setupModeIcons() {
        val iconSize = (24 * resources.displayMetrics.density).roundToInt()
        modeRadios.forEach { (mode, id) ->
            val radio = findViewById<RadioButton>(id)
            val radioDrawable = radio.buttonDrawable ?: return@forEach
            val dx = ((radioDrawable.intrinsicWidth - iconSize) / 2).coerceAtLeast(0)
            val dy = ((radioDrawable.intrinsicHeight - iconSize) / 2).coerceAtLeast(0)
            val icon = AppCompatResources.getDrawable(this, mode.icon)!!.mutate()
            val sizedIcon = LayerDrawable(arrayOf(icon)).apply {
                setLayerSize(0, iconSize, iconSize)
                setLayerInset(0, dx, dy, dx, dy)
            }
            val indicator = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_checked), ScaleDrawable(sizedIcon, Gravity.CENTER, 1f, 1f))
                addState(intArrayOf(), radioDrawable)
                setEnterFadeDuration(MORPH_DURATION)
                setExitFadeDuration(MORPH_DURATION)
                level = MAX_LEVEL
            }
            radio.buttonDrawable = indicator
            radio.setOnCheckedChangeListener { _, isChecked ->
                if (!isChecked) return@setOnCheckedChangeListener
                ValueAnimator.ofInt(0, MAX_LEVEL).apply {
                    duration = MORPH_DURATION.toLong()
                    interpolator = OvershootInterpolator()
                    addUpdateListener { indicator.level = it.animatedValue as Int }
                }.start()
            }
        }
    }

    private fun checkWorkingModeRadio(mode: WorkingMode) {
        suppressWorkingModeListener = true
        radioGroupWorkingMode.check(modeRadios.getValue(mode))
        suppressWorkingModeListener = false
    }

    private fun commitWorkingMode(mode: WorkingMode) {
        val consent = if (mode == WorkingMode.VPN && FirewallUtils.loadFirewallEnabled(sharedPreferences)) VpnService.prepare(this) else null
        if (consent != null) {
            checkWorkingModeRadio(WorkingMode.of(this))
            vpnConsent.launch(consent)
            return
        }
        setRadiosEnabled(false)
        lifecycleScope.launch {
            val switched = withContext(NonCancellable) {
                FirewallUtils.switchWorkingMode(applicationContext, sharedPreferences, mode)
            }
            setRadiosEnabled(true)
            setResult(RESULT_OK)
            if (switched) onWorkingModeSwitched(mode) else checkWorkingModeRadio(WorkingMode.of(this@BackendSettingsActivity))
        }
    }

    private fun setRadiosEnabled(enabled: Boolean) {
        modeRadios.values.forEach { findViewById<RadioButton>(it).isEnabled = enabled }
    }

    private fun onWorkingModeSwitched(mode: WorkingMode) {
        if (mode != WorkingMode.ROOT) RootShellExecutor.shutdown()
        if (mode == WorkingMode.VPN && !sharedPreferences.getBoolean(MainActivity.KEY_SKIP_VPN_INFO, false)) {
            val view = layoutInflater.inflate(R.layout.dialog_shizuku_prompt, null)
            view.findViewById<TextView>(R.id.shizuku_prompt_message_text).setText(R.string.vpn_mode_info)
            val checkbox = view.findViewById<CheckBox>(R.id.shizuku_prompt_do_not_show)
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.working_mode_vpn)
                .setView(view)
                .setPositiveButton(R.string.ok) { _, _ ->
                    if (checkbox.isChecked) sharedPreferences.edit().putBoolean(MainActivity.KEY_SKIP_VPN_INFO, true).apply()
                }
                .show()
        }

        TransitionManager.beginDelayedTransition(rootView, AutoTransition())
        updateWorkingModeDependentUi(mode, restoreAutoEnable = true)
    }

    private fun showBackendMatrix() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.backend_matrix_title)
            .setMessage(R.string.backend_matrix_vpn)
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    private fun showRootNotFoundDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.working_mode_root)
            .setMessage(R.string.root_not_found_message)
            .setPositiveButton(R.string.ok, null)
            .setCancelable(true)
            .show()
    }

    private fun updateWorkingModeDependentUi(mode: WorkingMode, restoreAutoEnable: Boolean) {
        val isLadb = mode == WorkingMode.LADB
        val isShizuku = mode == WorkingMode.SHIZUKU
        val isRoot = mode == WorkingMode.ROOT

        cardSetLadb.visibility = if (isLadb) View.VISIBLE else View.GONE
        findViewById<View>(R.id.cardVpnHelpers).isVisible = mode == WorkingMode.VPN
        findViewById<View>(R.id.cardBlockedAttempts).isVisible = mode == WorkingMode.VPN
        if (mode == WorkingMode.VPN) showHelpers()
        cardAutoEnableOnShizukuStart.visibility = if (isShizuku) View.VISIBLE else View.GONE
        switchAutoEnableOnShizukuStart.isEnabled = isShizuku
        cardApplyRootRulesAfterReboot.visibility = if (isRoot || isLadb) View.VISIBLE else View.GONE
        switchApplyRootRulesAfterReboot.isEnabled = isRoot || isLadb
        findViewById<TextView>(R.id.tvApplyAfterRebootSummary).setText(if (isLadb) R.string.ladb_start_on_boot_description else R.string.apply_root_rules_after_reboot_description)

        if (!isShizuku) {
            autoEnablePreviousState = switchAutoEnableOnShizukuStart.isChecked
            if (switchAutoEnableOnShizukuStart.isChecked) {
                switchAutoEnableOnShizukuStart.isChecked = false
                sharedPreferences.edit().putBoolean(MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START, false).apply()
            }
        } else if (restoreAutoEnable && autoEnablePreviousState) {
            switchAutoEnableOnShizukuStart.isChecked = true
            sharedPreferences.edit().putBoolean(MainActivity.KEY_AUTO_ENABLE_ON_SHIZUKU_START, true).apply()
        }

        if (!isRoot && !isLadb) {
            rootReapplyPreviousState = switchApplyRootRulesAfterReboot.isChecked
            if (switchApplyRootRulesAfterReboot.isChecked) {
                switchApplyRootRulesAfterReboot.isChecked = false
                sharedPreferences.edit().putBoolean(MainActivity.KEY_APPLY_ROOT_RULES_AFTER_REBOOT, false).apply()
            }
        } else if (restoreAutoEnable && rootReapplyPreviousState) {
            switchApplyRootRulesAfterReboot.isChecked = true
            sharedPreferences.edit().putBoolean(MainActivity.KEY_APPLY_ROOT_RULES_AFTER_REBOOT, true).apply()
        }
    }

    companion object {
        private const val MORPH_DURATION = 250
        private const val MAX_LEVEL = 10000
    }
}
