package com.arslan.shizuwall.profiles

import android.content.Context
import android.content.SharedPreferences
import com.arslan.shizuwall.FirewallMode
import com.arslan.shizuwall.WorkingMode
import com.arslan.shizuwall.firewall.FirewallTargets
import com.arslan.shizuwall.model.Profile
import com.arslan.shizuwall.ui.MainActivity
import com.arslan.shizuwall.utils.FirewallUtils
import org.json.JSONArray
import java.util.UUID


object ProfilesStore {

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE)

    fun getProfiles(context: Context): List<Profile> = getProfiles(prefs(context))

    fun getProfiles(prefs: SharedPreferences): List<Profile> =
        decode(prefs.getString(MainActivity.KEY_PROFILES, null))

    private fun saveProfiles(prefs: SharedPreferences, profiles: List<Profile>) {
        prefs.edit().putString(MainActivity.KEY_PROFILES, encode(profiles)).apply()
    }

    internal fun decode(raw: String?): List<Profile> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { Profile.fromJson(it) }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    internal fun encode(profiles: List<Profile>): String {
        val arr = JSONArray()
        profiles.forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    internal fun matches(profile: Profile, config: CapturedConfig): Boolean =
        profile.packages == config.packages &&
            profile.firewallMode == config.firewallMode &&
            profile.showSystemApps == config.showSystemApps &&
            FirewallTargets.parseAppModes(profile.appModesJson) ==
            FirewallTargets.parseAppModes(config.appModesJson)

    internal fun withoutPackages(profiles: List<Profile>, keys: Set<String>): List<Profile> {
        if (keys.isEmpty()) return profiles
        return profiles.map { it.copy(packages = it.packages - keys) }
    }

    fun dropPackages(context: Context, keys: Set<String>) {
        if (keys.isEmpty()) return
        val p = prefs(context)
        val current = getProfiles(p)
        val scrubbed = withoutPackages(current, keys)
        if (scrubbed == current) return
        saveProfiles(p, scrubbed)
    }

    fun getById(context: Context, id: String): Profile? =
        getProfiles(context).firstOrNull { it.id == id }

    fun getByName(context: Context, name: String, exceptId: String? = null): Profile? =
        getProfiles(context).firstOrNull { it.id != exceptId && it.name.equals(name, ignoreCase = true) }

    fun activeProfileId(context: Context): String? =
        prefs(context).getString(MainActivity.KEY_ACTIVE_PROFILE_ID, null)?.takeIf { it.isNotBlank() }

    fun setActiveProfileId(context: Context, id: String?) {
        prefs(context).edit().apply {
            if (id.isNullOrBlank()) remove(MainActivity.KEY_ACTIVE_PROFILE_ID)
            else putString(MainActivity.KEY_ACTIVE_PROFILE_ID, id).putString(MainActivity.KEY_LAST_PROFILE_ID, id)
            apply()
        }
    }

    fun create(
        context: Context,
        name: String,
        packages: Set<String>,
        firewallMode: String,
        appModesJson: String,
        showSystemApps: Boolean
    ): Profile {
        val profile = Profile(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            packages = packages,
            firewallMode = firewallMode,
            appModesJson = appModesJson,
            showSystemApps = showSystemApps,
            createdAt = System.currentTimeMillis()
        )
        val p = prefs(context)
        saveProfiles(p, getProfiles(p) + profile)
        return profile
    }

    fun update(context: Context, profile: Profile) {
        val p = prefs(context)
        val updated = getProfiles(p).map { if (it.id == profile.id) profile else it }
        saveProfiles(p, updated)
    }

    fun activeProfile(context: Context): Profile? =
        activeProfileId(context)?.let { getById(context, it) }

    internal fun nextProfile(profiles: List<Profile>, activeId: String?): Profile? =
        if (profiles.isEmpty()) null
        else profiles[(profiles.indexOfFirst { it.id == activeId } + 1) % profiles.size]

    fun reconcileActive(context: Context): Boolean {
        val active = activeProfileId(context)
        val id = active ?: lastProfileId(context) ?: return false
        val matched = getById(context, id)?.let { matches(it, captureCurrent(context)) } == true
        if (matched == (active != null)) return false
        setActiveProfileId(context, id.takeIf { matched })
        FirewallUtils.notifyProfileSurfaces(context)
        return true
    }

    private fun lastProfileId(context: Context): String? =
        prefs(context).getString(MainActivity.KEY_LAST_PROFILE_ID, null)

    fun editedProfileId(context: Context): String? {
        if (activeProfileId(context) != null) return null
        val profile = lastProfileId(context)?.let { getById(context, it) }
        return profile?.takeUnless { matches(it, captureCurrent(context)) }?.id
    }

    fun setIcon(context: Context, id: String, iconKey: String) {
        getById(context, id)?.let { update(context, it.copy(icon = iconKey)) }
    }

    fun rename(context: Context, id: String, newName: String) {
        getById(context, id)?.let { update(context, it.copy(name = newName.trim())) }
    }

    fun delete(context: Context, id: String) {
        val p = prefs(context)
        saveProfiles(p, getProfiles(p).filterNot { it.id == id })
        if (activeProfileId(context) == id) setActiveProfileId(context, null)
    }

    fun captureCurrent(context: Context): CapturedConfig {
        val p = prefs(context)
        return CapturedConfig(
            packages = (p.getStringSet(MainActivity.KEY_SELECTED_APPS, emptySet()).orEmpty() +
                p.getStringSet(MainActivity.KEY_VPN_PARKED_APPS, emptySet()).orEmpty()),
            firewallMode = p.getString(MainActivity.KEY_FIREWALL_MODE, "DEFAULT") ?: "DEFAULT",
            appModesJson = p.getString(MainActivity.KEY_APP_MODES, "{}") ?: "{}",
            showSystemApps = p.getBoolean(MainActivity.KEY_SHOW_SYSTEM_APPS, false)
        )
    }


    fun writeSelectionFromProfile(context: Context, profile: Profile) {
        prefs(context).edit().apply {
            putStringSet(MainActivity.KEY_SELECTED_APPS, profile.packages)
            putInt(MainActivity.KEY_SELECTED_COUNT, profile.packages.size)
            putString(MainActivity.KEY_FIREWALL_MODE, profile.firewallMode)
            putString(MainActivity.KEY_APP_MODES, profile.appModesJson)
            putBoolean(MainActivity.KEY_SHOW_SYSTEM_APPS, profile.showSystemApps)
            putString(MainActivity.KEY_ACTIVE_PROFILE_ID, profile.id)
            putString(MainActivity.KEY_LAST_PROFILE_ID, profile.id)
            if (profile.firewallMode != FirewallMode.DEFAULT.name) putBoolean(MainActivity.KEY_SKIP_ENABLE_CONFIRM, true)
            remove(MainActivity.KEY_VPN_PARKED_APPS)
            apply()
        }
        FirewallUtils.setWorkingMode(context, prefs(context), WorkingMode.of(context))
    }

    data class CapturedConfig(
        val packages: Set<String>,
        val firewallMode: String,
        val appModesJson: String,
        val showSystemApps: Boolean
    )
}
