package ru.crown.finance.pairing

import java.net.InetAddress

internal class PairingInvite private constructor(
    val address: InetAddress,
    val port: Int,
    val certificateSha256: ByteArray,
    val ticket: ByteArray,
) {
    companion object {
        private val decimal = Regex("0|[1-9][0-9]{0,4}")
        private val secret = Regex("[0-9a-f]{64}")

        fun parse(qr: String): PairingInvite {
            require(qr.length <= 180)
            val fields = qr.split(':')
            require(fields.size == 5 && fields[0] == "CROWN-LAN-1")
            val address = fields[1].split('.')
            require(address.size == 4 && address.all { decimal.matches(it) && it.toInt() <= 255 })
            val octets = address.map(String::toInt)
            require(
                octets[0] == 10 ||
                    (octets[0] == 172 && octets[1] in 16..31) ||
                    (octets[0] == 192 && octets[1] == 168),
            )
            require(decimal.matches(fields[2]))
            val port = fields[2].toInt()
            require(port in 1024..65535)
            return PairingInvite(
                InetAddress.getByAddress(octets.map(Int::toByte).toByteArray()),
                port,
                readSecret(fields[3]),
                readSecret(fields[4]),
            )
        }

        private fun readSecret(text: String): ByteArray {
            require(secret.matches(text))
            return ByteArray(32) { index -> text.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
        }
    }
}
