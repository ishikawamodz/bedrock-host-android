package com.ishikawamodz.bedrockhost.bds

import com.ishikawamodz.bedrockhost.runtime.ArchiveSecurityException
import com.ishikawamodz.bedrockhost.runtime.JvmPosixOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream

class BdsVersionManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun buildZip(file: File, entries: List<Pair<String, ByteArray>>): File {
        ZipArchiveOutputStream(FileOutputStream(file)).use { zos ->
            for ((name, data) in entries) {
                val entry = ZipArchiveEntry(name)
                entry.size = data.size.toLong()
                entry.unixMode = if (name == "bedrock_server") 493 else 420
                zos.putArchiveEntry(entry)
                if (!name.endsWith("/")) {
                    zos.write(data)
                }
                zos.closeArchiveEntry()
            }
        }
        return file
    }

    @Test
    fun `BdsVersion parses legacy 1_26_x, 1_27_x, and 26_60+ schemes cleanly`() {
        val v121 = BdsVersion.parse("1.21.90.3")
        val v126 = BdsVersion.parse("1.26.70.3")
        val v127 = BdsVersion.parse("1.27.0.22")
        val v2660 = BdsVersion.parse("26.60")
        val v2670 = BdsVersion.parse("26.70.1")

        assertFalse(v121.isNetherNetDefault)
        assertTrue(v126.isNetherNetDefault)
        assertTrue(v127.isNetherNetDefault)
        assertTrue(v2660.isNetherNetDefault)
        assertTrue(v2670.isNetherNetDefault)
        assertTrue(v2670 > v2660)
        assertTrue(v127 > v126)
        assertEquals(
            "1.26.70.3",
            BdsVersion.parseFromUrl(
                "https://www.minecraft.net/bedrockdedicatedserver/bin-linux/bedrock-server-1.26.70.3.zip",
            )?.raw,
        )
    }

    @Test
    fun `parses official Mojang download links and Bedrock-OSS versions catalog`() = runTest {
        val mojangJson = """
            {
              "result": {
                "links": [
                  {"downloadType": "serverBedrockWindows", "downloadUrl": "https://www.minecraft.net/bedrockdedicatedserver/bin-win/bedrock-server-1.26.70.3.zip"},
                  {"downloadType": "serverBedrockLinux", "downloadUrl": "https://www.minecraft.net/bedrockdedicatedserver/bin-linux/bedrock-server-1.26.70.3.zip"},
                  {"downloadType": "serverBedrockPreviewLinux", "downloadUrl": "https://www.minecraft.net/bedrockdedicatedserver/bin-linux-preview/bedrock-server-1.27.0.22.zip"}
                ]
              }
            }
        """.trimIndent()

        val ossJson = """
            {
              "cdn_root": "https://www.minecraft.net/bedrockdedicatedserver",
              "linux": {
                "stable": "1.26.70.3",
                "preview": "1.27.0.22",
                "versions": ["1.26.66.1", "1.26.70.3", "26.60"],
                "preview_versions": ["1.27.0.20", "1.27.0.22"]
              }
            }
        """.trimIndent()

        val manager = BdsVersionManager(
            httpClient = object : BdsHttpClient {
                override suspend fun fetchText(url: String): String = when (url) {
                    BdsVersionManager.MOJANG_LINKS_URL -> mojangJson
                    BdsVersionManager.BEDROCK_OSS_VERSIONS_URL -> ossJson
                    else -> error("Unexpected url $url")
                }

                override suspend fun downloadToFile(
                    url: String,
                    destinationFile: File,
                    onProgress: ((Long, Long?) -> Unit)?,
                ) = Unit
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val catalog = manager.fetchCatalog().getOrThrow()
        assertEquals("1.26.70.3", catalog.latestStable?.version)
        assertEquals("1.27.0.22", catalog.latestPreview?.version)
        assertTrue(catalog.stableVersions.any { it.version == "26.60" })
        assertEquals("26.60", catalog.stableVersions.first().version)
    }

    @Test
    fun `OkHttpBdsHttpClient sends Akamai headers and retries over HTTP1 on HTTP2 stream reset`() = runTest {
        val observedProtocols = mutableListOf<List<okhttp3.Protocol>>()
        val baseClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                assertEquals(OkHttpBdsHttpClient.CUSTOM_USER_AGENT, req.header("User-Agent"))
                assertEquals(OkHttpBdsHttpClient.ACCEPT_LANGUAGE, req.header("Accept-Language"))
                if (observedProtocols.isEmpty()) {
                    observedProtocols += listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1)
                    throw okhttp3.internal.http2.StreamResetException(
                        okhttp3.internal.http2.ErrorCode.PROTOCOL_ERROR,
                    )
                }
                observedProtocols += listOf(okhttp3.Protocol.HTTP_1_1)
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        with(okhttp3.ResponseBody) { "ok-over-http1".toResponseBody(null) },
                    )
                    .build()
            }
            .build()

        val okHttp = OkHttpBdsHttpClient(baseClient, ioDispatcher = Dispatchers.Unconfined)
        val body = okHttp.fetchText(
            "https://www.minecraft.net/bedrockdedicatedserver/bin-linux/bedrock-server-1.26.70.3.zip",
        )
        assertEquals("ok-over-http1", body)
        assertEquals(2, observedProtocols.size)
        assertEquals(listOf(okhttp3.Protocol.HTTP_1_1), observedProtocols[1])
        assertTrue(okHttp.isHttp2StreamReset(java.io.IOException("stream was reset: PROTOCOL_ERROR")))
        assertFalse(okHttp.isHttp2StreamReset(java.io.IOException("timeout")))
    }

    @Test
    fun `safe in-place upgrade snapshots worlds, wipes box64_cache, chmods 0755, and preserves user data`() =
        runTest {
            val serverDir = tempFolder.newFolder("server-live")
            val box64CacheDir = tempFolder.newFolder("box64_cache")
            File(box64CacheDir, "old.cache").writeText("stale")

            // Pre-existing user data that MUST be preserved verbatim
            File(serverDir, "bedrock_server").writeText("old-binary")
            File(serverDir, "stale_engine_lib.so").writeText("old-so")
            File(serverDir, "worlds/MyWorld/db").mkdirs()
            File(serverDir, "worlds/MyWorld/db/CURRENT").writeText("MANIFEST-0001")
            File(serverDir, "config/default").mkdirs()
            File(serverDir, "config/default/permissions.json").writeText("custom-config")
            File(serverDir, "keys").mkdirs()
            File(serverDir, "keys/nethernet.key").writeText("secret-key")
            File(serverDir, "server.properties").writeText("server-name=Preserved World\n")
            File(serverDir, "allowlist.json").writeText("[{\"name\":\"Steve\"}]")
            File(serverDir, "permissions.json").writeText("[{\"permission\":\"operator\"}]")
            File(serverDir, "behavior_packs/custom_bp").mkdirs()
            File(serverDir, "behavior_packs/custom_bp/manifest.json").writeText("custom-bp")
            File(serverDir, "resource_packs/custom_rp").mkdirs()
            File(serverDir, "resource_packs/custom_rp/manifest.json").writeText("custom-rp")

            val newZip = buildZip(
                tempFolder.newFile("bds-new.zip"),
                listOf(
                    "bedrock_server" to "new-x86_64-binary".toByteArray(),
                    "definitions/" to ByteArray(0),
                    "definitions/item.json" to "{\"new\":true}".toByteArray(),
                    // Even if the zip includes default server.properties/allowlist/worlds/packs, upgrade must preserve user ones
                    "server.properties" to "server-name=OVERWRITTEN\n".toByteArray(),
                    "allowlist.json" to "[]".toByteArray(),
                    "permissions.json" to "[]".toByteArray(),
                    "behavior_packs/vanilla/manifest.json" to "stock".toByteArray(),
                ),
            )

            val posix = JvmPosixOps()
            val manager = BdsVersionManager(
                httpClient = object : BdsHttpClient {
                    override suspend fun fetchText(url: String) = ""
                    override suspend fun downloadToFile(
                        url: String,
                        destinationFile: File,
                        onProgress: ((Long, Long?) -> Unit)?,
                    ) {
                        newZip.copyTo(destinationFile, overwrite = true)
                    }
                },
                posixOps = posix,
                nowEpochMs = { 1_765_000_000_000L },
                ioDispatcher = Dispatchers.Unconfined,
            )

            val result = manager.installOrUpgrade(
                downloadUrl = "https://www.minecraft.net/bedrockdedicatedserver/bin-linux/bedrock-server-1.26.70.3.zip",
                serverDir = serverDir,
                box64CacheDir = box64CacheDir,
            ).getOrThrow()

            // New engine updated
            assertEquals("new-x86_64-binary", File(serverDir, "bedrock_server").readText())
            assertTrue(File(serverDir, "definitions/item.json").isFile)
            assertFalse("Stale engine files outside preserved set must be replaced", File(serverDir, "stale_engine_lib.so").exists())
            assertEquals(
                493, // 0755
                posix.chmodCalls.last { it.path == File(serverDir, "bedrock_server").absolutePath }.mode,
            )

            // Box64 cache wiped
            assertEquals(1, result.wipedBox64CacheFiles)
            assertTrue(box64CacheDir.listFiles().orEmpty().isEmpty())

            // Worlds pre-upgrade backup zip created & valid
            val backupZip = result.backupArchive
            assertNotNull(backupZip)
            assertTrue(backupZip!!.isFile && backupZip.name.startsWith("pre-upgrade-"))
            ZipFile.builder().setFile(backupZip).get().use { zf ->
                assertNotNull(zf.getEntry("worlds/MyWorld/db/CURRENT"))
            }

            // All user data strictly preserved
            assertEquals("MANIFEST-0001", File(serverDir, "worlds/MyWorld/db/CURRENT").readText())
            assertEquals("custom-config", File(serverDir, "config/default/permissions.json").readText())
            assertEquals("secret-key", File(serverDir, "keys/nethernet.key").readText())
            assertEquals("server-name=Preserved World\n", File(serverDir, "server.properties").readText())
            assertEquals("[{\"name\":\"Steve\"}]", File(serverDir, "allowlist.json").readText())
            assertEquals("[{\"permission\":\"operator\"}]", File(serverDir, "permissions.json").readText())
            assertEquals("custom-bp", File(serverDir, "behavior_packs/custom_bp/manifest.json").readText())
            assertEquals("custom-rp", File(serverDir, "resource_packs/custom_rp/manifest.json").readText())
        }

    @Test
    fun `installOrUpgrade rejects Zip Slip BDS archive without altering existing server directory`() =
        runTest {
            val serverDir = tempFolder.newFolder("server-safe")
            File(serverDir, "server.properties").writeText("server-name=Safe\n")
            val evilZip = buildZip(
                tempFolder.newFile("evil-bds.zip"),
                listOf("../escape.sh" to "pwned".toByteArray()),
            )
            val manager = BdsVersionManager(
                httpClient = object : BdsHttpClient {
                    override suspend fun fetchText(url: String) = ""
                    override suspend fun downloadToFile(
                        url: String,
                        destinationFile: File,
                        onProgress: ((Long, Long?) -> Unit)?,
                    ) {
                        evilZip.copyTo(destinationFile, overwrite = true)
                    }
                },
                ioDispatcher = Dispatchers.Unconfined,
            )

            val res = manager.installOrUpgrade(
                downloadUrl = "https://www.minecraft.net/bedrockdedicatedserver/bin-linux/bedrock-server-1.26.70.3.zip",
                serverDir = serverDir,
                box64CacheDir = tempFolder.newFolder("empty-cache"),
            )
            assertTrue(res.isFailure)
            assertTrue(res.exceptionOrNull() is ArchiveSecurityException)
            assertEquals("server-name=Safe\n", File(serverDir, "server.properties").readText())
        }

    @Test
    fun `installOrUpgrade fails closed before modifying serverDir when bedrock_server is missing, preserves dev packs and merges stock subpacks, and syncs fresh ports`() =
        runTest {
            // 1. Missing bedrock_server fails before backing up or modifying existing serverDir
            val existingDir = tempFolder.newFolder("srv-existing")
            val worldsDb = File(existingDir, "worlds/World1/db").apply { mkdirs() }
            File(worldsDb, "CURRENT").writeText("KEEP")
            File(existingDir, "bedrock_server").writeText("old-binary")
            File(existingDir, "server.properties").writeText("server-name=Existing\n")
            File(existingDir, "development_behavior_packs/dev_bp").apply { mkdirs() }
            File(existingDir, "development_behavior_packs/dev_bp/manifest.json").writeText("dev-bp")
            File(existingDir, "development_resource_packs/dev_rp").apply { mkdirs() }
            File(existingDir, "development_resource_packs/dev_rp/manifest.json").writeText("dev-rp")
            File(existingDir, "behavior_packs/vanilla").apply { mkdirs() }
            File(existingDir, "behavior_packs/vanilla/manifest.json").writeText("old-vanilla")
            File(existingDir, "behavior_packs/custom_bp").apply { mkdirs() }
            File(existingDir, "behavior_packs/custom_bp/manifest.json").writeText("keep-custom")
            File(existingDir, "valid_known_packs.json").writeText("[{\"pack\":\"ok\"}]")

            val badZip = buildZip(
                tempFolder.newFile("bad-missing-bin.zip"),
                listOf("definitions/item.json" to "{}".toByteArray()),
            )
            var currentZip = badZip
            val manager = BdsVersionManager(
                httpClient = object : BdsHttpClient {
                    override suspend fun fetchText(url: String) = ""
                    override suspend fun downloadToFile(
                        url: String,
                        destinationFile: File,
                        onProgress: ((Long, Long?) -> Unit)?,
                    ) {
                        currentZip.copyTo(destinationFile, overwrite = true)
                    }
                },
                posixOps = JvmPosixOps(),
                ioDispatcher = Dispatchers.Unconfined,
            )

            val badRes = manager.installOrUpgrade(
                downloadUrl = "https://www.minecraft.net/bedrockdedicatedserver/bin-linux/bedrock-server-1.26.70.3.zip",
                serverDir = existingDir,
                box64CacheDir = tempFolder.newFolder("cache-bad"),
            )
            assertTrue(badRes.isFailure)
            assertEquals("old-binary", File(existingDir, "bedrock_server").readText())
            assertFalse(File(existingDir, "backups").exists())

            // 2. Valid upgrade preserves development packs + custom_bp while updating stock vanilla subpack
            val goodZip = buildZip(
                tempFolder.newFile("good-subpacks.zip"),
                listOf(
                    "bedrock_server" to "new-bin".toByteArray(),
                    "behavior_packs/vanilla/manifest.json" to "new-vanilla".toByteArray(),
                ),
            )
            currentZip = goodZip
            val upgradeRes = manager.installOrUpgrade(
                downloadUrl = "https://www.minecraft.net/bedrockdedicatedserver/bin-linux/bedrock-server-1.26.70.3.zip",
                serverDir = existingDir,
                box64CacheDir = tempFolder.newFolder("cache-good"),
            )
            assertTrue("Expected upgrade success: ${upgradeRes.exceptionOrNull()}", upgradeRes.isSuccess)
            assertEquals("new-vanilla", File(existingDir, "behavior_packs/vanilla/manifest.json").readText())
            assertEquals("keep-custom", File(existingDir, "behavior_packs/custom_bp/manifest.json").readText())
            assertEquals("dev-bp", File(existingDir, "development_behavior_packs/dev_bp/manifest.json").readText())
            assertEquals("dev-rp", File(existingDir, "development_resource_packs/dev_rp/manifest.json").readText())
            assertEquals("[{\"pack\":\"ok\"}]", File(existingDir, "valid_known_packs.json").readText())

            // 3. Fresh install syncs server-name, server-port, server-portv6 into server.properties
            val freshDir = tempFolder.newFolder("srv-fresh")
            val freshZip = buildZip(
                tempFolder.newFile("fresh-bds.zip"),
                listOf(
                    "bedrock_server" to "fresh-bin".toByteArray(),
                    "server.properties" to "server-name=Dedicated Server\nserver-port=19132\nserver-portv6=19133\n".toByteArray(),
                ),
            )
            currentZip = freshZip
            val freshRes = manager.installOrUpgrade(
                downloadUrl = "https://www.minecraft.net/bedrockdedicatedserver/bin-linux/bedrock-server-1.26.70.3.zip",
                serverDir = freshDir,
                box64CacheDir = tempFolder.newFolder("cache-fresh"),
                freshInstallOverrides = mapOf(
                    "server-name" to "Creative Hub",
                    "server-port" to "25100",
                    "server-portv6" to "25101",
                ),
            )
            assertTrue(freshRes.isSuccess)
            val propsDoc = ServerPropertiesStore.readFile(File(freshDir, "server.properties"))
            assertEquals("Creative Hub", propsDoc["server-name"])
            assertEquals("25100", propsDoc["server-port"])
            assertEquals("25101", propsDoc["server-portv6"])
        }
}
