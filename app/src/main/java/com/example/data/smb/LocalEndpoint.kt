package com.example.data.smb

import com.example.data.security.SmbSecurityValidator
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.net.InetSocketAddress
import java.io.IOException
import java.net.UnknownHostException
import javax.net.SocketFactory

/** Resolve a single user-selected machine, on the same network that will open the socket. */
class LocalEndpoint(private val monitor: NetworkStatusMonitor) {
    data class Address(val ip: String, val sockets: SocketFactory)

    fun resolve(host: String, wifiOnly: Boolean): Address {
        if (!monitor.hasLocalPermission()) throw LocalAccessRequired()
        val network = monitor.findWifiNetwork()
        if (network == null && wifiOnly) throw NoWifi()
        val names = if (!host.contains('.') && !host.contains(':')) listOf(host, "$host.local") else listOf(host)
        for (name in names) {
            val addresses = try {
                network?.getAllByName(name) ?: InetAddress.getAllByName(name)
            } catch (_: UnknownHostException) { continue }
            val address = addresses.sortedBy { it !is Inet4Address }.firstOrNull {
                SmbSecurityValidator.isLocalAddress(it)
            } ?: continue
            val ip = address.hostAddress ?: continue
            return Address(ip, LocalSocketFactory(network?.socketFactory ?: SocketFactory.getDefault(), address))
        }
        throw UnknownHostException(host)
    }
}

/** SMBJ's read timeout starts only after connect(). Bound the TCP handshake separately. */
internal class LocalSocketFactory(
    private val network: SocketFactory,
    private val resolved: InetAddress
) : SocketFactory() {
    init { require(SmbSecurityValidator.isLocalAddress(resolved)) }

    override fun createSocket(): Socket = network.createSocket()
    override fun createSocket(host: String, port: Int): Socket = connect(host, port, null)
    override fun createSocket(host: InetAddress, port: Int): Socket = connect(host.hostAddress, port, null)
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
        connect(host, port, InetSocketAddress(local, localPort))
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
        connect(host.hostAddress, port, InetSocketAddress(local, localPort))

    private fun connect(host: String?, port: Int, local: InetSocketAddress?): Socket {
        if (host != resolved.hostAddress || port != 445) throw IOException("Адрес компьютера изменился.")
        val socket = createSocket()
        return try {
            if (local != null) socket.bind(local)
            socket.connect(InetSocketAddress(resolved, port), 6_000)
            socket
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }
    }
}

class LocalAccessRequired : java.io.IOException()
class NoWifi : java.io.IOException()
class DifferentComputer : java.io.IOException()
class TransferProblem(message: String) : java.io.IOException(message)
