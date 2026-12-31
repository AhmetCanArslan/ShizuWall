package com.arslan.shizuwall.vpn

import android.content.Context
import android.net.VpnService
import com.arslan.shizuwall.firewall.FirewallCommands
import com.arslan.shizuwall.receivers.HelperReceiver
import com.arslan.shizuwall.utils.AppKey
import com.arslan.shizuwall.shell.ShellExecutor
import com.arslan.shizuwall.shell.ShellResult
import com.arslan.shizuwall.shizuku.ShizukuShellExecutor
import com.arslan.shizuwall.ui.MainActivity
import com.arslan.shizuwall.utils.FirewallUtils

class VpnShellExecutor(private val context: Context) : ShellExecutor {

    private val shizuku = ShizukuShellExecutor()

    override suspend fun exec(command: String): ShellResult = when (command.trim()) {
        FirewallCommands.CHAIN3_ENABLE -> if (VpnService.prepare(context) == null) update(keep = true) {} else FAILED
        FirewallCommands.CHAIN3_DISABLE -> update(keep = false) { it.clear() }.also { HelperReceiver.clearAll(context) }
        else -> if (FirewallCommands.isNetworkingCommand(command.trim())) execBatch(listOf(command)).first() else shizuku.exec(command)
    }

    override suspend fun execBatch(commands: List<String>): List<ShellResult> {
        val parsed = commands.mapNotNull { FirewallCommands.parseNetworking(it.trim()) }
        if (parsed.size != commands.size) return commands.map { exec(it) }
        val (secondary, main) = parsed.partition { AppKey.isSecondary(it.key) }
        val foreground = FirewallUtils.firewallMode(context.getSharedPreferences(MainActivity.PREF_NAME, Context.MODE_PRIVATE))
            .requiresForegroundDetection()
        val result = update(onlyIfChanged = foreground) { keys ->
            main.forEach { if (it.networkingEnabled) keys.remove(it.key) else keys.add(it.key) }
        }
        val clones = HelperReceiver.clones(context, main.mapTo(HashSet()) { it.key }).groupBy { AppKey.packageOf(it) }
        val mirrored = main.flatMap { rule -> clones[rule.key].orEmpty().map { rule.copy(key = it) } }
        val helpers = (mirrored + secondary).groupBy { AppKey.userIdOf(it.key) }.mapValues { (userId, rules) ->
            val ok = HelperReceiver.update(context, userId) { keys ->
                rules.forEach { if (it.networkingEnabled) keys.remove(AppKey.packageOf(it.key)) else keys.add(AppKey.packageOf(it.key)) }
            }
            if (ok) OK else HELPER_FAILED
        }
        return parsed.map { helpers[AppKey.userIdOf(it.key)].takeIf { _ -> AppKey.isSecondary(it.key) } ?: result }
    }

    private fun update(
        keep: Boolean? = null,
        onlyIfChanged: Boolean = false,
        transform: (MutableSet<String>) -> Unit
    ): ShellResult = if (FirewallVpnService.apply(context, keep, onlyIfChanged, transform)) OK else FAILED

    private companion object {
        val OK = ShellResult(0, "", "")
        val FAILED = ShellResult(1, "", "VPN permission is missing or the VPN could not start")
        val HELPER_FAILED = ShellResult(1, "", "The ShizuWall helper in this profile did not respond")
    }
}
