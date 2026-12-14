package com.ishikawamodz.bedrockhost.storage

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets

class BedrockPackManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `stripJsonCommentsAndBom preserves URLs inside strings while stripping BOM and comments`() {
        val raw = "\uFEFF{\n" +
            "  // leading line comment\n" +
            "  \"url\": \"https://example.com/packs/*not-a-comment*/\",\n" +
            "  /* block comment\n" +
            "     spanning lines */\n" +
            "  \"name\": \"Test // Pack\",\n" +
            "}\n"

        val cleaned = BedrockPackManager.stripJsonCommentsAndBom(raw)
        assertFalse(cleaned.startsWith('\uFEFF'))
        assertTrue(cleaned.contains("\"https://example.com/packs/*not-a-comment*/\""))
        assertTrue(cleaned.contains("\"Test // Pack\""))
        assertFalse(cleaned.contains("leading line comment"))
        assertFalse(cleaned.contains("spanning lines"))
    }

    @Test
    fun `parses format_version 2 and 3 manifests, resolves en_US lang stripping section codes, strictly uses header uuid, writes BOM-free world JSON, and protects stock packs`() =
        runTest {
            val serversRoot = tempFolder.newFolder("servers")
            val srv = File(serversRoot, "srv-1").apply { mkdirs() }
            File(srv, "server.properties").writeText("level-name=Survival World\n")
            val worldDir = File(srv, "worlds/Survival World").apply { mkdirs() }

            // 1. Custom Behavior Pack (format_version 2, JSONC comments + UTF-8 BOM + en_US.lang + distinct module UUID)
            val bpDir = File(srv, "behavior_packs/my_custom_bp").apply { mkdirs() }
            File(bpDir, "manifest.json").writeText(
                "\uFEFF{\n" +
                    "  // Behavior pack manifest\n" +
                    "  \"format_version\": 2,\n" +
                    "  \"header\": {\n" +
                    "    \"name\": \"pack.name\",\n" +
                    "    \"description\": \"pack.description\",\n" +
                    "    \"uuid\": \"11111111-1111-1111-1111-111111111111\",\n" +
                    "    \"version\": [1, 2, 0],\n" +
                    "  },\n" +
                    "  /* Module has a different UUID that must NEVER be written as pack_id */\n" +
                    "  \"modules\": [\n" +
                    "    { \"type\": \"data\", \"uuid\": \"99999999-9999-9999-9999-999999999999\", \"version\": [1, 2, 0] }\n" +
                    "  ]\n" +
                    "}\n",
                StandardCharsets.UTF_8,
            )
            File(bpDir, "texts").apply { mkdirs() }
            File(bpDir, "texts/en_US.lang").writeText(
                "pack.name=§l§bSuper §rAddon\n" +
                    "pack.description=§7Adds custom §aquests##inline comment\n",
                StandardCharsets.UTF_8,
            )

            // 2. Development Resource Pack (format_version 3 SemVer string "2.3.4")
            val devRpDir = File(srv, "development_resource_packs/v3_shaders").apply { mkdirs() }
            File(devRpDir, "manifest.json").writeText(
                """
                {
                  "format_version": 3,
                  "header": {
                    "name": "§eV3 Shaders",
                    "description": "See https://shaders.example.com",
                    "uuid": "22222222-2222-2222-2222-222222222222",
                    "version": "2.3.4"
                  },
                  "modules": [
                    { "type": "resources", "uuid": "88888888-8888-8888-8888-888888888888", "version": "2.3.4" }
                  ]
                }
                """.trimIndent(),
                StandardCharsets.UTF_8,
            )

            // 3. Invalid pack missing header.uuid (only has modules[].uuid -> must NOT be used)
            val invalidDir = File(srv, "behavior_packs/missing_header_uuid").apply { mkdirs() }
            File(invalidDir, "manifest.json").writeText(
                """
                {
                  "format_version": 2,
                  "header": { "name": "Broken", "version": [1, 0, 0] },
                  "modules": [{ "type": "data", "uuid": "77777777-7777-7777-7777-777777777777" }]
                }
                """.trimIndent(),
            )

            // 4. Stock pack
            val stockDir = File(srv, "behavior_packs/vanilla_1.26.70").apply { mkdirs() }
            File(stockDir, "manifest.json").writeText(
                """
                {
                  "format_version": 2,
                  "header": {
                    "name": "Vanilla",
                    "uuid": "33333333-3333-3333-3333-333333333333",
                    "version": [1, 26, 70]
                  },
                  "modules": [{ "type": "data", "uuid": "44444444-4444-4444-4444-444444444444" }]
                }
                """.trimIndent(),
            )

            // Pre-seed world_behavior_packs.json with BOM + duplicate entries to test deduplication
            File(worldDir, "world_behavior_packs.json").writeText(
                "\uFEFF[\n" +
                    "  {\"pack_id\": \"11111111-1111-1111-1111-111111111111\", \"version\": [1, 2, 0]},\n" +
                    "  {\"pack_id\": \"11111111-1111-1111-1111-111111111111\", \"version\": [1, 2, 0]}\n" +
                    "]\n",
                StandardCharsets.UTF_8,
            )

            val guard = ServerPathGuard(serversRootDir = serversRoot)
            val manager = BedrockPackManager(pathGuard = guard, ioDispatcher = Dispatchers.Unconfined)

            val inventory = manager.listInstalledPacks("srv-1").getOrThrow()
            assertEquals("Survival World", inventory.activeWorldName)
            assertEquals("Survival World", inventory.targetWorldName)
            assertEquals(3, inventory.packs.size) // invalid pack omitted

            val bp = inventory.packs.first { it.folderName == "my_custom_bp" }
            assertEquals("Super Addon", bp.name)
            assertEquals("Adds custom quests", bp.description)
            assertEquals("11111111-1111-1111-1111-111111111111", bp.uuid)
            assertEquals(listOf(1, 2, 0), bp.version)
            assertTrue(bp.isEnabledInTargetWorld)
            assertFalse(bp.isStockPack)
            assertFalse(bp.isDevelopmentPack)

            val rp = inventory.packs.first { it.folderName == "v3_shaders" }
            assertEquals("V3 Shaders", rp.name)
            assertEquals("See https://shaders.example.com", rp.description)
            assertEquals("22222222-2222-2222-2222-222222222222", rp.uuid)
            assertEquals(listOf(2, 3, 4), rp.version)
            assertTrue(rp.isDevelopmentPack)
            assertFalse(rp.isEnabledInTargetWorld)

            val stock = inventory.packs.first { it.folderName == "vanilla_1.26.70" }
            assertTrue(stock.isStockPack)

            // Enable V3 resource pack and verify BOM-free JSON with exact header.uuid & [2, 3, 4]
            manager.setPackEnabled("srv-1", "Survival World", rp, enabled = true).getOrThrow()
            val rpJsonFile = File(worldDir, "world_resource_packs.json")
            val rawRpBytes = rpJsonFile.readBytes()
            assertFalse(
                "Output JSON must not start with UTF-8 BOM",
                rawRpBytes.size >= 3 &&
                    rawRpBytes[0] == 0xEF.toByte() &&
                    rawRpBytes[1] == 0xBB.toByte() &&
                    rawRpBytes[2] == 0xBF.toByte(),
            )
            val rpRefs = manager.readWorldPackReferences(rpJsonFile)
            assertEquals(1, rpRefs.size)
            assertEquals("22222222-2222-2222-2222-222222222222", rpRefs[0].packId)
            assertEquals(listOf(2, 3, 4), rpRefs[0].version)

            // Re-enabling BP deduplicates existing duplicate entries
            manager.setPackEnabled("srv-1", "Survival World", bp, enabled = true).getOrThrow()
            val bpRefs = manager.readWorldPackReferences(File(worldDir, "world_behavior_packs.json"))
            assertEquals(1, bpRefs.size)
            assertEquals("11111111-1111-1111-1111-111111111111", bpRefs[0].packId)

            // Deleting stock pack is strictly rejected
            assertTrue(manager.deleteCustomPack("srv-1", stock, isServerRunning = false).isFailure)
            assertTrue(stockDir.isDirectory)

            // Deleting custom pack while running is rejected
            assertTrue(manager.deleteCustomPack("srv-1", bp, isServerRunning = true).isFailure)
            assertTrue(bpDir.isDirectory)

            // Deleting custom pack while stopped removes folder AND strips pack_id from world JSON
            manager.deleteCustomPack("srv-1", bp, isServerRunning = false).getOrThrow()
            assertFalse(bpDir.exists())
            val bpRefsAfterDelete = manager.readWorldPackReferences(File(worldDir, "world_behavior_packs.json"))
            assertTrue(bpRefsAfterDelete.isEmpty())
        }
}
