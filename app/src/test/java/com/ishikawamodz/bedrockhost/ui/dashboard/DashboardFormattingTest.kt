package com.ishikawamodz.bedrockhost.ui.dashboard

import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.model.NetworkMode
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.data.ServerSettings
import com.ishikawamodz.bedrockhost.network.ActiveNetworkInfo
import com.ishikawamodz.bedrockhost.network.ActiveNetworkTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardFormattingTest {

    @Test
    fun `formatServerSubtitle formats uninstalled, installed, and versioned labels cleanly`() {
        assertEquals(
            "No BDS installed • Default",
            formatServerSubtitle(
                serverVersion = null,
                bdsBinaryInstalled = false,
                presetDisplayName = Box64Preset.BALANCED.displayName,
            ),
        )
        assertEquals(
            "No BDS installed • Default",
            formatServerSubtitle(
                serverVersion = "",
                bdsBinaryInstalled = false,
                presetDisplayName = "Default",
            ),
        )
        assertEquals(
            "BDS 1.21.90.3 • Default",
            formatServerSubtitle(
                serverVersion = "1.21.90.3",
                bdsBinaryInstalled = true,
                presetDisplayName = "Default",
            ),
        )
        assertEquals(
            "BDS installed • Safe",
            formatServerSubtitle(
                serverVersion = "",
                bdsBinaryInstalled = true,
                presetDisplayName = "Safe",
            ),
        )
        assertEquals("No BDS installed • Default", DashboardUiState().serverSubtitle)
    }

    @Test
    fun `DashboardUiState derives transport-aware address subtitles and copy targets`() {
        val baseServer = ServerInstance(
            id = "srv-1",
            name = "Survival",
            ipv4Port = 19132,
            networkMode = NetworkMode.LAN_ONLY,
            box64Preset = Box64Preset.BALANCED,
            createdAtEpochMs = 1_000L,
        )

        val wifiLan = DashboardUiState(
            selectedServer = baseServer,
            lanIpv4 = "192.168.1.45",
            activeNetwork = ActiveNetworkInfo("192.168.1.45", ActiveNetworkTransport.WIFI),
        )
        assertEquals("192.168.1.45:19132", wifiLan.activeAddress)
        assertEquals("LAN IPv4 Address", wifiLan.activeAddressSubtitle)
        assertTrue(wifiLan.isCopyableAddress)

        val offlineLan = DashboardUiState(
            selectedServer = baseServer,
            lanIpv4 = null,
            activeNetwork = ActiveNetworkInfo(null, ActiveNetworkTransport.NONE),
        )
        assertEquals("Not connected", offlineLan.activeAddress)
        assertFalse(offlineLan.isCopyableAddress)

        val cellularLan = DashboardUiState(
            selectedServer = baseServer,
            lanIpv4 = "100.84.187.60",
            activeNetwork = ActiveNetworkInfo("100.84.187.60", ActiveNetworkTransport.CELLULAR),
        )
        assertEquals("100.84.187.60:19132", cellularLan.activeAddress)
        assertEquals("Device IPv4 (Cellular — LAN needs Wi-Fi)", cellularLan.activeAddressSubtitle)

        val pfWifi = DashboardUiState(
            selectedServer = baseServer.copy(networkMode = NetworkMode.PORT_FORWARD),
            lanIpv4 = "192.168.1.45",
            activeNetwork = ActiveNetworkInfo("192.168.1.45", ActiveNetworkTransport.WIFI),
        )
        assertEquals("192.168.1.45:19132", pfWifi.activeAddress)
        assertEquals("LAN IPv4 • Port Forward 19132", pfWifi.activeAddressSubtitle)

        val pfOverride = pfWifi.copy(
            serverSettings = ServerSettings(publicAddressOverride = "play.example.com"),
        )
        assertEquals("play.example.com:19132", pfOverride.activeAddress)
        assertEquals("Public Address (Port Forward)", pfOverride.activeAddressSubtitle)

        val pfExplicitPortOverride = pfWifi.copy(
            serverSettings = ServerSettings(publicAddressOverride = "play.example.com:25555"),
        )
        assertEquals("play.example.com:25555", pfExplicitPortOverride.activeAddress)

        val pfIpv6OverrideNoPort = pfWifi.copy(
            serverSettings = ServerSettings(publicAddressOverride = "2001:db8::42"),
        )
        assertEquals("[2001:db8::42]:19132", pfIpv6OverrideNoPort.activeAddress)

        val pfIpv6ExplicitPort = pfWifi.copy(
            serverSettings = ServerSettings(publicAddressOverride = "[2001:db8::42]:25555"),
        )
        assertEquals("[2001:db8::42]:25555", pfIpv6ExplicitPort.activeAddress)

        val playitState = DashboardUiState(
            selectedServer = baseServer.copy(networkMode = NetworkMode.PLAYIT),
            serverSettings = ServerSettings(playitPublicAddress = "cool-server.gl.at.ply.gg:19132"),
        )
        assertEquals("cool-server.gl.at.ply.gg:19132", playitState.activeAddress)
        assertEquals("Playit Public Tunnel Address", playitState.activeAddressSubtitle)
    }

    @Test
    fun `DashboardUiState isLeanHostActive defaults false and activates only while selected server is Preparing, Starting, or Running`() {
        val server = ServerInstance(
            id = "srv-lean",
            name = "Lean SMP",
            createdAtEpochMs = 1_000L,
        )
        val defaultState = DashboardUiState(selectedServer = server)
        assertFalse(defaultState.leanHostModeEnabled)
        assertFalse(defaultState.isLeanHostActive)

        val stoppedLean = defaultState.copy(
            leanHostModeEnabled = true,
            runtimeState = com.ishikawamodz.bedrockhost.service.ServerRuntimeState(
                activeServer = server,
                serverState = com.ishikawamodz.bedrockhost.core.model.ServerState.Stopped,
            ),
        )
        assertFalse(stoppedLean.isLeanHostActive)

        val runningLean = stoppedLean.copy(
            runtimeState = stoppedLean.runtimeState.copy(
                serverState = com.ishikawamodz.bedrockhost.core.model.ServerState.Running(
                    pid = 12L,
                    startedAtEpochMs = 2_000L,
                    onlinePlayers = 1,
                    maxPlayers = 10,
                ),
            ),
        )
        assertTrue(runningLean.isLeanHostActive)

        val stoppingLean = stoppedLean.copy(
            runtimeState = stoppedLean.runtimeState.copy(
                serverState = com.ishikawamodz.bedrockhost.core.model.ServerState.Stopping,
            ),
        )
        assertFalse(stoppingLean.isLeanHostActive)
    }
}
