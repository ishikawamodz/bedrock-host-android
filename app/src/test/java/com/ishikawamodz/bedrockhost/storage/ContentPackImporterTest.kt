package com.ishikawamodz.bedrockhost.storage

import com.ishikawamodz.bedrockhost.runtime.ArchiveSecurityException
import com.ishikawamodz.bedrockhost.runtime.JvmPosixOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

class ContentPackImporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createZipBytes(entries: Map<String, ByteArray>, symlinkEntries: Set<String> = emptySet()): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipArchiveOutputStream(baos).use { zos ->
            for ((name, bytes) in entries) {
                val entry = ZipArchiveEntry(name)
                if (name in symlinkEntries) {
                    entry.unixMode = 0b1010_000_111_111_111 // S_IFLNK | 0777
                }
                entry.size = bytes.size.toLong()
                zos.putArchiveEntry(entry)
                zos.write(bytes)
                zos.closeArchiveEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun writeZipFile(name: String, entries: Map<String, ByteArray>, symlinkEntries: Set<String> = emptySet()): File {
        val file = File(tempFolder.root, name)
        FileOutputStream(file).use { it.write(createZipBytes(entries, symlinkEntries)) }
        return file
    }

    private fun manifestJson(name: String, moduleType: String, uuid: String = "11111111-1111-1111-1111-111111111111"): ByteArray {
        return """
            {
              "format_version": 2,
              "header": {
                "name": "$name",
                "uuid": "$uuid",
                "version": [1, 0, 0]
              },
              "modules": [
                { "type": "$moduleType", "uuid": "22222222-2222-2222-2222-222222222222", "version": [1, 0, 0] }
              ]
            }
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
    }

    @Test
    fun `imports mcpack behavior and resource packs from root and wrapped folder ignoring __MACOSX`() = runTest {
        val serversRoot = tempFolder.newFolder("servers")
        val serverDir = File(serversRoot, "srv-1").apply { mkdirs() }
        val importer = ContentPackImporter(
            posixOps = JvmPosixOps(),
            ioDispatcher = Dispatchers.Unconfined,
        )

        // 1. Root behavior pack (script module)
        val bpArchive = writeZipFile(
            "my_scripts.mcpack",
            mapOf(
                "manifest.json" to manifestJson("§aCool Scripts", "script"),
                "scripts/main.js" to "console.log('hi');".toByteArray(),
            ),
        )
        val bpRes = importer.importArchive(bpArchive, "my_scripts.mcpack", "srv-1", serverDir)
        assertTrue(bpRes.isSuccess)
        val bpItem = bpRes.getOrThrow().items.single()
        assertEquals(ImportedContentType.BEHAVIOR_PACK, bpItem.type)
        assertEquals("behavior_packs/Cool Scripts", bpItem.destinationPath)
        assertTrue(File(serverDir, "behavior_packs/Cool Scripts/scripts/main.js").isFile)

        // 2. Wrapped resource pack with __MACOSX junk folder
        val rpArchive = writeZipFile(
            "textures.mcpack",
            mapOf(
                "WrappedRP/manifest.json" to manifestJson("HD Textures", "resources"),
                "WrappedRP/textures/ui.png" to byteArrayOf(1, 2, 3),
                "__MACOSX/WrappedRP/._manifest.json" to byteArrayOf(0, 1),
            ),
        )
        val rpRes = importer.importArchive(rpArchive, "textures.mcpack", "srv-1", serverDir)
        assertTrue(rpRes.isSuccess)
        val rpItem = rpRes.getOrThrow().items.single()
        assertEquals(ImportedContentType.RESOURCE_PACK, rpItem.type)
        assertEquals("resource_packs/HD Textures", rpItem.destinationPath)
        assertTrue(File(serverDir, "resource_packs/HD Textures/textures/ui.png").isFile)

        // Staging dirs cleaned up
        assertTrue(serversRoot.listFiles()?.none { it.name.startsWith(".import-") } == true)
    }

    @Test
    fun `imports mcaddon with both nested mcpack archives and multi-folder packs`() = runTest {
        val serversRoot = tempFolder.newFolder("servers-addon")
        val serverDir = File(serversRoot, "srv-addon").apply { mkdirs() }
        val importer = ContentPackImporter(
            posixOps = JvmPosixOps(),
            ioDispatcher = Dispatchers.Unconfined,
        )

        val nestedBpBytes = createZipBytes(
            mapOf(
                "manifest.json" to manifestJson("Nested BP", "data"),
                "functions/tick.mcfunction" to "say hi\n".toByteArray(),
            ),
        )
        val addonArchive = writeZipFile(
            "combo.mcaddon",
            mapOf(
                "pack_bp.mcpack" to nestedBpBytes,
                "FolderRP/manifest.json" to manifestJson("Folder RP", "resources"),
                "FolderRP/texts/en_US.lang" to "tile.stone.name=Rock\n".toByteArray(),
            ),
        )

        val res = importer.importArchive(addonArchive, "combo.mcaddon", "srv-addon", serverDir)
        assertTrue(res.isSuccess)
        val imported = res.getOrThrow()
        assertEquals(2, imported.items.size)
        assertEquals(1, imported.behaviorPackCount)
        assertEquals(1, imported.resourcePackCount)
        assertTrue(File(serverDir, "behavior_packs/Nested BP/functions/tick.mcfunction").isFile)
        assertTrue(File(serverDir, "resource_packs/Folder RP/texts/en_US.lang").isFile)
        assertTrue(serversRoot.listFiles()?.none { it.name.startsWith(".import-") } == true)
    }

    @Test
    fun `imports mcworld with level_dat when stopped and rejects while server is active or live-locked`() = runTest {
        val serversRoot = tempFolder.newFolder("servers-world")
        val serverDir = File(serversRoot, "srv-w").apply { mkdirs() }
        var serverRunning = true

        val importer = ContentPackImporter(
            posixOps = JvmPosixOps(),
            isServerActive = { id -> serverRunning && id == "srv-w" },
            isLiveLockedPath = { id, rel ->
                serverRunning && id == "srv-w" && rel.contains("/db")
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val worldArchive = writeZipFile(
            "survival.mcworld",
            mapOf(
                "level.dat" to byteArrayOf(10, 20, 30),
                "levelname.txt" to "§bSky Block: Arena!".toByteArray(),
                "db/CURRENT" to "MANIFEST-000001\n".toByteArray(),
            ),
        )

        // Rejected while running
        val blockedRes = importer.importArchive(worldArchive, "survival.mcworld", "srv-w", serverDir)
        assertTrue(blockedRes.isFailure)
        assertTrue(blockedRes.exceptionOrNull() is SecurityException)
        assertFalse(File(serverDir, "worlds/Sky Block_ Arena_").exists())

        // Allowed once stopped
        serverRunning = false
        val okRes = importer.importArchive(worldArchive, "survival.mcworld", "srv-w", serverDir)
        assertTrue(okRes.isSuccess)
        val item = okRes.getOrThrow().items.single()
        assertEquals(ImportedContentType.WORLD, item.type)
        assertTrue(File(serverDir, "${item.destinationPath}/level.dat").isFile)
        assertTrue(File(serverDir, "${item.destinationPath}/db/CURRENT").isFile)

        // Missing level.dat rejected
        val invalidWorld = writeZipFile("bad.mcworld", mapOf("readme.txt" to "no level".toByteArray()))
        val badRes = importer.importArchive(invalidWorld, "bad.mcworld", "srv-w", serverDir)
        assertTrue(badRes.isFailure)
    }

    @Test
    fun `rejects Zip Slip and symlinks inside imported archives without mutating serverDir`() = runTest {
        val serversRoot = tempFolder.newFolder("servers-sec")
        val serverDir = File(serversRoot, "srv-sec").apply { mkdirs() }
        val importer = ContentPackImporter(
            posixOps = JvmPosixOps(),
            ioDispatcher = Dispatchers.Unconfined,
        )

        val zipSlipPack = writeZipFile(
            "evil.mcpack",
            mapOf(
                "manifest.json" to manifestJson("Evil", "data"),
                "../escaped.txt" to "pwned".toByteArray(),
            ),
        )
        val slipRes = importer.importArchive(zipSlipPack, "evil.mcpack", "srv-sec", serverDir)
        assertTrue(slipRes.isFailure)
        assertTrue(slipRes.exceptionOrNull() is ArchiveSecurityException)
        assertFalse(File(serversRoot, "escaped.txt").exists())
        assertFalse(File(serverDir, "behavior_packs/Evil").exists())

        val symlinkPack = writeZipFile(
            "symlink.mcpack",
            entries = mapOf(
                "manifest.json" to manifestJson("Sym", "resources"),
                "link.txt" to "/etc/passwd".toByteArray(),
            ),
            symlinkEntries = setOf("link.txt"),
        )
        val symRes = importer.importArchive(symlinkPack, "symlink.mcpack", "srv-sec", serverDir)
        assertTrue(symRes.isFailure)
        assertTrue(symRes.exceptionOrNull() is ArchiveSecurityException)
        assertFalse(File(serverDir, "resource_packs/Sym").exists())

        // Zero temp staging folders left behind
        assertTrue(serversRoot.listFiles()?.none { it.name.startsWith(".import-") } == true)
    }

    @Test
    fun `imports mcpack with UTF-8 BOM, JSONC comments, trailing comma, and en_US lang pack name`() = runTest {
        val serversRoot = tempFolder.newFolder("servers-jsonc")
        val serverDir = File(serversRoot, "srv-jsonc").apply { mkdirs() }
        val importer = ContentPackImporter(
            posixOps = JvmPosixOps(),
            ioDispatcher = Dispatchers.Unconfined,
        )

        val jsoncManifest = ("\uFEFF{\n" +
            "  // Single-line comment with url https://example.com\n" +
            "  \"format_version\": 2,\n" +
            "  /* Multi-line\n" +
            "     block comment */\n" +
            "  \"header\": {\n" +
            "    \"name\": \"pack.name\",\n" +
            "    \"description\": \"pack.description\",\n" +
            "    \"uuid\": \"55555555-5555-5555-5555-555555555555\",\n" +
            "    \"version\": [1, 4, 0],\n" +
            "  },\n" +
            "  \"modules\": [\n" +
            "    { \"type\": \"data\", \"uuid\": \"66666666-6666-6666-6666-666666666666\", \"version\": [1, 4, 0], },\n" +
            "  ],\n" +
            "}\n").toByteArray(StandardCharsets.UTF_8)

        val langBytes = ("pack.name=§l§6Dragon §rQuests##comment\n" +
            "pack.description=Adds dragons\n").toByteArray(StandardCharsets.UTF_8)

        val mcpack = writeZipFile(
            "dragon_quests.mcpack",
            mapOf(
                "manifest.json" to jsoncManifest,
                "texts/en_US.lang" to langBytes,
                "functions/init.mcfunction" to "say dragons\n".toByteArray(),
            ),
        )

        val res = importer.importArchive(mcpack, "dragon_quests.mcpack", "srv-jsonc", serverDir)
        assertTrue("Expected JSONC+BOM+lang import to succeed: ${res.exceptionOrNull()}", res.isSuccess)
        val item = res.getOrThrow().items.single()
        assertEquals(ImportedContentType.BEHAVIOR_PACK, item.type)
        assertEquals("Dragon Quests", item.displayName)
        assertEquals("behavior_packs/Dragon Quests", item.destinationPath)
        assertEquals("55555555-5555-5555-5555-555555555555", item.uuid)
        assertTrue(File(serverDir, "behavior_packs/Dragon Quests/functions/init.mcfunction").isFile)
    }
}
