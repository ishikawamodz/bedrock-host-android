package com.ishikawamodz.bedrockhost.data

import com.ishikawamodz.bedrockhost.bds.PlayerConfigStore
import com.ishikawamodz.bedrockhost.bds.PlayerPermissionLevel
import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.service.ConsoleRingBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ServerRepositoryAndPlayersStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `ServerRepository supports Create, Switch, Rename, Delete guard, and path containment`() =
        runTest {
            val root = tempFolder.newFolder("servers")
            val repo = ServerRepository(
                store = InMemoryHostStateStore(),
                serversRootDir = root,
                nowEpochMs = { 10_000L },
                ioDispatcher = Dispatchers.Unconfined,
            )

            val initial = repo.ensureDefaultServerIfEmpty()
            assertEquals(1, initial.servers.size)
            val firstId = initial.selectedServer!!.id
            assertTrue(repo.serverDirectory(firstId).isDirectory)

            val created = repo.createServer("Creative Lab", ipv4Port = 19134, ipv6Port = 19135).getOrThrow()
            assertEquals("Creative Lab", created.name)
            assertEquals(19134, created.ipv4Port)
            assertEquals(created.id, repo.snapshot.first().selectedServerId)

            repo.renameServer(created.id, "Redstone Lab").getOrThrow()
            assertEquals("Redstone Lab", repo.snapshot.first().selectedServer?.name)

            // Deleting while running fails closed
            val blocked = repo.deleteServer(created.id, activeRunningServerId = created.id)
            assertTrue(blocked.isFailure)
            assertTrue(repo.serverDirectory(created.id).isDirectory)

            // Deleting after stopped removes server and directory
            val deleted = repo.deleteServer(created.id, activeRunningServerId = null)
            assertTrue(deleted.isSuccess)
            assertFalse(repo.serverDirectory(created.id).exists())
            assertEquals(firstId, repo.snapshot.first().selectedServerId)

            // Checklist persistence
            repo.toggleChecklistItem("disable_ppk", true)
            assertTrue("disable_ppk" in repo.snapshot.first().osChecklistCompleted)

            // Path traversal rejection
            assertThrows(IllegalArgumentException::class.java) {
                repo.serverDirectory("../outside")
            }
            assertThrows(IllegalArgumentException::class.java) {
                repo.serverDirectory("a/b")
            }
        }

    @Test
    fun `PlayerConfigStore manages allowlist and permissions atomically with validation`() {
        val serverDir = tempFolder.newFolder("srv-players")

        assertTrue(
            PlayerConfigStore.addAllowlistPlayer(serverDir, "Bad\nName").isFailure,
        )
        val allow1 = PlayerConfigStore.addAllowlistPlayer(
            serverDir = serverDir,
            playerName = "Alex Smith",
            xuid = "253541234567",
            ignoresPlayerLimit = false,
        ).getOrThrow()
        assertEquals(1, allow1.size)
        assertEquals("Alex Smith", allow1.single().name)

        val toggled = PlayerConfigStore.toggleIgnoresPlayerLimit(serverDir, "Alex Smith", true)
        assertTrue(toggled.single().ignoresPlayerLimit)

        val afterRemove = PlayerConfigStore.removeAllowlistPlayer(serverDir, "Alex Smith")
        assertTrue(afterRemove.isEmpty())

        assertTrue(PlayerConfigStore.upsertPermission(serverDir, "not-numeric", PlayerPermissionLevel.OPERATOR).isFailure)
        PlayerConfigStore.upsertPermission(serverDir, "253547654321", PlayerPermissionLevel.MEMBER).getOrThrow()
        PlayerConfigStore.upsertPermission(serverDir, "253547654321", PlayerPermissionLevel.OPERATOR).getOrThrow()

        val perms = PlayerConfigStore.readPermissions(serverDir)
        assertEquals(1, perms.size)
        assertEquals(PlayerPermissionLevel.OPERATOR, perms.single().permission)
        assertTrue(File(serverDir, "permissions.json").readText().contains("\"operator\""))

        val removedPerms = PlayerConfigStore.removePermission(serverDir, "253547654321")
        assertTrue(removedPerms.isEmpty())
    }

    @Test
    fun `ConsoleRingBuffer extracts and removes online player XUIDs accurately`() {
        val ring = ConsoleRingBuffer()
        ring.append("[INFO] Player connected: Steve, xuid: 253547654321")
        assertEquals("253547654321", ring.signals.value.connectedPlayerXuids["Steve"])

        ring.append("[INFO] Player disconnected: Steve, xuid: 253547654321")
        assertFalse(ring.signals.value.connectedPlayerXuids.containsKey("Steve"))
    }

    @Test
    fun `ServerRepository persists and clears self-check metadata cleanly`() = runTest {
        val repo = ServerRepository(
            store = InMemoryHostStateStore(),
            serversRootDir = tempFolder.newFolder("servers-selfcheck"),
            nowEpochMs = { 10_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )

        repo.saveSelfCheckResult(
            box64Version = "Box64 with Dynarec v0.4.4",
            output = "Box64 v0.4.4 OK",
            succeeded = true,
            degradedNoSeccomp = true,
        )
        val saved = repo.snapshot.first()
        assertEquals("Box64 with Dynarec v0.4.4", saved.lastBox64Version)
        assertEquals("Box64 v0.4.4 OK", saved.lastSelfCheckOutput)
        assertEquals(true, saved.lastSelfCheckSucceeded)
        assertTrue(saved.lastSelfCheckDegradedNoSeccomp)

        repo.clearSelfCheckResult()
        val cleared = repo.snapshot.first()
        assertEquals(null, cleared.lastBox64Version)
        assertEquals(null, cleared.lastSelfCheckOutput)
        assertEquals(null, cleared.lastSelfCheckSucceeded)
        assertFalse(cleared.lastSelfCheckDegradedNoSeccomp)
    }

    @Test
    fun `DataStoreHostStateStore JSON coerces legacy FAST box64Preset cleanly to BALANCED`() {
        val legacyJson = """
            {
              "servers": [
                {
                  "id": "srv-legacy",
                  "name": "Legacy World",
                  "type": "BEDROCK_VANILLA",
                  "serverVersion": "1.21.90.3",
                  "ipv4Port": 19132,
                  "ipv6Port": 19133,
                  "networkMode": "LAN_ONLY",
                  "box64Preset": "FAST",
                  "createdAtEpochMs": 1000
                }
              ],
              "selectedServerId": "srv-legacy"
            }
        """.trimIndent()

        val decoded = DataStoreHostStateStore.JSON.decodeFromString<HostStoreSnapshot>(legacyJson)
        assertEquals(1, decoded.servers.size)
        assertEquals(Box64Preset.BALANCED, decoded.servers.single().box64Preset)
        assertEquals("Default", decoded.servers.single().box64Preset.displayName)
    }
}
