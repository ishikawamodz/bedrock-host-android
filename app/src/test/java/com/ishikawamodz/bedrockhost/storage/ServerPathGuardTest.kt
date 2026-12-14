package com.ishikawamodz.bedrockhost.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ServerPathGuardTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createServerTree(): Pair<File, File> {
        val root = tempFolder.newFolder("files")
        val serversRoot = File(root, "servers").apply { mkdirs() }
        val srv = File(serversRoot, "srv-1").apply { mkdirs() }
        File(srv, "server.properties").writeText("server-name=Test\n")
        File(srv, "bedrock_server").writeText("binary")
        File(srv, ".bedrockhost-version").writeText("1.26.70.3\n")
        File(srv, "keys").apply { mkdirs() }
        File(srv, "keys/private.pem").writeText("SECRET_KEY")
        val dbDir = File(srv, "worlds/MyWorld/db").apply { mkdirs() }
        File(dbDir, "CURRENT").writeText("MANIFEST-000001\n")
        File(srv, "worlds/MyWorld/levelname.txt").writeText("MyWorld\n")
        return serversRoot to srv
    }

    @Test
    fun `rejects traversal, NUL, backslashes, drive prefixes, blank segments, and oversized display names`() {
        val (serversRoot, _) = createServerTree()
        val guard = ServerPathGuard(serversRootDir = serversRoot)

        val maliciousIds = listOf(
            "",
            "servers/../shared_prefs",
            "srv-1/../shared_prefs",
            "../shared_prefs",
            "srv-1/..",
            "srv-1/.",
            "srv-1/worlds/../../etc/passwd",
            "srv-1\\server.properties",
            "srv-1/worlds\\db",
            "srv-1/foo\u0000bar",
            "/srv-1/server.properties",
            "srv-1/",
            "C:\\Windows\\System32",
            "srv-1//server.properties",
            "srv-1/ /file.txt",
            ".hidden-server/file.txt",
            "srv-1/${"a".repeat(256)}",
        )
        for (id in maliciousIds) {
            assertThrows("Expected SecurityException for documentId: $id", SecurityException::class.java) {
                guard.resolveDocumentId(id)
            }
        }

        // Rename & display name validation
        val badDisplayNames = listOf(
            "",
            ".",
            "..",
            "../x",
            "a/b",
            "a\\b",
            "bad\u0000name",
            "C:evil",
            ".bedrockhost-secret",
            "x".repeat(256),
        )
        for (name in badDisplayNames) {
            assertThrows("Expected SecurityException for rename to: $name", SecurityException::class.java) {
                guard.resolveRenameTarget("srv-1/server.properties", name)
            }
            assertThrows("Expected SecurityException for create: $name", SecurityException::class.java) {
                guard.resolveChildForCreate("srv-1", name)
            }
        }
    }

    @Test
    fun `rejects symlinks inside servers pointing outside and hides them from listings`() {
        val (serversRoot, srv) = createServerTree()
        val outsideDir = tempFolder.newFolder("shared_prefs")
        val outsideSecret = File(outsideDir, "secrets.xml").apply { writeText("secret") }

        Files.createSymbolicLink(File(srv, "escape-file.txt").toPath(), outsideSecret.toPath())
        Files.createSymbolicLink(File(srv, "escape-dir").toPath(), outsideDir.toPath())

        val guard = ServerPathGuard(serversRootDir = serversRoot)

        assertThrows(SecurityException::class.java) {
            guard.resolveDocumentId("srv-1/escape-file.txt")
        }
        assertThrows(SecurityException::class.java) {
            guard.resolveDocumentId("srv-1/escape-dir")
        }
        assertThrows(SecurityException::class.java) {
            guard.resolveDocumentId("srv-1/escape-dir/secrets.xml")
        }
        assertThrows(SecurityException::class.java) {
            guard.resolveChildForCreate("srv-1/escape-dir", "pwn.txt")
        }

        val visibleNames = guard.listVisibleChildren("srv-1").map { it.file.name }
        assertFalse(visibleNames.contains("escape-file.txt"))
        assertFalse(visibleNames.contains("escape-dir"))
    }

    @Test
    fun `blocks sensitive paths keys, bedrock_server, and hidden internal files from access and listing`() {
        val (serversRoot, _) = createServerTree()
        val guard = ServerPathGuard(serversRootDir = serversRoot)

        val blockedIds = listOf(
            "srv-1/keys",
            "srv-1/keys/private.pem",
            "srv-1/bedrock_server",
            "srv-1/.bedrockhost-version",
            "srv-1/worlds/.bedrockhost-tmp",
        )
        for (id in blockedIds) {
            assertThrows("Expected blocked path rejection for $id", SecurityException::class.java) {
                guard.resolveDocumentId(id)
            }
        }

        // Cannot create or rename into blocked names at server root
        assertThrows(SecurityException::class.java) {
            guard.resolveChildForCreate("srv-1", "keys")
        }
        assertThrows(SecurityException::class.java) {
            guard.resolveRenameTarget("srv-1/server.properties", "bedrock_server")
        }

        val visibleNames = guard.listVisibleChildren("srv-1").map { it.file.name }
        assertTrue(visibleNames.contains("server.properties"))
        assertTrue(visibleNames.contains("worlds"))
        assertFalse(visibleNames.contains("keys"))
        assertFalse(visibleNames.contains("bedrock_server"))
        assertFalse(visibleNames.contains(".bedrockhost-version"))
    }

    @Test
    fun `enforces live LevelDB write-lock and ancestor protection while running, allows reads, and unlocks when stopped`() {
        val (serversRoot, _) = createServerTree()
        var running = true

        val guard = ServerPathGuard(
            serversRootDir = serversRoot,
            isServerActive = { id -> running && id == "srv-1" },
            isLiveLockedPath = { id, rel ->
                running && id == "srv-1" && Regex("^worlds/[^/]+/db(?:/.*)?$").matches(rel)
            },
        )

        val currentDoc = guard.resolveDocumentId("srv-1/worlds/MyWorld/db/CURRENT", requireExists = true)
        assertTrue(currentDoc.isLiveLocked)

        // Read-only open allowed on live-locked file
        guard.assertOpenModeAllowed(currentDoc, "r")

        // Write/truncate/append modes rejected on live-locked file
        for (mode in listOf("w", "rw", "rwt", "wa", "wt")) {
            assertThrows("Mode '$mode' must be rejected while running", SecurityException::class.java) {
                guard.assertOpenModeAllowed(currentDoc, mode)
            }
        }

        // Create inside db/, rename, delete, move rejected on db/ and db/CURRENT
        assertThrows(SecurityException::class.java) {
            guard.resolveChildForCreate("srv-1/worlds/MyWorld/db", "000009.ldb")
        }
        assertThrows(SecurityException::class.java) {
            guard.resolveRenameTarget("srv-1/worlds/MyWorld/db/CURRENT", "CURRENT.bak")
        }
        assertThrows(SecurityException::class.java) {
            guard.assertMutable(currentDoc, DocumentMutation.DELETE)
        }
        assertThrows(SecurityException::class.java) {
            guard.resolveMove("srv-1/worlds/MyWorld/db/CURRENT", "srv-1")
        }

        // Ancestor directories (<runningServer>, worlds, worlds/<world>) cannot be deleted/renamed/moved while running
        for (ancestorId in listOf("srv-1", "srv-1/worlds", "srv-1/worlds/MyWorld")) {
            val ancestor = guard.resolveDocumentId(ancestorId, requireExists = true)
            assertTrue("Expected ancestorOfLiveLock for $ancestorId", ancestor.isAncestorOfLiveLock)
            assertThrows(SecurityException::class.java) {
                guard.assertMutable(ancestor, DocumentMutation.DELETE)
            }
            assertThrows(SecurityException::class.java) {
                guard.assertMutable(ancestor, DocumentMutation.RENAME)
            }
            assertThrows(SecurityException::class.java) {
                guard.assertMutable(ancestor, DocumentMutation.MOVE_SOURCE)
            }
        }

        // Non-db files (like server.properties) remain editable while running
        val propsDoc = guard.resolveDocumentId("srv-1/server.properties", requireExists = true)
        assertFalse(propsDoc.isLiveLocked)
        guard.assertOpenModeAllowed(propsDoc, "rw")

        // Once stopped, writes/renames/deletes on worlds/*/db/* and worlds/<world> are allowed
        running = false
        val unlockedCurrent = guard.resolveDocumentId("srv-1/worlds/MyWorld/db/CURRENT", requireExists = true)
        assertFalse(unlockedCurrent.isLiveLocked)
        guard.assertOpenModeAllowed(unlockedCurrent, "rw")
        guard.assertMutable(unlockedCurrent, DocumentMutation.DELETE)

        val unlockedWorld = guard.resolveDocumentId("srv-1/worlds/MyWorld", requireExists = true)
        assertFalse(unlockedWorld.isAncestorOfLiveLock)
        guard.assertMutable(unlockedWorld, DocumentMutation.RENAME)
        guard.assertMutable(unlockedWorld, DocumentMutation.DELETE)

        assertTrue(guard.isChildDocument("root", "srv-1/worlds/MyWorld"))
        assertTrue(guard.isChildDocument("srv-1/worlds", "srv-1/worlds/MyWorld/db/CURRENT"))
        assertFalse(guard.isChildDocument("srv-1/worlds", "srv-1/server.properties"))
        assertEquals("srv-1/worlds/MyWorld/db/CURRENT", unlockedCurrent.documentId)
    }

    @Test
    fun `exposes isBlockedRelativePath, containsLiveLockedDescendant, sanitizeDisplayName, and assertMoveOrCopyAllowed`() {
        val (serversRoot, srv) = createServerTree()
        File(srv, "dirA/sub").mkdirs()
        File(srv, "dirA/hello.txt").writeText("hi")
        File(srv, "dirB").mkdirs()

        var running = true
        val guard = ServerPathGuard(
            serversRootDir = serversRoot,
            isServerActive = { id -> running && id == "srv-1" },
        )

        // isBlockedRelativePath
        assertTrue(guard.isBlockedRelativePath("keys"))
        assertTrue(guard.isBlockedRelativePath("keys/private.pem"))
        assertTrue(guard.isBlockedRelativePath("bedrock_server"))
        assertTrue(guard.isBlockedRelativePath(".bedrockhost-version"))
        assertTrue(guard.isBlockedRelativePath("worlds/.bedrockhost-tmp"))
        assertFalse(guard.isBlockedRelativePath("worlds/Bedrock level"))
        assertFalse(guard.isBlockedRelativePath("server.properties"))

        // sanitizeDisplayName allows spaces, trims, rejects invalid/blocked
        assertEquals("Bedrock level", guard.sanitizeDisplayName("  Bedrock level  "))
        for (bad in listOf("", "   ", ".", "..", "a/b", "a\\b", "x\u0000y", "keys", "bedrock_server", ".bedrockhost-1", "a".repeat(256))) {
            assertThrows("Expected SecurityException for '$bad'", SecurityException::class.java) {
                guard.sanitizeDisplayName(bad)
            }
        }

        // containsLiveLockedDescendant when running
        assertTrue(guard.containsLiveLockedDescendant("srv-1", ""))
        assertTrue(guard.containsLiveLockedDescendant("srv-1", "worlds"))
        assertTrue(guard.containsLiveLockedDescendant("srv-1", "worlds/MyWorld"))
        assertTrue(guard.containsLiveLockedDescendant("srv-1", "worlds/MyWorld/db"))
        assertTrue(guard.containsLiveLockedDescendant("srv-1", "worlds/MyWorld/db/CURRENT"))
        assertFalse(guard.containsLiveLockedDescendant("srv-1", "worlds/MyWorld/levelname.txt"))
        assertFalse(guard.containsLiveLockedDescendant("srv-1", "server.properties"))

        // assertMoveOrCopyAllowed rejects live-locked source while running
        assertThrows(SecurityException::class.java) {
            guard.assertMoveOrCopyAllowed("srv-1", "worlds/MyWorld", "dirB", isMove = true)
        }
        assertThrows(SecurityException::class.java) {
            guard.assertMoveOrCopyAllowed("srv-1", "worlds/MyWorld", "dirB", isMove = false)
        }

        // Rejects moving/copying directory into itself or descendant
        running = false
        assertFalse(guard.containsLiveLockedDescendant("srv-1", "worlds/MyWorld/db"))
        assertThrows(SecurityException::class.java) {
            guard.assertMoveOrCopyAllowed("srv-1", "dirA", "dirA", isMove = true)
        }
        assertThrows(SecurityException::class.java) {
            guard.assertMoveOrCopyAllowed("srv-1", "dirA", "dirA/sub", isMove = false)
        }
        assertThrows(SecurityException::class.java) {
            guard.assertMoveOrCopyAllowed("srv-1", "keys", "dirB", isMove = false)
        }

        // Valid move/copy succeeds
        val (src, dst) = guard.assertMoveOrCopyAllowed("srv-1", "dirA/hello.txt", "dirB", isMove = true)
        assertEquals("dirA/hello.txt", src.relativePath)
        assertEquals("dirB", dst.relativePath)
    }
}
