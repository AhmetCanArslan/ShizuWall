package com.arslan.shizuwall.ui

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.arslan.shizuwall.R
import com.arslan.shizuwall.WorkingMode
import com.arslan.shizuwall.receivers.HelperReceiver
import com.arslan.shizuwall.security.AppLock
import com.arslan.shizuwall.utils.FirewallUtils
import com.arslan.shizuwall.vpn.FirewallVpnService
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

open class BaseActivity : AppCompatActivity() {
    protected open val bypassAppLock = false
    private var currentFont: String? = null
    private var currentDynamicColor: Boolean = true
    private var currentAmoledBlack: Boolean = false
    private var currentMonochrome: Boolean = false

    companion object {
        private var shouldAnimateFadeIn = false

        fun requestFadeInAnimation() {
            shouldAnimateFadeIn = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (shouldAnimateFadeIn) {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            } else {
                @Suppress("DEPRECATION")
                overridePendingTransition(0, 0)
            }
        }
        
        val prefs = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        currentFont = prefs.getString(MainActivity.KEY_SELECTED_FONT, "default") ?: "default"
        currentDynamicColor = prefs.getBoolean(MainActivity.KEY_USE_DYNAMIC_COLOR, true)
        currentAmoledBlack = isAmoledActive(prefs)
        currentMonochrome = prefs.getBoolean(MainActivity.KEY_USE_MONOCHROME, false)

        val themeRes = when {
            currentAmoledBlack && currentFont == "ndot" -> R.style.Theme_ShizuWall_Amoled_Ndot
            currentAmoledBlack -> R.style.Theme_ShizuWall_Amoled
            currentFont == "ndot" -> R.style.Theme_ShizuWall_Ndot
            else -> R.style.Theme_ShizuWall
        }
        setTheme(themeRes)
        
        super.onCreate(savedInstanceState)

        if (currentDynamicColor && !currentMonochrome) {
            DynamicColors.applyToActivityIfAvailable(this)
        }
        if (currentMonochrome) theme.applyStyle(R.style.ThemeOverlay_ShizuWall_Monochrome, true)

        applyRecentsPrivacy()

        applyRecentsAppearance()
    }

    protected fun setupSettingsChrome(rootId: Int, toolbar: MaterialToolbar) {
        val root = findViewById<View>(rootId)
        if (currentAmoledBlack) root.setBackgroundColor(Color.BLACK)
        toolbar.setNavigationOnClickListener { finish() }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            (toolbar.layoutParams as ViewGroup.MarginLayoutParams).topMargin = systemBars.top
            toolbar.requestLayout()
            view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, systemBars.bottom)
            insets
        }
    }

    protected fun makeCardClickableForSwitch(switch: SwitchCompat) {
        val parent = switch.parent as? View ?: return
        val typedValue = android.util.TypedValue()
        if (theme.resolveAttribute(android.R.attr.selectableItemBackground, typedValue, true)) {
            parent.setBackgroundResource(typedValue.resourceId)
        }
        parent.isClickable = true
        parent.isFocusable = true
        parent.setOnClickListener { if (switch.isEnabled) switch.performClick() }
    }

    protected fun setupBlockedAttemptsCard() {
        val prefs = getSharedPreferences(MainActivity.PREF_NAME, MODE_PRIVATE)
        val switch = findViewById<SwitchCompat>(R.id.switchBlockedAttempts)
        switch.isChecked = prefs.getBoolean(MainActivity.KEY_NOTIFY_BLOCKED_ATTEMPTS, false)
        switch.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) checkAndRequestNotificationPermission()
            prefs.edit().putBoolean(MainActivity.KEY_NOTIFY_BLOCKED_ATTEMPTS, isChecked).apply()
            lifecycleScope.launch(Dispatchers.IO) {
                FirewallVpnService.apply(applicationContext) {}
                FirewallUtils.stateLock.withLock { HelperReceiver.resendAll(applicationContext) }
            }
        }
        findViewById<View>(R.id.btnMutedApps).setOnClickListener { startActivity(Intent(this, MutedAppsActivity::class.java)) }
        makeCardClickableForSwitch(switch)
        findViewById<View>(R.id.cardBlockedAttempts).isVisible = WorkingMode.of(this) == WorkingMode.VPN
    }

    protected fun checkAndRequestNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                val sharedPreferences = getSharedPreferences(MainActivity.PREF_NAME, MODE_PRIVATE)
                val hasAsked = sharedPreferences.getBoolean("has_asked_notif", false)
                if (!hasAsked || androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(this, android.Manifest.permission.POST_NOTIFICATIONS)) {
                    sharedPreferences.edit().putBoolean("has_asked_notif", true).apply()
                    androidx.core.app.ActivityCompat.requestPermissions(this, arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1002)
                } else {
                    val intent = android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                    }
                    startActivity(intent)
                    android.widget.Toast.makeText(this, getString(R.string.notification_permission_background_request), android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun applyRecentsPrivacy() {
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            setRecentsScreenshotEnabled(!AppLock.isEnabled(this))
        }
    }

    private fun applyRecentsAppearance() {
        val surface = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorSurface,
            Color.BLACK
        )
        val opaque = ColorUtils.setAlphaComponent(surface, 255)
        val description = if (android.os.Build.VERSION.SDK_INT >= 33) {
            ActivityManager.TaskDescription.Builder()
                .setBackgroundColor(opaque)
                .setStatusBarColor(opaque)
                .setNavigationBarColor(opaque)
                .build()
        } else {
            @Suppress("DEPRECATION")
            ActivityManager.TaskDescription(null, null as Bitmap?, opaque)
        }
        setTaskDescription(description)
    }

    override fun onStart() {
        super.onStart()
        applyRecentsPrivacy()
        AppLock.onActivityStarted()
        if (!bypassAppLock && AppLock.requiresUnlock(this)) {
            startActivity(
                Intent(this, AppLockActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
    }

    override fun onStop() {
        super.onStop()
        AppLock.onActivityStopped(isChangingConfigurations)
    }

    override fun onContentChanged() {
        super.onContentChanged()
        if (shouldAnimateFadeIn) {
            shouldAnimateFadeIn = false
            val rootView = findViewById<View>(android.R.id.content)
            rootView.alpha = 0f
            rootView.animate()
                .alpha(1f)
                .setDuration(350)
                .setStartDelay(50)
                .start()
        }
    }

    override fun onResume() {
        super.onResume()
        val prefs = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
        val savedFont = prefs.getString(MainActivity.KEY_SELECTED_FONT, "default") ?: "default"
        val savedDynamicColor = prefs.getBoolean(MainActivity.KEY_USE_DYNAMIC_COLOR, true)
        val savedAmoledBlack = isAmoledActive(prefs)
        val savedMonochrome = prefs.getBoolean(MainActivity.KEY_USE_MONOCHROME, false)
        getSystemService(android.app.ActivityManager::class.java).appTasks.forEach { it.setExcludeFromRecents(prefs.getBoolean(MainActivity.KEY_HIDE_FROM_RECENTS, false)) }

        if (savedFont != currentFont || savedDynamicColor != currentDynamicColor || savedAmoledBlack != currentAmoledBlack || savedMonochrome != currentMonochrome) {
            recreateWithAnimation()
        }
    }

    protected fun isAmoledActive(prefs: android.content.SharedPreferences): Boolean =
        prefs.getBoolean(MainActivity.KEY_USE_AMOLED_BLACK, false) && when (androidx.appcompat.app.AppCompatDelegate.getDefaultNightMode()) {
            androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES -> true
            androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO -> false
            else -> applicationContext.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
        }

    protected fun recreateWithAnimation() {
        val rootView = findViewById<View>(android.R.id.content)
        if (rootView != null) {
            rootView.animate()
                .alpha(0f)
                .setDuration(400)
                .withEndAction {
                    shouldAnimateFadeIn = true
                    AppLock.suppressNextRelock()
                    recreate()
                }
                .start()
        } else {
            recreate()
        }
    }
}
