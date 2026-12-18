package com.ishikawamodz.bedrockhost.bds

import com.ishikawamodz.bedrockhost.runtime.ServerConfigPatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ServerPropertiesStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `losslessly round-trips comments, blank lines, unknown keys, and ordering`() {
        val original = """
            # Minecraft Bedrock Server Properties
            # Keep custom comments intact

            server-name=Dedicated Server
            gamemode=survival

            # Custom plugin/experimental key
            custom-experimental-flag=true
            max-threads=8
        """.trimIndent() + "\n"

        val parsed = ServerPropertiesStore.parse(original)
        assertEquals(original, parsed.serialize())
        assertEquals("Dedicated Server", parsed["server-name"])
        assertEquals("true", parsed["custom-experimental-flag"])

        val edited = parsed
            .withProperty("gamemode", "creative")
            .withProperty("transport", "nethernet")
        val serialized = edited.serialize()
        assertTrue(serialized.contains("# Keep custom comments intact"))
        assertTrue(serialized.contains("custom-experimental-flag=true"))
        assertTrue(serialized.contains("gamemode=creative"))
        assertTrue(serialized.contains("transport=nethernet"))

        val removed = edited.withoutProperty("custom-experimental-flag")
        assertNull(removed["custom-experimental-flag"])
    }

    @Test
    fun `Vanilla-Safe optimizations return exact diffs and write atomically`() {
        val raw = """
            server-name=Alpha SMP
            compression-algorithm=zlib
            compression-threshold=1
            max-threads=8
            content-log-file-enabled=true
        """.trimIndent() + "\n"

        val propsFile = tempFolder.newFile("server.properties").apply { writeText(raw) }
        val doc = ServerPropertiesStore.readFile(propsFile)

        val preview = ServerPropertiesStore.previewVanillaSafeOptimizations(doc, cpuCores = 8)
        assertEquals(4, preview.size)
        assertEquals(
            PropertyDiffEntry("compression-algorithm", "zlib", "snappy"),
            preview[0],
        )
        assertEquals(
            PropertyDiffEntry("compression-threshold", "1", "256"),
            preview[1],
        )
        assertEquals(
            PropertyDiffEntry("max-threads", "8", "4"),
            preview[2],
        )
        assertEquals(
            PropertyDiffEntry("content-log-file-enabled", "true", "false"),
            preview[3],
        )

        val applied = ServerPropertiesStore.applyVanillaSafeOptimizationsToFile(propsFile, cpuCores = 8)
        assertEquals(preview, applied)

        // Second pass produces zero diffs (idempotent)
        val secondPass = ServerPropertiesStore.applyVanillaSafeOptimizationsToFile(propsFile, cpuCores = 8)
        assertTrue(secondPass.isEmpty())

        // applyConfigPatch updates target file cleanly
        val patchResult = ServerPropertiesStore.applyConfigPatch(
            propsFile.parentFile!!.absolutePath,
            ServerConfigPatch(mapOf("server-port" to "19134")),
        )
        assertTrue(patchResult.isSuccess)
        assertEquals("19134", ServerPropertiesStore.readFile(propsFile)["server-port"])
    }

    @Test
    fun `parse treats whitespace-before-equals lines as CommentOrBlank instead of blank keys`() {
        val raw = "   =foo\n=bar\nserver-name=Alpha\n"
        val doc = ServerPropertiesStore.parse(raw)
        val entryKeys = doc.lines.filterIsInstance<PropertyLine.Entry>().map { it.key }
        assertEquals(listOf("server-name"), entryKeys)
        assertEquals(raw, doc.serialize())
    }

    @Test
    fun `gameplayPresetOverrides and previewGameplayPreset produce exact Survival, Creative, and Light diffs`() {
        val baseDoc = ServerPropertiesStore.parse(
            """
            server-name=Test
            gamemode=adventure
            difficulty=hard
            allow-cheats=true
            view-distance=32
            tick-distance=8
            max-players=20
            compression-algorithm=zlib
            compression-threshold=1
            content-log-file-enabled=true
            """.trimIndent() + "\n",
        )

        val survivalDiffs = ServerPropertiesStore.previewGameplayPreset(baseDoc, GameplayQuickPreset.SURVIVAL)
        assertEquals(
            listOf(
                PropertyDiffEntry("gamemode", "adventure", "survival"),
                PropertyDiffEntry("difficulty", "hard", "normal"),
                PropertyDiffEntry("allow-cheats", "true", "false"),
            ),
            survivalDiffs,
        )

        val creativeDiffs = ServerPropertiesStore.previewGameplayPreset(baseDoc, GameplayQuickPreset.CREATIVE)
        assertEquals(
            listOf(
                PropertyDiffEntry("gamemode", "adventure", "creative"),
                PropertyDiffEntry("difficulty", "hard", "peaceful"),
            ),
            creativeDiffs,
        )
        assertEquals(
            mapOf(
                "gamemode" to "creative",
                "difficulty" to "peaceful",
                "allow-cheats" to "true",
            ),
            ServerPropertiesStore.gameplayPresetOverrides(GameplayQuickPreset.CREATIVE),
        )

        val lightDiffs = ServerPropertiesStore.previewGameplayPreset(baseDoc, GameplayQuickPreset.LIGHT)
        assertEquals(
            listOf(
                PropertyDiffEntry("view-distance", "32", "12"),
                PropertyDiffEntry("tick-distance", "8", "4"),
                PropertyDiffEntry("max-players", "20", "6"),
                PropertyDiffEntry("compression-algorithm", "zlib", "snappy"),
                PropertyDiffEntry("compression-threshold", "1", "256"),
                PropertyDiffEntry("content-log-file-enabled", "true", "false"),
            ),
            lightDiffs,
        )
    }

    @Test
    fun `writeAtomicWithBackup preserves prior content in server properties bak before replacing`() {
        val dir = tempFolder.newFolder("props-backup")
        val propsFile = File(dir, "server.properties")
        val backupFile = File(dir, "server.properties.bak")

        val v1 = "# Header v1\nserver-name=First\ngamemode=survival\n"
        ServerPropertiesStore.writeAtomicWithBackup(propsFile, ServerPropertiesStore.parse(v1))
        assertEquals(v1, propsFile.readText())
        assertTrue("No .bak created when file did not previously exist", !backupFile.exists())

        val v2 = "# Header v1\nserver-name=Second\ngamemode=creative\n"
        ServerPropertiesStore.writeAtomicWithBackup(propsFile, ServerPropertiesStore.parse(v2))
        assertEquals(v2, propsFile.readText())
        assertTrue(backupFile.isFile)
        assertEquals(v1, backupFile.readText())

        val v3 = "# Header v1\nserver-name=Third\ngamemode=survival\n"
        ServerPropertiesStore.writeAtomicWithBackup(propsFile, ServerPropertiesStore.parse(v3))
        assertEquals(v3, propsFile.readText())
        assertEquals(v2, backupFile.readText())
    }

    @Test
    fun `smartMaxThreads and Vanilla-Safe recommendations scale cleanly for PRoot vs Root Chroot`() {
        // PRoot: (cores / 2).coerceIn(1, 4)
        assertEquals(1, ServerPropertiesStore.smartMaxThreads(1, isRootChroot = false))
        assertEquals(2, ServerPropertiesStore.smartMaxThreads(4, isRootChroot = false))
        assertEquals(4, ServerPropertiesStore.smartMaxThreads(8, isRootChroot = false))
        assertEquals(4, ServerPropertiesStore.smartMaxThreads(12, isRootChroot = false))

        // Root Chroot: (cores - 2).coerceIn(2, 6)
        assertEquals(2, ServerPropertiesStore.smartMaxThreads(2, isRootChroot = true))
        assertEquals(2, ServerPropertiesStore.smartMaxThreads(4, isRootChroot = true))
        assertEquals(6, ServerPropertiesStore.smartMaxThreads(8, isRootChroot = true))
        assertEquals(6, ServerPropertiesStore.smartMaxThreads(12, isRootChroot = true))

        val doc = ServerPropertiesStore.parse("max-threads=8\ncompression-algorithm=zlib\n")
        val prootDiffs = ServerPropertiesStore.previewVanillaSafeOptimizations(doc, cpuCores = 8, isRootChroot = false)
        assertEquals("4", prootDiffs.first { it.key == "max-threads" }.newValue)

        val rootChrootDiffs = ServerPropertiesStore.previewVanillaSafeOptimizations(doc, cpuCores = 8, isRootChroot = true)
        assertEquals("6", rootChrootDiffs.first { it.key == "max-threads" }.newValue)

        val (updated, _) = ServerPropertiesStore.applyVanillaSafeOptimizations(doc, cpuCores = 8, isRootChroot = true)
        assertEquals("6", updated["max-threads"])
    }
}
