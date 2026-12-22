package io.github.joonaduuniagentti.myfolder.core.net

/** One default route of a Windows computer: where traffic leaves the local network. */
data class DefaultRoute(val gateway: String, val interfaceAddress: String, val metric: Int)

/**
 * Reads default gateways from the output of the Windows command `route print -4`.
 * On a phone hotspot the gateway is the phone itself.
 *
 * Only the numeric rows are read, so the parser does not depend on the display
 * language of Windows.
 */
object WindowsRoutes {
    private const val ANY = "0.0.0.0"

    fun parseDefaultRoutes(routePrintOutput: String): List<DefaultRoute> {
        val routes = mutableListOf<DefaultRoute>()
        for (rawLine in routePrintOutput.lineSequence()) {
            val parts = rawLine.trim().split(Regex("""\s+"""))
            if (parts.size < 5 || parts[0] != ANY || parts[1] != ANY) continue
            val gateway = PrivateNet.parseIpv4(parts[2]) ?: continue
            val interfaceAddress = PrivateNet.parseIpv4(parts[3]) ?: continue
            val metric = parts[4].toIntOrNull() ?: continue
            routes += DefaultRoute(
                gateway = gateway.hostAddress ?: continue,
                interfaceAddress = interfaceAddress.hostAddress ?: continue,
                metric = metric,
            )
        }
        return routes.distinct().sortedBy { it.metric }
    }
}
