package com.arslan.shizuwall.vpn

import java.net.InetAddress
import java.net.InetSocketAddress

data class PacketFlow(val protocol: Int, val local: InetSocketAddress, val remote: InetSocketAddress) {

    companion object {
        const val TCP = 6
        const val UDP = 17

        fun parse(packet: ByteArray, length: Int): PacketFlow? {
            val version = if (length > 0) packet[0].toInt() shr 4 else 0
            val header = when (version) {
                4 -> (packet[0].toInt() and 0x0f) * 4
                6 -> 40
                else -> return null
            }
            if (header < 20 || length < header + 4) return null
            val v6 = version == 6
            val protocol = packet[if (v6) 6 else 9].toInt()
            if (protocol != TCP && protocol != UDP) return null
            val size = if (v6) 16 else 4
            val source = if (v6) 8 else 12
            return PacketFlow(protocol, endpoint(packet, source, size, header), endpoint(packet, source + size, size, header + 2))
        }

        private fun endpoint(packet: ByteArray, address: Int, size: Int, port: Int) = InetSocketAddress(
            InetAddress.getByAddress(packet.copyOfRange(address, address + size)),
            ((packet[port].toInt() and 0xff) shl 8) or (packet[port + 1].toInt() and 0xff)
        )
    }
}
