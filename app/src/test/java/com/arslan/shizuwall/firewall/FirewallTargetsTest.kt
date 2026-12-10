package com.arslan.shizuwall.firewall

import com.arslan.shizuwall.FirewallMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirewallTargetsTest {

    private val candidates = listOf("com.a", "com.b", "10:com.a")
    private val noModes = emptyMap<String, Int>()

    private fun block(mode: FirewallMode, locked: Boolean, modes: Map<String, Int> = noModes) =
        FirewallTargets.effectiveBlockList(mode, candidates, locked, modes)

    @Test
    fun defaultModeBlocksEverySelectedAppRegardlessOfLockState() {
        assertEquals(candidates, block(FirewallMode.DEFAULT, locked = false))
        assertEquals(candidates, block(FirewallMode.DEFAULT, locked = true))
    }

    @Test
    fun adaptiveModeBlocksEverySelectedApp() {
        assertEquals(candidates, block(FirewallMode.ADAPTIVE, locked = false))
    }

    @Test
    fun whitelistModeBlocksEveryCandidateItIsGiven() {
        assertEquals(candidates, block(FirewallMode.WHITELIST, locked = false))
    }

    @Test
    fun screenLockModeBlocksOnlyWhileLocked() {
        assertEquals(candidates, block(FirewallMode.SCREEN_LOCK_MODE, locked = true))
        assertEquals(emptyList<String>(), block(FirewallMode.SCREEN_LOCK_MODE, locked = false))
    }

    @Test
    fun smartForegroundBlocksAllSelectedAtEnableTime() {
        assertEquals(candidates, block(FirewallMode.SMART_FOREGROUND, locked = true))
        assertEquals(candidates, block(FirewallMode.SMART_FOREGROUND, locked = false))
    }

    @Test
    fun focusTrackerBlocksNothingAtEnableTime() {
        assertEquals(emptyList<String>(), block(FirewallMode.FOCUS_TRACKER, locked = true))
        assertEquals(emptyList<String>(), block(FirewallMode.FOCUS_TRACKER, locked = false))
    }

    @Test
    fun hybridBlocksEverythingWithoutPerAppOverrides() {
        assertEquals(candidates, block(FirewallMode.HYBRID, locked = false))
    }

    @Test
    fun hybridBlocksSmartForegroundAppsUntilForeground() {
        val modes = mapOf("com.a" to FirewallTargets.APP_MODE_SMART_FOREGROUND)
        assertEquals(candidates, block(FirewallMode.HYBRID, false, modes))
    }

    @Test
    fun hybridHonoursScreenLockOverride() {
        val modes = mapOf("com.b" to FirewallTargets.APP_MODE_SCREEN_LOCK)
        assertEquals(listOf("com.a", "10:com.a"), block(FirewallMode.HYBRID, false, modes))
        assertEquals(candidates, block(FirewallMode.HYBRID, true, modes))
    }

    @Test
    fun hybridOverridesAreKeyedPerClone() {
        val modes = mapOf("10:com.a" to FirewallTargets.APP_MODE_SCREEN_LOCK)
        assertEquals(listOf("com.a", "com.b"), block(FirewallMode.HYBRID, false, modes))
    }

    @Test
    fun foregroundManagedAppsAreBlockedUntilForeground() {
        val modes = candidates.associateWith { FirewallTargets.APP_MODE_SMART_FOREGROUND }
        FirewallMode.values().forEach { mode ->
            val managed = candidates.filter { FirewallTargets.isForegroundManaged(mode, modes.getValue(it)) }
            assertTrue(mode.name, block(mode, false, modes).containsAll(managed))
        }
    }

    @Test
    fun screenLockAppsAreBlockedOnlyWhileLocked() {
        val modes = mapOf("com.b" to FirewallTargets.APP_MODE_SCREEN_LOCK)
        listOf(FirewallMode.SCREEN_LOCK_MODE, FirewallMode.HYBRID).forEach { mode ->
            val lockKeys = candidates.filter { FirewallTargets.followsScreenLock(mode, modes[it] ?: FirewallTargets.APP_MODE_INHERIT) }
            assertTrue(mode.name, block(mode, true, modes).containsAll(lockKeys))
            assertTrue(mode.name, block(mode, false, modes).none { it in lockKeys })
            assertEquals(mode.name, candidates - lockKeys.toSet(), block(mode, false, modes))
        }
    }

    @Test
    fun hybridBlocksForUnknownOverrideValue() {
        assertTrue(FirewallTargets.hybridBlocks(FirewallTargets.APP_MODE_INHERIT, false))
        assertTrue(FirewallTargets.hybridBlocks(99, false))
        assertTrue(FirewallTargets.hybridBlocks(FirewallTargets.APP_MODE_SMART_FOREGROUND, false))
    }

    @Test
    fun emptyCandidatesStayEmptyInEveryMode() {
        val empty = FirewallMode.entries.map {
            FirewallTargets.effectiveBlockList(it, emptyList(), true, noModes)
        }
        assertEquals(List(FirewallMode.entries.size) { emptyList<String>() }, empty)
    }

    @Test
    fun onlyFocusTrackerSkipsBlockingAtEnable() {
        val skipping = FirewallMode.entries.filter { FirewallTargets.skipsBlockingAtEnable(it) }
        assertEquals(listOf(FirewallMode.FOCUS_TRACKER), skipping)
    }

    @Test
    fun onlyDefaultNeedsASelectionToSwitchWhileEnabled() {
        FirewallMode.entries.forEach { assertTrue(FirewallTargets.canSwitchWhileEnabled(it, hasSelection = true)) }
        val withoutSelection = FirewallMode.entries.filter { FirewallTargets.canSwitchWhileEnabled(it, hasSelection = false) }
        assertEquals(FirewallMode.entries - FirewallMode.DEFAULT, withoutSelection)
    }

    @Test
    fun whitelistInvertsTheToggleMeaning() {
        assertTrue(FirewallTargets.shouldBlockOnToggle(FirewallMode.WHITELIST, isSelected = false))
        assertFalse(FirewallTargets.shouldBlockOnToggle(FirewallMode.WHITELIST, isSelected = true))
    }

    @Test
    fun everyNonWhitelistModeBlocksTheSelectedApp() {
        val blocking = FirewallMode.entries
            .filterNot { it == FirewallMode.WHITELIST }
            .filter { FirewallTargets.shouldBlockOnToggle(it, isSelected = true) }
        assertEquals(FirewallMode.entries - FirewallMode.WHITELIST, blocking)
    }

    @Test
    fun parseAppModesDropsInheritEntries() {
        val parsed = FirewallTargets.parseAppModes("""{"com.a":0,"com.b":1,"10:com.a":2}""")
        assertEquals(mapOf("com.b" to 1, "10:com.a" to 2), parsed)
    }

    @Test
    fun parseAppModesToleratesMissingOrBrokenJson() {
        assertEquals(noModes, FirewallTargets.parseAppModes(null))
        assertEquals(noModes, FirewallTargets.parseAppModes(""))
        assertEquals(noModes, FirewallTargets.parseAppModes("not json"))
        assertEquals(noModes, FirewallTargets.parseAppModes("{}"))
    }

    @Test
    fun mobileOnlyIsPerAppCopy() {
        val mobileOnly = setOf("com.a", "10:com.c")
        assertTrue(FirewallTargets.isMobileOnly(mobileOnly, "com.a", true))
        assertFalse(FirewallTargets.isMobileOnly(mobileOnly, "10:com.a", true))
        assertTrue(FirewallTargets.isMobileOnly(mobileOnly, "10:com.c", true))
        assertFalse(FirewallTargets.isMobileOnly(mobileOnly, "com.c", true))
        assertFalse(FirewallTargets.isMobileOnly(mobileOnly, "com.b", true))
        assertFalse(FirewallTargets.isMobileOnly(emptySet(), "com.a", true))
    }

    @Test
    fun mobileOnlyFollowsMainCopyWhenProfilesHidden() {
        val mobileOnly = setOf("com.a", "10:com.c")
        assertTrue(FirewallTargets.isMobileOnly(mobileOnly, "10:com.a", false))
        assertFalse(FirewallTargets.isMobileOnly(mobileOnly, "10:com.c", false))
    }

    @Test
    fun vpnKeepsOnlyStaticModes() {
        assertEquals(
            setOf(FirewallMode.DEFAULT, FirewallMode.ADAPTIVE, FirewallMode.SCREEN_LOCK_MODE, FirewallMode.WHITELIST),
            FirewallMode.values().filterNot { it.unavailableInVpn() }.toSet()
        )
    }

    @Test
    fun vpnTargetsFollowTransport() {
        val blocked = setOf("com.a", "com.m", "com.w")
        val mobileOnly = setOf("com.m")
        val wifiOnly = setOf("com.w")
        assertEquals(blocked, FirewallTargets.vpnTargets(blocked, mobileOnly, wifiOnly, true, true))
        assertEquals(setOf("com.a", "com.m"), FirewallTargets.vpnTargets(blocked, mobileOnly, wifiOnly, true, false))
        assertEquals(setOf("com.a", "com.w"), FirewallTargets.vpnTargets(blocked, mobileOnly, wifiOnly, false, true))
        assertEquals(setOf("com.a"), FirewallTargets.vpnTargets(blocked, mobileOnly, wifiOnly, false, false))
        assertEquals(emptySet<String>(), FirewallTargets.vpnTargets(setOf("com.m"), mobileOnly, wifiOnly, false, true))
    }
}
