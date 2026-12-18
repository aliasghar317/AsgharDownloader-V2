package com.asghar.downloader.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubeNetworkRouteTest {
    @Test fun aConfiguredVpnWithoutAConnectedNetworkIsNotDetected() {
        assertFalse(connectedVpnNetwork(false, true, true, "tun0"))
        assertFalse(connectedVpnNetwork(true, false, false, null))
        assertFalse(connectedVpnNetwork(true, false, false, ""))
        assertFalse(connectedVpnNetwork(true, false, true, null))
    }

    @Test fun connectedVpnIsDetectedWithoutAnIpLookupOrValidationOnOem() {
        assertTrue(connectedVpnNetwork(true, true, false, null))
        assertTrue(connectedVpnNetwork(true, false, true, null, active = true))
        assertTrue(connectedVpnNetwork(true, false, false, "tun0"))
        assertTrue(connectedVpnNetwork(true, false, false, "ppp0"))
    }
}
