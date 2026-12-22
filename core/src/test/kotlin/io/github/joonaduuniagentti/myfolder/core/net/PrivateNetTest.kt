package io.github.joonaduuniagentti.myfolder.core.net

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrivateNetTest {
    private fun ip(text: String) = assertNotNull(PrivateNet.parseIpv4(text), text)

    @Test
    fun privateRangesAreAccepted() {
        for (address in listOf("10.0.0.1", "172.16.0.1", "172.31.255.254", "192.168.43.1", "192.168.214.86", "169.254.10.20")) {
            assertTrue(PrivateNet.isPrivateIpv4(ip(address)), address)
        }
    }

    @Test
    fun publicRangesAreRejected() {
        for (address in listOf("8.8.8.8", "172.32.0.1", "172.15.255.255", "192.169.0.1", "100.64.0.1", "1.1.1.1")) {
            assertFalse(PrivateNet.isPrivateIpv4(ip(address)), address)
            assertFalse(PrivateNet.isLocalPeer(ip(address)), address)
        }
    }

    @Test
    fun loopbackIsALocalPeerButNotPrivate() {
        assertTrue(PrivateNet.isLocalPeer(ip("127.0.0.1")))
        assertFalse(PrivateNet.isPrivateIpv4(ip("127.0.0.1")))
    }

    @Test
    fun onlyDottedLiteralsParse() {
        assertNull(PrivateNet.parseIpv4("example.com"))
        assertNull(PrivateNet.parseIpv4("192.168.1"))
        assertNull(PrivateNet.parseIpv4("192.168.1.256"))
        assertNull(PrivateNet.parseIpv4("::1"))
        assertNull(PrivateNet.parseIpv4(""))
        assertEquals("192.168.1.5", ip(" 192.168.1.5 ").hostAddress)
    }
}
