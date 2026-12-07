package ru.crown.finance.pairing

import java.net.InetAddress

private val decimal = Regex("0|[1-9][0-9]{0,4}")
private val secret = Regex("[0-9a-f]{64}")

internal data class PairedComputer(val address: String, val port: Int, val pin: String) {
    init {
        privateAddress(address)
        require(port in 1024..65535)
        require(secret.matches(pin))
    }

    fun endpoint() = privateAddress(address)

    fun certificateSha256() = readHex(pin)

    fun addressText() = "$address:$port"

    fun storedText() = "${addressText()}:$pin"

    companion object {
        fun parse(text: String): PairedComputer {
            require(text.length <= 88)
            val fields = text.split(':')
            require(fields.size == 3 && decimal.matches(fields[1]))
            return PairedComputer(fields[0], fields[1].toInt(), fields[2])
        }
    }
}

internal class PairingInvite private constructor(
    val computer: PairedComputer,
    val ticket: ByteArray,
) {
    companion object {
        const val LINK_PREFIX = "crown://pair/#"

        fun parse(qr: String): PairingInvite {
            val payload = qr.removePrefix(LINK_PREFIX)
            require(payload.length <= 180)
            val fields = payload.split(':')
            require(fields.size == 5 && fields[0] == "CROWN-LAN-2")
            val computer = PairedComputer.parse(fields.subList(1, 4).joinToString(":"))
            return PairingInvite(computer, readHex(fields[4]))
        }
    }
}

private fun privateAddress(address: String): InetAddress {
    val parts = address.split('.')
    require(parts.size == 4 && parts.all { decimal.matches(it) && it.toInt() <= 255 })
    val octets = parts.map(String::toInt)
    require(
        octets[0] == 10 ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 192 && octets[1] == 168),
    )
    return InetAddress.getByAddress(octets.map(Int::toByte).toByteArray())
}

private fun readHex(text: String): ByteArray {
    require(secret.matches(text))
    return ByteArray(32) { index -> text.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
}
