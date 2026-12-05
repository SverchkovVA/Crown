package ru.crown.finance.pairing

import org.junit.Assert.*
import org.junit.Test

class PairingInviteTest {
    private val pin = "01".repeat(32)
    private val ticket = "ab".repeat(32)

    @Test fun parsesWindowsInvitationWithoutDns() {
        val invite = PairingInvite.parse("CROWN-LAN-2:192.168.56.17:51234:$pin:$ticket")
        assertEquals("192.168.56.17", invite.computer.address)
        assertEquals(51234, invite.computer.port)
        assertArrayEquals(ByteArray(32) { 1 }, invite.computer.certificateSha256())
        assertArrayEquals(ByteArray(32) { 0xab.toByte() }, invite.ticket)
    }

    @Test fun rejectsPublicHostSchemeExtraFieldsAndUnsupportedVersion() {
        val addresses = listOf("127.0.0.1", "localhost", "8.8.8.8", "192.168.01.4", "172.32.0.1", "169.254.1.1")
        for (address in addresses) {
            assertThrows(IllegalArgumentException::class.java) {
                PairingInvite.parse("CROWN-LAN-2:$address:51234:$pin:$ticket")
            }
        }
        val invalid = listOf(
            "CROWN-LAN-3:10.0.0.2:51234:$pin:$ticket",
            "CROWN-LAN-2:10.0.0.2:80:$pin:$ticket",
            "CROWN-LAN-2:10.0.0.2:65536:$pin:$ticket",
            "CROWN-LAN-2:10.0.0.2:51234:$pin:$ticket:extra",
            "CROWN-LAN-2:10.0.0.2:51234:$pin:${ticket.uppercase()}",
            "https://10.0.0.2:51234/$ticket",
        )
        for (value in invalid) {
            assertThrows(IllegalArgumentException::class.java) { PairingInvite.parse(value) }
        }
    }
}
