package com.github.mytv.dv.feature.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class CookiePairingViewModelTest {
    private fun ipv4(address: String): Inet4Address = InetAddress.getByName(address) as Inet4Address

    private fun candidate(
        name: String,
        vararg ips: String,
        isUp: Boolean = true,
        isLoopback: Boolean = false,
        isPointToPoint: Boolean = false,
        isVirtual: Boolean = false,
    ) = CookiePairingViewModel.NetworkInterfaceCandidate(
        name = name,
        isUp = isUp,
        isLoopback = isLoopback,
        isPointToPoint = isPointToPoint,
        isVirtual = isVirtual,
        ipv4Addresses = ips.map(::ipv4),
    )

    @Test fun excludesVpnTunnelsVirtualAndPointToPointInterfacesAndPrefersPhysicalLan() {
        val candidates = listOf(
            candidate("tun0", "10.8.0.2"),
            candidate("utun3", "172.16.0.9"),
            candidate("ppp0", "10.0.0.5"),
            candidate("vpn0", "192.168.99.2"),
            candidate("wg0", "10.20.0.2"),
            candidate("rmnet_data0", "10.30.0.2", isPointToPoint = true),
            candidate("wlan0:0", "192.168.1.99", isVirtual = true),
            candidate("br0", "192.168.50.1"),
            candidate("wlan0", "169.254.10.5", "198.18.0.1", "192.168.1.25"),
        )
        assertEquals("192.168.1.25", CookiePairingViewModel.selectLocalLanAddress(candidates))
    }

    @Test fun returnsNullWhenOnlyTunnelLoopbackOrDownInterfacesExist() {
        val candidates = listOf(
            candidate("lo", "127.0.0.1", isLoopback = true),
            candidate("tun0", "10.8.0.2"),
            candidate("wlan0", "192.168.1.25", isUp = false),
            candidate("eth0", "198.18.0.2"),
        )
        assertNull(CookiePairingViewModel.selectLocalLanAddress(candidates))
    }

    @Test fun cookieLoginInputClampsAtMaxLength() {
        val normal = "sessionid=abc123; ttwid=xyz"
        assertEquals(normal, clampCookieInput(normal))
        val oversized = "a".repeat(MAX_COOKIE_INPUT_LENGTH + 500)
        assertEquals(MAX_COOKIE_INPUT_LENGTH, clampCookieInput(oversized).length)
    }
}
