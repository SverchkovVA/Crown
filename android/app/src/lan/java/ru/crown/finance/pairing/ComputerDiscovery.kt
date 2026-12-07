package ru.crown.finance.pairing

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.security.SecureRandom

private const val DISCOVERY_PORT = 49626
private val query = "CROWN-LAN-LOOKUP-1".toByteArray(Charsets.US_ASCII)
private val copyQuery = "CROWN-LAN-OFFERS-1".toByteArray(Charsets.US_ASCII)
private val reply = "CROWN-LAN-FOUND-1".toByteArray(Charsets.US_ASCII)

internal suspend fun findComputer(
    context: Context, computer: PairedComputer, copyOnly: Boolean = false,
): String? = localNetworks(context, computer.endpoint()).firstNotNullOfOrNull { local ->
    try {
        findOnLocalNetwork(local, computer, copyOnly)
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
}

private suspend fun findOnLocalNetwork(
    local: LocalNetwork, computer: PairedComputer, copyOnly: Boolean,
): String? {
    val nonce = ByteArray(16).also(SecureRandom()::nextBytes)
    val address = InetAddress.getByAddress(byteArrayOf(239.toByte(), 255.toByte(), 46, 25))
    val request = (if (copyOnly) copyQuery else query) + nonce
    val expected = reply + nonce + computer.certificateSha256()
    val adapter = NetworkInterface.getByName(local.interfaceName) ?: return null
    MulticastSocket().use { socket ->
        local.network.bindSocket(socket)
        socket.networkInterface = adapter
        socket.timeToLive = 1
        repeat(2) {
            currentCoroutineContext().ensureActive()
            // Некоторые точки доступа фильтруют multicast, а известный адрес доступен напрямую.
            try {
                socket.send(DatagramPacket(request, request.size, address, DISCOVERY_PORT))
            } catch (_: IOException) {
                // На этом же интерфейсе ещё можно отправить unicast.
            }
            try {
                socket.send(DatagramPacket(request, request.size, computer.endpoint(), DISCOVERY_PORT))
            } catch (_: IOException) {
                // Запомненный адрес мог измениться. Дождёмся ответа на multicast.
            }
            val deadline = SystemClock.elapsedRealtime() + 1_000
            while (true) {
                currentCoroutineContext().ensureActive()
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) break
                socket.soTimeout = remaining.toInt()
                val size = expected.size + 2
                val packet = DatagramPacket(ByteArray(size + 1), size + 1)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    break
                }
                if (packet.length != size) continue
                if (!packet.data.copyOf(expected.size).contentEquals(expected)) continue
                val host = packet.address.hostAddress ?: continue
                val port = (packet.data[size - 2].toInt() and 255) * 256 +
                    (packet.data[size - 1].toInt() and 255)
                try {
                    return computer.copy(address = host, port = port).addressText()
                } catch (_: IllegalArgumentException) {
                    continue
                }
            }
        }
    }
    return null
}
