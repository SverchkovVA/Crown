package ru.crown.finance.pairing

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket

internal data class LocalNetwork(val network: Network, val interfaceName: String)

internal class LocalNetworkUnavailable(message: String, cause: Throwable? = null) : IOException(message, cause)

@Suppress("DEPRECATION")
internal fun localNetworks(context: Context, endpoint: InetAddress): List<LocalNetwork> {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
    val active = manager.activeNetwork
    // Снимок нужен в момент открытия сокета. Сеть может измениться между сеансами.
    return manager.allNetworks.mapNotNull { network ->
        val capabilities = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
        if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
            (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        ) return@mapNotNull null
        val link = manager.getLinkProperties(network) ?: return@mapNotNull null
        if (link.linkAddresses.none { it.address is Inet4Address }) return@mapNotNull null
        val interfaceName = link.interfaceName ?: return@mapNotNull null
        // До API 29 у прямого маршрута шлюз обозначается нулевым адресом.
        val onLink = link.routes.any { route ->
            val gateway = route.gateway
            (gateway == null || gateway.isAnyLocalAddress) && route.destination.contains(endpoint)
        }
        val priority = (if (onLink) 2 else 0) + (if (network == active) 1 else 0)
        LocalNetwork(network, interfaceName) to priority
    }.sortedByDescending { it.second }.map { it.first }
}

internal fun bindLocalSocket(context: Context, socket: Socket, endpoint: InetAddress) {
    val local = localNetworks(context, endpoint).firstOrNull()
        ?: throw LocalNetworkUnavailable("Подключите телефон к той же сети Wi‑Fi или Ethernet, что и компьютер.")
    try {
        local.network.bindSocket(socket)
    } catch (problem: IOException) {
        throw LocalNetworkUnavailable(
            "Android не разрешил использовать локальную сеть. Проверьте подключение и доступ к локальной сети в VPN.",
            problem,
        )
    } catch (problem: SecurityException) {
        throw LocalNetworkUnavailable(
            "Android не разрешил использовать локальную сеть. Проверьте разрешения Crown и доступ к локальной сети в VPN.",
            problem,
        )
    }
}
