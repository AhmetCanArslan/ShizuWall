package com.arslan.shizuwall.services

import android.content.Context
import android.content.SharedPreferences
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.arslan.shizuwall.R
import com.arslan.shizuwall.profiles.ProfileActivator
import com.arslan.shizuwall.profiles.ProfileIcons
import com.arslan.shizuwall.profiles.ProfilesStore
import com.arslan.shizuwall.ui.MainActivity

class CycleProfileTileService : TileService() {

    private lateinit var prefs: SharedPreferences

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == MainActivity.KEY_PROFILES || key == MainActivity.KEY_ACTIVE_PROFILE_ID) refreshTile()
    }

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)
    }

    override fun onStartListening() {
        super.onStartListening()
        runCatching { prefs.registerOnSharedPreferenceChangeListener(prefsListener) }
        refreshTile()
    }

    override fun onStopListening() {
        super.onStopListening()
        runCatching { prefs.unregisterOnSharedPreferenceChangeListener(prefsListener) }
    }

    override fun onClick() {
        super.onClick()
        val next = ProfilesStore.nextProfile(
            ProfilesStore.getProfiles(this),
            ProfilesStore.activeProfileId(this)
        ) ?: return refreshTile()
        ProfilesStore.setActiveProfileId(this, next.id)
        ProfileActivator.activateAndEnable(applicationContext, next)
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val active = ProfilesStore.activeProfile(this)
        tile.label = getString(R.string.profile_tile_cycle_label)
        tile.subtitle = active?.name
        tile.icon = Icon.createWithResource(this, ProfileIcons.resFor(active?.icon ?: ""))
        tile.state = when {
            ProfilesStore.getProfiles(this).isEmpty() -> Tile.STATE_UNAVAILABLE
            active != null -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.updateTile()
    }
}
