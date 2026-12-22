package io.github.joonaduuniagentti.myfolder.core.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WindowsRoutesTest {
    private val english = """
        ===========================================================================
        Interface List
         14...a4 b1 c1 00 11 22 ......Intel(R) Wi-Fi 6E AX211 160MHz
          1...........................Software Loopback Interface 1
        ===========================================================================

        IPv4 Route Table
        ===========================================================================
        Active Routes:
        Network Destination        Netmask          Gateway       Interface  Metric
                  0.0.0.0          0.0.0.0   192.168.214.86  192.168.214.120     55
                127.0.0.0        255.0.0.0         On-link         127.0.0.1    331
          192.168.214.0    255.255.255.0         On-link   192.168.214.120    311
        ===========================================================================
        Persistent Routes:
          None
    """.trimIndent()

    @Test
    fun findsHotspotGateway() {
        val routes = WindowsRoutes.parseDefaultRoutes(english)
        assertEquals(listOf(DefaultRoute("192.168.214.86", "192.168.214.120", 55)), routes)
    }

    @Test
    fun finnishWindowsOutputParsesTheSame() {
        val finnish = """
            IPv4-reititystaulu
            ===========================================================================
            Aktiiviset reitit:
            Verkko-osoite        Verkon peite  Yhdyskäytävä   Liittymä  Metriikka
                      0.0.0.0          0.0.0.0     192.168.43.1    192.168.43.77     45
                    127.0.0.0        255.0.0.0      Linkissä         127.0.0.1    331
        """.trimIndent()
        assertEquals(
            listOf(DefaultRoute("192.168.43.1", "192.168.43.77", 45)),
            WindowsRoutes.parseDefaultRoutes(finnish),
        )
    }

    @Test
    fun severalDefaultRoutesAreSortedByMetric() {
        val output = """
            0.0.0.0          0.0.0.0      10.8.0.1        10.8.0.6     90
            0.0.0.0          0.0.0.0   192.168.1.1    192.168.1.20     25
            0.0.0.0          0.0.0.0   192.168.1.1    192.168.1.20     25
        """.trimIndent()
        val routes = WindowsRoutes.parseDefaultRoutes(output)
        assertEquals(listOf("192.168.1.1", "10.8.0.1"), routes.map { it.gateway })
    }

    @Test
    fun noDefaultRouteGivesEmptyList() {
        assertTrue(WindowsRoutes.parseDefaultRoutes("127.0.0.0 255.0.0.0 On-link 127.0.0.1 331").isEmpty())
        assertTrue(WindowsRoutes.parseDefaultRoutes("").isEmpty())
    }
}
