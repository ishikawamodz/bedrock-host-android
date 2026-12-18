package com.ishikawamodz.bedrockhost.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreModelsTest {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = false
    }

    @Test
    fun `ServerInstance round-trips through kotlinx serialization`() {
        val instance = ServerInstance(
            id = "srv-alpha",
            name = "Survival SMP",
            type = ServerType.BEDROCK_VANILLA,
            serverVersion = "1.21.90.3",
            ipv4Port = 19132,
            ipv6Port = 19133,
            networkMode = NetworkMode.PLAYIT,
            box64Preset = Box64Preset.BALANCED,
            createdAtEpochMs = 1_765_000_000_000L,
        )

        val encoded = json.encodeToString(instance)
        val decoded = json.decodeFromString<ServerInstance>(encoded)
        assertEquals(instance, decoded)
    }

    @Test
    fun `ServerState sealed variants round-trip through kotlinx serialization`() {
        val states: List<ServerState> = listOf(
            ServerState.Stopped,
            ServerState.Preparing(step = "Extracting runtime"),
            ServerState.Starting,
            ServerState.Running(
                pid = 4242L,
                startedAtEpochMs = 1_765_000_000_123L,
                onlinePlayers = 3,
                maxPlayers = 10,
            ),
            ServerState.Stopping,
            ServerState.Failed(reason = "Exited unexpectedly", exitCode = 139),
        )

        for (state in states) {
            val encoded = json.encodeToString(ServerState.serializer(), state)
            val decoded = json.decodeFromString(ServerState.serializer(), encoded)
            assertEquals(state, decoded)
        }
    }

    @Test
    fun `RuntimeDiagnostics round-trips and reports host readiness accurately`() {
        val ready = RuntimeDiagnostics(
            deviceAbi = "arm64-v8a",
            pageSizeBytes = 16_384,
            prootPresent = true,
            prootLoaderPresent = true,
            rootfsInstalled = true,
            box64Version = "0.4.4",
            playitInstalled = false,
            freeStorageBytes = 8_000_000_000L,
            totalRamBytes = 12_000_000_000L,
            availableRamBytes = 6_000_000_000L,
        )
        assertTrue(ready.isHostReady)
        assertEquals(ready, json.decodeFromString<RuntimeDiagnostics>(json.encodeToString(ready)))

        assertFalse(ready.copy(prootPresent = false).isHostReady)
        assertFalse(ready.copy(prootLoaderPresent = false).isHostReady)
        assertFalse(ready.copy(rootfsInstalled = false).isHostReady)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `ServerInstance rejects blank id`() {
        ServerInstance(
            id = "   ",
            name = "Valid",
            createdAtEpochMs = 1L,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `ServerInstance rejects blank name`() {
        ServerInstance(
            id = "srv-1",
            name = "",
            createdAtEpochMs = 1L,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `ServerInstance rejects zero port`() {
        ServerInstance(
            id = "srv-1",
            name = "Valid",
            ipv4Port = 0,
            createdAtEpochMs = 1L,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `ServerInstance rejects port above 65535`() {
        ServerInstance(
            id = "srv-1",
            name = "Valid",
            ipv6Port = 65_536,
            createdAtEpochMs = 1L,
        )
    }

    @Test
    fun `Box64Preset presets provide non-empty dynarec overrides`() {
        assertEquals(
            listOf(Box64Preset.BALANCED, Box64Preset.PERFORMANCE, Box64Preset.SAFE),
            Box64Preset.entries,
        )
        for (preset in Box64Preset.entries) {
            assertTrue(preset.displayName.isNotBlank())
            assertEquals("1", preset.envOverrides["BOX64_DYNAREC"])
            val instance = ServerInstance(
                id = "srv-${preset.name.lowercase()}",
                name = "Test ${preset.displayName}",
                box64Preset = preset,
                createdAtEpochMs = 1L,
            )
            val decoded = json.decodeFromString<ServerInstance>(json.encodeToString(instance))
            assertEquals(preset, decoded.box64Preset)
        }
    }
}
