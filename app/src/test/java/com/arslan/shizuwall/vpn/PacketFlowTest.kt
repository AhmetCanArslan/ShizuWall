package com.arslan.shizuwall.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PacketFlowTest {

    private val ports = byteArrayOf(0xC0.toByte(), 0x01, 0x01, 0xBB.toByte())

    private fun v4(protocol: Int, options: Int = 0) = ByteArray(20 + options).also {
        it[0] = (0x45 + options / 4).toByte()
        it[9] = protocol.toByte()
        byteArrayOf(10, 0, 0, 1, 142.toByte(), 250.toByte(), 1, 2).copyInto(it, 12)
    } + ports

    private fun v6(protocol: Int) = ByteArray(40).also {
        it[0] = 0x60
        it[6] = protocol.toByte()
        it[23] = 1
        it[39] = 2
    } + ports

    private fun parse(packet: ByteArray) = PacketFlow.parse(packet, packet.size)

    @Test
    fun parsesIpv4WithAndWithoutOptions() {
        listOf(v4(PacketFlow.TCP), v4(PacketFlow.TCP, options = 8)).forEach {
            val flow = parse(it)!!
            assertEquals(PacketFlow.TCP, flow.protocol)
            assertEquals("10.0.0.1", flow.local.address.hostAddress)
            assertEquals(49153, flow.local.port)
            assertEquals("142.250.1.2", flow.remote.address.hostAddress)
            assertEquals(443, flow.remote.port)
        }
    }

    @Test
    fun parsesIpv6() {
        val flow = parse(v6(PacketFlow.UDP))!!
        assertEquals(PacketFlow.UDP, flow.protocol)
        assertEquals("0:0:0:0:0:0:0:1", flow.local.address.hostAddress)
        assertEquals("0:0:0:0:0:0:0:2", flow.remote.address.hostAddress)
        assertEquals(443, flow.remote.port)
    }

    @Test
    fun rejectsOtherProtocolsAndMalformedPackets() {
        assertNull(parse(v4(1)))
        assertNull(parse(v6(58)))
        assertNull(parse(ByteArray(0)))
        assertNull(parse(ByteArray(40)))
        assertNull(PacketFlow.parse(v4(PacketFlow.TCP), 22))
        assertNull(PacketFlow.parse(v6(PacketFlow.TCP), 40))
        assertNull(parse(v4(PacketFlow.TCP).also { it[0] = 0x41 }))
    }
}
