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
}
