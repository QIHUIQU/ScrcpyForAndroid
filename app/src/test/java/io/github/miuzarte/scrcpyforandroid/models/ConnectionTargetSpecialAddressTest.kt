package io.github.miuzarte.scrcpyforandroid.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionTargetSpecialAddressTest {
    private val net24 = { LocalIpv4Network("192.168.43.1", "192.168.43.5", 24) }

    @Test
    fun gatewaySpecialAddressResolvesGateway() {
        val t = ConnectionTarget.unmarshalFrom("*gateway*:5555", net24)!!
        assertEquals("192.168.43.1", t.host)
        assertEquals(5555, t.port)
        assertEquals(DeviceConnectionType.LAN, t.connectionType)
    }

    @Test
    fun netAddressSpecialAddressUsesPrefixAndTail() {
        val t = ConnectionTarget.unmarshalFrom("*netAddress*.1:5555", net24)!!
        assertEquals("192.168.43.1", t.host)
        assertEquals(5555, t.port)
    }

    @Test
    fun netAddressUsesNon24Prefix() {
        val net16 = { LocalIpv4Network("10.0.5.1", "10.0.7.22", 16) }
        val t = ConnectionTarget.unmarshalFrom("*netAddress*.1:5555", net16)!!
        assertEquals("10.0.0.1", t.host)
        assertEquals(5555, t.port)

        val explicitTail = ConnectionTarget.unmarshalFrom("*netAddress*.5.30:5555", net16)!!
        assertEquals("10.0.5.30", explicitTail.host)
    }

    @Test
    fun specialAddressWithoutNetworkFailsToResolve() {
        assertNull(ConnectionTarget.unmarshalFrom("*gateway*:5555") { null })
        assertNull(ConnectionTarget.unmarshalFrom("*netAddress*.1:5555") { null })
    }

    @Test
    fun invalidNetAddressTailFailsToResolve() {
        assertNull(ConnectionTarget.unmarshalFrom("*netAddress*.999:5555", net24))
    }

    @Test
    fun bareAliasesAreOrdinaryDomains() {
        val gateway = ConnectionTarget.unmarshalFrom("gateway:5555") { error("must not be called") }!!
        assertEquals("gateway", gateway.host)
        assertEquals(5555, gateway.port)
        val netAddress = ConnectionTarget.unmarshalFrom("netAddress:5555") { error("must not be called") }!!
        assertEquals("netAddress", netAddress.host)
        assertEquals(5555, netAddress.port)
    }

    @Test
    fun nonLiteralStarHostsStayOrdinaryDomains() {
        assertEquals("*gateway*.1", ConnectionTarget.unmarshalFrom("*gateway*.1:5555", net24)!!.host)
        assertEquals("*GATEWAY*", ConnectionTarget.unmarshalFrom("*GATEWAY*:5555", net24)!!.host)
    }

    @Test
    fun specialAddressInputIsPreservedForStorage() {
        val target = ConnectionTarget(host = "192.168.43.1", port = 5555)
        assertEquals("*gateway*:5555", ConnectionTarget.storageAddress("*gateway*:5555", target))
        assertEquals("*netAddress*.1:5555", ConnectionTarget.storageAddress("*netAddress*.1:5555", target))
    }

    @Test
    fun isSpecialAddressMatchesOnlyExactSyntax() {
        assertTrue(ConnectionTarget.isSpecialAddress("*gateway*:5555"))
        assertTrue(ConnectionTarget.isSpecialAddress("*netAddress*.1:5555"))
        assertFalse(ConnectionTarget.isSpecialAddress("gateway:5555"))
        assertFalse(ConnectionTarget.isSpecialAddress("netAddress:5555"))
        assertFalse(ConnectionTarget.isSpecialAddress("*gateway*.1:5555"))
        assertFalse(ConnectionTarget.isSpecialAddress("192.168.43.1:5555"))
    }
}
