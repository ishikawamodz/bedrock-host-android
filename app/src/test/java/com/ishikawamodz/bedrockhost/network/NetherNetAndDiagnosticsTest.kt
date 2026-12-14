package com.ishikawamodz.bedrockhost.network

import com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore
import com.ishikawamodz.bedrockhost.core.model.DiagnosticsSanitizer
import com.ishikawamodz.bedrockhost.core.model.NetworkMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

class NetherNetAndDiagnosticsTest {

    @Test
    fun `FixedUdpMapping and validateServerUdpPorts accept numeric IPv4 and IPv6 and reject DNS hostnames or mismatched counts`() {
        assertTrue(NetherNetConfigValidator.isNumericIpv4("192.168.1.10"))
        assertTrue(NetherNetConfigValidator.isNumericIpv4("203.0.113.42"))
        assertFalse(NetherNetConfigValidator.isNumericIpv4("192.168.01.10"))
        assertFalse(NetherNetConfigValidator.isNumericIpv4("256.1.1.1"))
        assertFalse(NetherNetConfigValidator.isNumericIpv4("play.example.com"))

        assertTrue(NetherNetConfigValidator.isNumericIpv6("2001:db8::1"))
        assertTrue(NetherNetConfigValidator.isNumericIpv6("::1"))
        assertFalse(NetherNetConfigValidator.isNumericIpv6("localhost"))
        assertFalse(NetherNetConfigValidator.isNumericIpv6("2001::db8::1"))

        val validIpv4 = NetherNetConfigValidator.validateServerUdpPorts("203.0.113.42:19132-19135:19132-19135")
        assertTrue(validIpv4 is UdpPortsValidationResult.Valid)
        assertEquals(
            "203.0.113.42:19132-19135:19132-19135",
            (validIpv4 as UdpPortsValidationResult.Valid).mapping.format(),
        )

        val validIpv6 = NetherNetConfigValidator.validateServerUdpPorts("[2001:db8::1]:20000-20002:19132-19134")
        assertTrue(validIpv6 is UdpPortsValidationResult.Valid)
        assertEquals(3, (validIpv6 as UdpPortsValidationResult.Valid).mapping.externalRange.count)

        val badInputs = listOf(
            "play.example.com:19132-19132:19132-19132",
            "localhost:19132-19132:19132-19132",
            "203.0.113.42:19132-19135:19132-19133", // unequal range count
            "203.0.113.42:19135-19132:19132-19135", // reversed range
            "203.0.113.42:0-1:1-2",                 // port 0
            "203.0.113.42:70000-70001:1-2",         // > 65535
        )
        for (bad in badInputs) {
            val res = NetherNetConfigValidator.validateServerUdpPorts(bad)
            assertTrue("Expected rejection for $bad", res is UdpPortsValidationResult.Invalid)
        }

        assertThrows(IllegalArgumentException::class.java) {
            FixedUdpMapping("my-server.ddns.net", PortRange(19132, 19132), PortRange(19132, 19132))
        }
        assertThrows(IllegalArgumentException::class.java) {
            FixedUdpMapping("203.0.113.42", PortRange(19132, 19135), PortRange(19132, 19132))
        }
    }

    @Test
    fun `applyNetworkMode writes transport=nethernet and leaves server-udp-ports unset by default`() {
        val baseDoc = ServerPropertiesStore.parse("server-name=Test\nserver-udp-ports=1.2.3.4:1-1:1-1\n")

        val portForwardDefault = NetherNetConfigValidator.applyNetworkMode(
            document = baseDoc,
            mode = NetworkMode.PORT_FORWARD,
            serverPort = 19132,
        ).getOrThrow()
        assertEquals("nethernet", portForwardDefault["transport"])
        assertEquals("19132", portForwardDefault["server-port"])
        assertNull(portForwardDefault["server-udp-ports"])

        val mapping = FixedUdpMapping("203.0.113.42", PortRange(25000, 25003), PortRange(25000, 25003))
        val portForwardFixed = NetherNetConfigValidator.applyNetworkMode(
            document = baseDoc,
            mode = NetworkMode.PORT_FORWARD,
            serverPort = 19132,
            fixedUdpMapping = mapping,
        ).getOrThrow()
        assertEquals("203.0.113.42:25000-25003:25000-25003", portForwardFixed["server-udp-ports"])
    }

    @Test
    fun `NetworkDiagnosticsManager detects LAN IP drift, probes loopback join endpoint, and checks public IP`() =
        runTest {
            var currentLan = "192.168.1.45"
            val running = AtomicBoolean(true)
            val serverSocket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
            val serverThread = Thread {
                while (running.get()) {
                    try {
                        val client = serverSocket.accept()
                        client.use { socket ->
                            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                            val reqLine = reader.readLine().orEmpty()
                            while (true) {
                                val header = reader.readLine()
                                if (header.isNullOrEmpty()) break
                            }
                            val body = if (reqLine.contains("/v1/join")) "{\"status\":\"ok\"}" else "{}"
                            val status = if (reqLine.contains("/v1/join")) "200 OK" else "404 Not Found"
                            val httpResp = "HTTP/1.1 $status\r\n" +
                                "Content-Type: application/json\r\n" +
                                "Content-Length: ${body.length}\r\n" +
                                "Connection: close\r\n\r\n" +
                                body
                            socket.getOutputStream().write(httpResp.toByteArray(StandardCharsets.US_ASCII))
                            socket.getOutputStream().flush()
                        }
                    } catch (_: Throwable) {
                        if (!running.get()) break
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }

            try {
                val boundPort = serverSocket.localPort
                val mockPublicClient = OkHttpClient.Builder()
                    .addInterceptor { chain ->
                        val req = chain.request()
                        if (req.url.host == "api.ipify.org") {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body("198.51.100.24\n".toResponseBody(null))
                                .build()
                        } else {
                            chain.proceed(req)
                        }
                    }
                    .build()

                val diagnostics = NetworkDiagnosticsManager(
                    localNetworkProvider = LocalNetworkProvider {
                        ActiveNetworkInfo(currentLan, ActiveNetworkTransport.WIFI)
                    },
                    baseHttpClient = mockPublicClient,
                    ioDispatcher = Dispatchers.Unconfined,
                )

                val noDrift = diagnostics.checkLanIpv4Drift("192.168.1.45")
                assertFalse(noDrift.hasDrifted)
                currentLan = "192.168.1.88"
                val drifted = diagnostics.checkLanIpv4Drift("192.168.1.45")
                assertTrue(drifted.hasDrifted)
                assertEquals("192.168.1.88", drifted.currentLanIp)

                val healthNotAccepting = diagnostics.probeLocalJoinEndpoint(
                    boundPort,
                    acceptingClientsObserved = false,
                )
                assertTrue(healthNotAccepting.tcpReachable)
                assertEquals(200, healthNotAccepting.httpStatusCode)
                assertFalse(healthNotAccepting.isReady)

                val report = diagnostics.checkPublicIpAndReachability(
                    serverPort = boundPort,
                    acceptingClientsObserved = true,
                )
                assertEquals("198.51.100.24", report.publicIp)
                assertEquals("192.168.1.88", report.lanIp)
                assertTrue(report.localJoinHealth.isReady)
            } finally {
                running.set(false)
                runCatching { serverSocket.close() }
                serverThread.join(1_000L)
            }
        }

    @Test
    fun `isCgnatIpv4 accurately identifies RFC 6598 100-64-0-0 slash 10 range`() {
        assertTrue(NetworkAddressClassifier.isCgnatIpv4("100.64.0.0"))
        assertTrue(NetworkAddressClassifier.isCgnatIpv4("100.84.187.60"))
        assertTrue(NetworkAddressClassifier.isCgnatIpv4("100.127.255.255"))

        assertFalse(NetworkAddressClassifier.isCgnatIpv4("100.63.255.255"))
        assertFalse(NetworkAddressClassifier.isCgnatIpv4("100.128.0.0"))
        assertFalse(NetworkAddressClassifier.isCgnatIpv4("192.168.1.45"))
        assertFalse(NetworkAddressClassifier.isCgnatIpv4("10.0.0.1"))
        assertFalse(NetworkAddressClassifier.isCgnatIpv4("not-an-ip"))
    }

    @Test
    fun `describeActiveNetwork labels Wi-Fi vs cellular CGNAT vs non-Wi-Fi transports accurately`() {
        val wifiPres = NetworkAddressClassifier.describeActiveNetwork(
            info = ActiveNetworkInfo("192.168.1.45", ActiveNetworkTransport.WIFI),
            port = 19132,
        )
        assertEquals("Active Wi-Fi IPv4", wifiPres.ipLabel)
        assertEquals("Active Wi-Fi IPv4: 192.168.1.45 • Port 19132", wifiPres.summaryLine)
        assertNull(wifiPres.advisoryNote)
        assertTrue(wifiPres.isWifiLanReady)

        val cellCgnatPres = NetworkAddressClassifier.describeActiveNetwork(
            info = ActiveNetworkInfo("100.84.187.60", ActiveNetworkTransport.CELLULAR),
            port = 19132,
        )
        assertEquals("Active Device IPv4 (Cellular)", cellCgnatPres.ipLabel)
        assertFalse(cellCgnatPres.summaryLine.contains("Wi-Fi"))
        assertTrue(cellCgnatPres.advisoryNote?.contains("100.64.0.0/10") == true)
        assertTrue(cellCgnatPres.advisoryNote?.contains("Wi-Fi") == true)
        assertFalse(cellCgnatPres.isWifiLanReady)

        val cellPres = NetworkAddressClassifier.describeActiveNetwork(
            info = ActiveNetworkInfo("10.12.34.56", ActiveNetworkTransport.CELLULAR),
            port = 19132,
        )
        assertEquals("Active Device IPv4 (Cellular)", cellPres.ipLabel)
        assertTrue(cellPres.advisoryNote?.contains("Wi-Fi") == true)
        assertFalse(cellPres.isWifiLanReady)

        val wifiCgnatPres = NetworkAddressClassifier.describeActiveNetwork(
            info = ActiveNetworkInfo("100.64.1.2", ActiveNetworkTransport.WIFI),
            port = 19132,
        )
        assertEquals("Active Device IPv4 (CGNAT)", wifiCgnatPres.ipLabel)
        assertFalse(wifiCgnatPres.ipLabel == "Active Wi-Fi IPv4")
        assertTrue(wifiCgnatPres.advisoryNote?.contains("100.64.0.0/10") == true)
        assertFalse(wifiCgnatPres.isWifiLanReady)

        val otherCgnatPres = NetworkAddressClassifier.describeActiveNetwork(
            info = ActiveNetworkInfo("100.100.1.5", ActiveNetworkTransport.OTHER),
            port = 19132,
        )
        assertEquals("Active Device IPv4 (Cellular)", otherCgnatPres.ipLabel)
        assertFalse(otherCgnatPres.isWifiLanReady)

        val otherPres = NetworkAddressClassifier.describeActiveNetwork(
            info = ActiveNetworkInfo("172.16.0.2", ActiveNetworkTransport.OTHER),
            port = 19132,
        )
        assertEquals("Active Device IPv4 (Other)", otherPres.ipLabel)
        assertFalse(otherPres.isWifiLanReady)

        val nonePres = NetworkAddressClassifier.describeActiveNetwork(
            info = ActiveNetworkInfo(null, ActiveNetworkTransport.NONE),
            port = 19132,
        )
        assertEquals("Active Device IPv4: Not connected • Port 19132", nonePres.summaryLine)
        assertFalse(nonePres.isWifiLanReady)
    }

    @Test
    fun `checkLanIpv4Drift ignores cellular and CGNAT addresses`() {
        val diagnostics = NetworkDiagnosticsManager(
            localNetworkProvider = LocalNetworkProvider {
                ActiveNetworkInfo("100.84.187.60", ActiveNetworkTransport.CELLULAR)
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val drift = diagnostics.checkLanIpv4Drift("192.168.1.45")
        assertNull(drift.currentLanIp)
        assertFalse(drift.hasDrifted)
        assertEquals("100.84.187.60", drift.activeNetwork.ipv4)
        assertEquals(ActiveNetworkTransport.CELLULAR, drift.activeNetwork.transport)
    }

    @Test
    fun `DiagnosticsSanitizer enforces word boundaries on version prefixes without breaking version strings`() {
        val sample = """
            Server 203.0.113.42 failed
            server: 192.168.1.5
            dev 10.0.0.1
            over 203.0.113.42
            BDS version 1.26.70.3
            BDS 1.26.70.3
            v1.26.70.3
        """.trimIndent()
        val sanitized = DiagnosticsSanitizer.sanitize(sample)
        assertFalse(sanitized.contains("203.0.113.42"))
        assertFalse(sanitized.contains("192.168.1.5"))
        assertFalse(sanitized.contains("10.0.0.1"))
        assertTrue(sanitized.contains("BDS version 1.26.70.3"))
        assertTrue(sanitized.contains("BDS 1.26.70.3"))
        assertTrue(sanitized.contains("v1.26.70.3"))
    }

    @Test
    fun `NetworkAddressClassifier labels VPN transport cleanly without Wi-Fi mislabeling`() {
        val vpnPres = NetworkAddressClassifier.describeActiveNetwork(
            info = ActiveNetworkInfo("10.8.0.2", ActiveNetworkTransport.VPN),
            port = 19132,
        )
        assertFalse(vpnPres.isWifiLanReady)
        assertFalse(vpnPres.ipLabel.contains("Wi-Fi"))
        assertEquals("Active Device IPv4 (VPN)", vpnPres.ipLabel)
        assertTrue(vpnPres.advisoryNote?.contains("VPN") == true)

        val vpnLanLike = NetworkAddressClassifier.describeActiveNetwork(
            info = ActiveNetworkInfo("192.168.1.45", ActiveNetworkTransport.VPN),
            port = 19132,
        )
        assertFalse(vpnLanLike.isWifiLanReady)
        assertEquals("Active Device IPv4 (VPN)", vpnLanLike.ipLabel)
    }
}
