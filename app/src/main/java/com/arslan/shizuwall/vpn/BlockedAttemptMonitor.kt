package com.arslan.shizuwall.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import com.arslan.shizuwall.receivers.HelperReceiver
import com.arslan.shizuwall.utils.AppIds
import com.arslan.shizuwall.utils.AppKey
import kotlin.concurrent.thread

class BlockedAttemptMonitor(
    private val context: Context,
    tun: ParcelFileDescriptor,
    private val targets: Set<String>
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val seen = HashSet<PacketFlow>()
    private val reported = HashMap<String, Long>()
    private val stop = ParcelFileDescriptor.createPipe()
    private val reader = thread(name = "blocked-attempts") { read(tun) }

    fun close() {
        stop[1].close()
        reader.join()
        stop[0].close()
    }

    private fun read(tun: ParcelFileDescriptor) {
        val polled = arrayOf(tun, stop[0]).map { source ->
            StructPollfd().apply {
                fd = source.fileDescriptor
                events = OsConstants.POLLIN.toShort()
            }
        }.toTypedArray()
        val packet = ByteArray(PACKET_BYTES)
        while (true) {
            try {
                Os.poll(polled, -1)
                if (polled[1].revents.toInt() != 0) return
                val length = Os.read(tun.fileDescriptor, packet, 0, packet.size)
                PacketFlow.parse(packet, length)?.let { runCatching { report(it) } }
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.EAGAIN && e.errno != OsConstants.EINTR) return
            }
        }
    }

    private fun report(flow: PacketFlow) {
        if (flow in seen) return
        val uid = connectivity.getConnectionOwnerUid(flow.protocol, flow.local, flow.remote)
        val pkg = context.packageManager.getPackagesForUid(uid)?.firstOrNull { it in targets } ?: return
        if (seen.size >= MAX_SEEN) seen.clear()
        seen.add(flow)
        val now = SystemClock.elapsedRealtime()
        if (now - (reported[pkg] ?: -THROTTLE_MS) < THROTTLE_MS) return
        reported[pkg] = now
        val protocol = if (flow.protocol == PacketFlow.TCP) "TCP" else "UDP"
        val target = "$protocol · ${flow.remote.address.hostAddress} · ${flow.remote.port}"
        val userId = Process.myUid() / AppIds.PER_USER_RANGE
        if (userId == 0) BlockedAttemptNotifier.report(context, pkg, target)
        else HelperReceiver.forwardAttempt(context, AppKey.of(userId, pkg), target)
    }

    private companion object {
        const val PACKET_BYTES = 128
        const val MAX_SEEN = 512
        const val THROTTLE_MS = 5_000L
    }
}
