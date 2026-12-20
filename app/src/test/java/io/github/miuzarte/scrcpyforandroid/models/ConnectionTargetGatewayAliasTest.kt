package io.github.miuzarte.scrcpyforandroid.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionTargetGatewayAliasTest {
    private val gateway = { "192.168.1.1" }

    @Test
    fun gatewayAliasWithPortResolvesDhcpGateway() {
        val t = ConnectionTarget.unmarshalFrom("gateway:5555", gateway)!!
        assertEquals("192.168.1.1", t.host)
        assertEquals(5555, t.port)
        assertEquals(DeviceConnectionType.LAN, t.connectionType)
    }

    @Test
    fun bareGatewayUsesDefaultPort() {
        val t = ConnectionTarget.unmarshalFrom("gateway", gateway)!!
        assertEquals("192.168.1.1", t.host)
        assertEquals(io.github.miuzarte.scrcpyforandroid.constants.Defaults.ADB_PORT, t.port)
    }

    @Test
    fun aliasIsCaseInsensitive() {
        assertEquals("192.168.1.1", ConnectionTarget.unmarshalFrom("GATEWAY:5556", gateway)!!.host)
        assertEquals(5556, ConnectionTarget.unmarshalFrom("Gateway:5556", gateway)!!.port)
        assertEquals("192.168.1.1", ConnectionTarget.unmarshalFrom("netAddress:5557", gateway)!!.host)
        assertEquals("192.168.1.1", ConnectionTarget.unmarshalFrom("NetAddress", gateway)!!.host)
        assertEquals(5555, ConnectionTarget.unmarshalFrom("netAddress", gateway)!!.port)
    }

    @Test
    fun unresolvedGatewayKeepsLiteralAndPort() {
        val t = ConnectionTarget.unmarshalFrom("gateway:5555") { null }!!
        assertEquals("gateway", t.host)
        assertEquals(5555, t.port)
    }

    @Test
    fun plainHostIsNotResolvedAndDoesNotNeedGateway() {
        val t = ConnectionTarget.unmarshalFrom("192.168.1.20:5555") { error("must not be called") }!!
        assertEquals("192.168.1.20", t.host)
        assertEquals(5555, t.port)
    }

    @Test
    fun aliasMatcher() {
        assertTrue(ConnectionTarget.isGatewayAlias("gateway"))
        assertTrue(ConnectionTarget.isGatewayAlias(" GATEWAY "))
        assertTrue(ConnectionTarget.isGatewayAlias("netAddress"))
        assertFalse(ConnectionTarget.isGatewayAlias("gateway.lan"))
        assertFalse(ConnectionTarget.isGatewayAlias("192.168.1.1"))
    }
}
