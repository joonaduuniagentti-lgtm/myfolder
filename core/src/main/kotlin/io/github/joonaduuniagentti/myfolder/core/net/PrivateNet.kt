package io.github.joonaduuniagentti.myfolder.core.net

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketException

/** One IPv4 address of this device, with the name of its network interface. */
data class LocalAddress(val interfaceName: String, val address: String)

/**
 * Rules that keep MyFolder traffic on the local network: both apps only talk
 * to private IPv4 addresses, never to public ones.
 */
object PrivateNet {
    private val ipv4Literal = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    /** Parses a dotted IPv4 literal without any DNS lookup. Returns null for anything else. */
    fun parseIpv4(text: String): Inet4Address? {
        val match = ipv4Literal.matchEntire(text.trim()) ?: return null
        val bytes = ByteArray(4)
        for (i in 0 until 4) {
            val part = match.groupValues[i + 1].toInt()
            if (part > 255) return null
            bytes[i] = part.toByte()
        }
        return InetAddress.getByAddress(bytes) as? Inet4Address
    }

    /** True for 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16 and 169.254.0.0/16. */
    fun isPrivateIpv4(address: InetAddress): Boolean =
        address is Inet4Address && (address.isSiteLocalAddress || address.isLinkLocalAddress)

    /** A peer we accept: a private IPv4 address, or loopback (used by tests). */
    fun isLocalPeer(address: InetAddress): Boolean =
        address is Inet4Address && (isPrivateIpv4(address) || address.isLoopbackAddress)

    /**
     * True if [remote] is a direct neighbour on the network that [local] (this device's own
     * address on the accepted connection) belongs to. Peers that reach the phone through a
     * router, such as other customers on a mobile network, are not. Loopback counts (tests).
     */
    fun isOnSameLink(local: InetAddress, remote: InetAddress): Boolean {
        if (local.isLoopbackAddress && remote.isLoopbackAddress) return true
        if (local !is Inet4Address || remote !is Inet4Address) return false
        return try {
            // If the system does not tell which network this is, the private-address rule alone decides.
            val networkInterface = NetworkInterface.getByInetAddress(local) ?: return true
            if (networkInterface.isPointToPoint) return false
            val prefix = networkInterface.interfaceAddresses.firstOrNull { it.address == local }
                ?.networkPrefixLength?.toInt() ?: return true
            if (prefix <= 0 || prefix > 30) return false
            val mask = -1 shl (32 - prefix)
            (toInt(local) and mask) == (toInt(remote) and mask)
        } catch (_: SocketException) {
            true
        }
    }

    private fun toInt(address: InetAddress): Int {
        val b = address.address
        return ((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
    }

    /** Private IPv4 addresses of this device's active network interfaces. */
    fun localAddresses(): List<LocalAddress> {
        val result = mutableListOf<LocalAddress>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return result
            for (networkInterface in interfaces) {
                if (!networkInterface.isUp || networkInterface.isLoopback) continue
                for (address in networkInterface.inetAddresses) {
                    if (isPrivateIpv4(address)) {
                        result += LocalAddress(networkInterface.name, address.hostAddress ?: continue)
                    }
                }
            }
        } catch (_: SocketException) {
            // Listing interfaces failed; report what we have.
        }
        return result.sortedBy { it.interfaceName }
    }
}
