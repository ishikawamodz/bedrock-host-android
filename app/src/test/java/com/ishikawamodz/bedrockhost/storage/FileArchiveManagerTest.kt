package com.ishikawamodz.bedrockhost.storage

import com.ishikawamodz.bedrockhost.runtime.JvmPosixOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class FileArchiveManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createFixture(running: () -> Boolean = { false }): Triple<File, File, FileArchiveManager> {
        val root = tempFolder.newFolder()
        val serversRoot = File(root, "servers").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val srv = File(serversRoot, "srv-1").apply { mkdirs() }
        val guard = ServerPathGuard(
            serversRootDir = serversRoot,
            isServerActive = { id -> running() && id == "srv-1" },
            isLiveLockedPath = { id, rel ->
                running() && id == "srv-1" && Regex("^worlds/[^/]+/db(?:/.*)?$").matches(rel)
            },
        )
        val manager = FileArchiveManager(
            serversRootDir = serversRoot,
            cacheDir = cacheDir,
            pathGuard = guard,
            posixOps = JvmPosixOps(),
            ioDispatcher = Dispatchers.Unconfined,
        )
        return Triple(srv, cacheDir, manager)
    }

    @Test
    fun `createZipArchive stages outside target, preserves empty dirs, skips symlinks, excludes blocked, and blocks live db`() =
        runTest {
            var isRunning = false
            val (srv, _, manager) = createFixture { isRunning }

            val customDir = File(srv, "custom_pack").apply { mkdirs() }
            File(customDir, "manifest.json").writeText("{\"format_version\":2}")
            File(customDir, "empty_sub").mkdirs()
            File(customDir, ".bedrockhost-secret").writeText("hidden")

            val outside = tempFolder.newFile("outside_secret.txt").apply { writeText("TOP_SECRET") }
            Files.createSymbolicLink(File(customDir, "evil_link.txt").toPath(), outside.toPath())

            File(srv, "keys").apply { mkdirs() }
            File(srv, "keys/private.pem").writeText("KEY")
            File(srv, "bedrock_server").writeText("ELF")

            // Archive into same directory (no self-zip loop)
            val res = manager.createZipArchive(
                serverId = "srv-1",
                sourceRelativePaths = listOf("custom_pack", "custom_pack/manifest.json"),
                destParentRelativePath = "",
                archiveName = "my_pack",
            ).getOrThrow()

            assertEquals("my_pack.zip", res.archiveFile.name)
            assertTrue(res.archiveFile.isFile)

            val entries = ZipFile.builder().setFile(res.archiveFile).get().use { zf ->
                zf.entries.toList().map { it.name }
            }
            assertTrue(entries.contains("custom_pack/manifest.json"))
            assertTrue("Expected empty directory entry", entries.contains("custom_pack/empty_sub/"))
            assertFalse("Symlink must be skipped", entries.any { it.contains("evil_link") })
            assertFalse("Hidden internal file must be excluded", entries.any { it.contains(".bedrockhost-") })

            // Directly archiving keys/ or bedrock_server fails
            assertTrue(
                manager.createZipArchive("srv-1", listOf("keys"), "", "bad1").isFailure,
            )
            assertTrue(
                manager.createZipArchive("srv-1", listOf("bedrock_server"), "", "bad2").isFailure,
            )

            // Live-locked worlds/*/db fails when running
            val dbDir = File(srv, "worlds/Main/db").apply { mkdirs() }
            File(dbDir, "CURRENT").writeText("MANIFEST-000001")
            isRunning = true

            val liveErr = manager.createZipArchive("srv-1", listOf("worlds/Main"), "", "live_world")
            assertTrue(liveErr.isFailure)
            assertTrue(liveErr.exceptionOrNull() is LiveLockedOperationException)
            assertTrue(liveErr.exceptionOrNull()!!.message!!.contains("Hot Backup"))
        }

    @Test
    fun `extractArchive handles zip, mcpack, and tar-gz in EXTRACT_TO_SUBFOLDER and EXTRACT_HERE without wiping unrelated files`() =
        runTest {
            val (srv, _, manager) = createFixture()
            val workDir = File(srv, "work").apply { mkdirs() }
            File(workDir, "keep_me.txt").writeText("PRE_EXISTING_UNRELATED")
            File(workDir, "conflict.txt").writeText("ORIGINAL")

            // Create valid .zip
            val zipFile = File(workDir, "bundle.zip")
            createZip(
                zipFile,
                mapOf(
                    "conflict.txt" to "NEW_FROM_ZIP",
                    "fresh.txt" to "FRESH_CONTENT",
                    "nested/info.json" to "{\"ok\":true}",
                ),
            )

            // 1. EXTRACT_TO_SUBFOLDER
            val subRes = manager.extractArchive(
                serverId = "srv-1",
                archiveRelativePath = "work/bundle.zip",
                destParentRelativePath = "work",
                mode = ExtractMode.EXTRACT_TO_SUBFOLDER,
            ).getOrThrow()
            assertEquals("work/bundle", subRes.destinationRelativePath)
            assertEquals(3, subRes.extractedFiles)
            assertEquals("FRESH_CONTENT", File(workDir, "bundle/fresh.txt").readText())
            assertEquals("PRE_EXISTING_UNRELATED", File(workDir, "keep_me.txt").readText())

            // 2. EXTRACT_HERE with SKIP — unrelated file MUST remain untouched!
            val skipRes = manager.extractArchive(
                serverId = "srv-1",
                archiveRelativePath = "work/bundle.zip",
                destParentRelativePath = "work",
                mode = ExtractMode.EXTRACT_HERE,
                conflictPolicy = ConflictPolicy.SKIP,
            ).getOrThrow()
            assertEquals(1, skipRes.skippedFiles)
            assertEquals("PRE_EXISTING_UNRELATED", File(workDir, "keep_me.txt").readText())
            assertEquals("ORIGINAL", File(workDir, "conflict.txt").readText())
            assertEquals("FRESH_CONTENT", File(workDir, "fresh.txt").readText())

            // 3. EXTRACT_HERE with KEEP_BOTH
            manager.extractArchive(
                serverId = "srv-1",
                archiveRelativePath = "work/bundle.zip",
                destParentRelativePath = "work",
                mode = ExtractMode.EXTRACT_HERE,
                conflictPolicy = ConflictPolicy.KEEP_BOTH,
            ).getOrThrow()
            assertEquals("ORIGINAL", File(workDir, "conflict.txt").readText())
            assertEquals("NEW_FROM_ZIP", File(workDir, "conflict (1).txt").readText())
            assertEquals("PRE_EXISTING_UNRELATED", File(workDir, "keep_me.txt").readText())

            // 4. EXTRACT_HERE with REPLACE
            manager.extractArchive(
                serverId = "srv-1",
                archiveRelativePath = "work/bundle.zip",
                destParentRelativePath = "work",
                mode = ExtractMode.EXTRACT_HERE,
                conflictPolicy = ConflictPolicy.REPLACE,
            ).getOrThrow()
            assertEquals("NEW_FROM_ZIP", File(workDir, "conflict.txt").readText())
            assertEquals("PRE_EXISTING_UNRELATED", File(workDir, "keep_me.txt").readText())

            // 5. .mcpack extraction
            val mcpackFile = File(workDir, "addon.mcpack")
            createZip(mcpackFile, mapOf("manifest.json" to "{\"format_version\":2}"))
            val mcpackRes = manager.extractArchive(
                serverId = "srv-1",
                archiveRelativePath = "work/addon.mcpack",
                destParentRelativePath = "work",
                mode = ExtractMode.EXTRACT_TO_SUBFOLDER,
            ).getOrThrow()
            assertEquals("work/addon", mcpackRes.destinationRelativePath)
            assertTrue(File(workDir, "addon/manifest.json").isFile)

            // 6. .tar.gz extraction
            val tarGz = File(workDir, "configs.tar.gz")
            createTarGz(tarGz, listOf(TarSpec.Regular("hello.cfg", "a=1")))
            val tarRes = manager.extractArchive(
                serverId = "srv-1",
                archiveRelativePath = "work/configs.tar.gz",
                destParentRelativePath = "work",
                mode = ExtractMode.EXTRACT_TO_SUBFOLDER,
            ).getOrThrow()
            assertEquals("work/configs", tarRes.destinationRelativePath)
            assertEquals("a=1", File(workDir, "configs/hello.cfg").readText())
            assertEquals("PRE_EXISTING_UNRELATED", File(workDir, "keep_me.txt").readText())
        }

    @Test
    fun `extractArchive rejects Zip Slip, Tar Slip, symlinks, and blocked filenames`() = runTest {
        val (srv, _, manager) = createFixture()

        val zipSlip = File(srv, "slip.zip")
        createZip(zipSlip, mapOf("../evil.txt" to "pwn"))
        assertTrue(manager.extractArchive("srv-1", "slip.zip", "", ExtractMode.EXTRACT_HERE).isFailure)

        val blockedZip = File(srv, "blocked_bin.zip")
        createZip(blockedZip, mapOf("bedrock_server" to "fake_elf"))
        assertTrue(manager.extractArchive("srv-1", "blocked_bin.zip", "", ExtractMode.EXTRACT_HERE).isFailure)
        assertFalse(File(srv, "bedrock_server").exists())

        val blockedKeysZip = File(srv, "blocked_keys.zip")
        createZip(blockedKeysZip, mapOf("keys/private.pem" to "secret"))
        assertTrue(manager.extractArchive("srv-1", "blocked_keys.zip", "", ExtractMode.EXTRACT_TO_SUBFOLDER).isFailure)

        val tarSlip = File(srv, "tarslip.tar.gz")
        createTarGz(tarSlip, listOf(TarSpec.Regular("../escape.txt", "pwn")))
        assertTrue(manager.extractArchive("srv-1", "tarslip.tar.gz", "", ExtractMode.EXTRACT_HERE).isFailure)

        val tarSymlink = File(srv, "symlink.tar.gz")
        createTarGz(
            tarSymlink,
            listOf(
                TarSpec.Regular("good.txt", "ok"),
                TarSpec.Symlink("link.txt", "good.txt"),
            ),
        )
        assertTrue(manager.extractArchive("srv-1", "symlink.tar.gz", "", ExtractMode.EXTRACT_TO_SUBFOLDER).isFailure)
    }

    @Test
    fun `uploadStreamToFolder enforces ASK, REPLACE, KEEP_BOTH, malicious names, and live locks`() = runTest {
        var running = false
        val (srv, _, manager) = createFixture { running }
        File(srv, "config.json").writeText("OLD")

        // ASK detects conflict without modifying existing file
        val askRes = manager.uploadStreamToFolder(
            serverId = "srv-1",
            destParentRelativePath = "",
            rawDisplayName = "config.json",
            inputStream = ByteArrayInputStream("NEW".toByteArray()),
            conflictPolicy = ConflictPolicy.ASK,
        ).getOrThrow()
        assertTrue(askRes is UploadResult.ConflictDetected)
        assertEquals("OLD", File(srv, "config.json").readText())

        // KEEP_BOTH creates config (1).json
        val keepRes = manager.uploadStreamToFolder(
            serverId = "srv-1",
            destParentRelativePath = "",
            rawDisplayName = "config.json",
            inputStream = ByteArrayInputStream("NEW_BOTH".toByteArray()),
            conflictPolicy = ConflictPolicy.KEEP_BOTH,
        ).getOrThrow()
        assertTrue(keepRes is UploadResult.Uploaded)
        assertEquals("config (1).json", (keepRes as UploadResult.Uploaded).fileName)
        assertEquals("OLD", File(srv, "config.json").readText())
        assertEquals("NEW_BOTH", File(srv, "config (1).json").readText())

        // REPLACE overwrites atomically
        val replaceRes = manager.uploadStreamToFolder(
            serverId = "srv-1",
            destParentRelativePath = "",
            rawDisplayName = "config.json",
            inputStream = ByteArrayInputStream("REPLACED".toByteArray()),
            conflictPolicy = ConflictPolicy.REPLACE,
        ).getOrThrow()
        assertTrue(replaceRes is UploadResult.Uploaded)
        assertEquals("REPLACED", File(srv, "config.json").readText())

        // Malicious display names rejected
        for (badName in listOf("../foo.txt", "a/b.txt", "bedrock_server", "keys", ".bedrockhost-x")) {
            val bad = manager.uploadStreamToFolder(
                serverId = "srv-1",
                destParentRelativePath = "",
                rawDisplayName = badName,
                inputStream = ByteArrayInputStream("x".toByteArray()),
                conflictPolicy = ConflictPolicy.REPLACE,
            )
            assertTrue("Expected failure for display name '$badName'", bad.isFailure)
        }

        // Live-locked destination rejected while running
        File(srv, "worlds/Main/db").mkdirs()
        running = true
        val locked = manager.uploadStreamToFolder(
            serverId = "srv-1",
            destParentRelativePath = "worlds/Main/db",
            rawDisplayName = "00001.ldb",
            inputStream = ByteArrayInputStream("data".toByteArray()),
            conflictPolicy = ConflictPolicy.REPLACE,
        )
        assertTrue(locked.isFailure)
    }

    @Test
    fun `copyEntries, moveEntries, duplicateEntry reject self-descendant and live locks, and isLikelyBinaryFile detects NUL`() =
        runTest {
            var running = false
            val (srv, _, manager) = createFixture { running }
            val folderA = File(srv, "folderA/sub").apply { mkdirs() }
            File(folderA, "note.txt").writeText("hello")
            val destB = File(srv, "destB").apply { mkdirs() }

            // Cannot copy or move directory into itself or descendant
            assertTrue(manager.copyEntries("srv-1", listOf("folderA"), "folderA").isFailure)
            assertTrue(manager.copyEntries("srv-1", listOf("folderA"), "folderA/sub").isFailure)
            assertTrue(manager.moveEntries("srv-1", listOf("folderA"), "folderA").isFailure)
            assertTrue(manager.moveEntries("srv-1", listOf("folderA"), "folderA/sub").isFailure)

            // Duplicate file works
            val dupRel = manager.duplicateEntry("srv-1", "folderA/sub/note.txt").getOrThrow()
            assertEquals("folderA/sub/note (1).txt", dupRel)
            assertEquals("hello", File(srv, dupRel).readText())

            // Copy & Move to destB work
            val copyRes = manager.copyEntries("srv-1", listOf("folderA/sub/note.txt"), "destB").getOrThrow()
            assertEquals(listOf("destB/note.txt"), copyRes.processedPaths)
            assertEquals("hello", File(destB, "note.txt").readText())

            val moveRes = manager.moveEntries("srv-1", listOf("folderA/sub/note (1).txt"), "destB").getOrThrow()
            assertEquals(listOf("destB/note (1).txt"), moveRes.processedPaths)
            assertFalse(File(srv, "folderA/sub/note (1).txt").exists())

            // Live-locked copy/move/duplicate rejected while running
            val dbDir = File(srv, "worlds/Main/db").apply { mkdirs() }
            File(dbDir, "CURRENT").writeText("MANIFEST")
            running = true
            assertTrue(manager.copyEntries("srv-1", listOf("worlds/Main"), "destB").isFailure)
            assertTrue(manager.moveEntries("srv-1", listOf("worlds/Main"), "destB").isFailure)
            assertTrue(manager.duplicateEntry("srv-1", "worlds/Main").isFailure)

            // Binary sniff helper detects NUL byte
            val textFile = File(srv, "plain.txt").apply { writeText("Hello UTF-8 world\n") }
            val binRenamedTxt = File(srv, "fake.txt").apply {
                writeBytes(byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0x00, 0x02))
            }
            assertFalse(FileArchiveManager.isLikelyBinaryFile(textFile))
            assertTrue(FileArchiveManager.isLikelyBinaryFile(binRenamedTxt))

            // prepareShareableCopy zips directories (never returns a directory)
            running = false
            val sharedDirZip = manager.prepareShareableCopy("srv-1", "folderA").getOrThrow()
            assertTrue(sharedDirZip.isFile)
            assertTrue(sharedDirZip.name.endsWith(".zip"))
        }

    private sealed interface TarSpec {
        data class Regular(val name: String, val content: String) : TarSpec
        data class Symlink(val name: String, val target: String) : TarSpec
    }

    private fun createZip(dest: File, files: Map<String, String>) {
        FileOutputStream(dest).use { fos ->
            ZipArchiveOutputStream(fos).use { zos ->
                for ((name, content) in files) {
                    val bytes = content.toByteArray(StandardCharsets.UTF_8)
                    val entry = ZipArchiveEntry(name).apply { size = bytes.size.toLong() }
                    zos.putArchiveEntry(entry)
                    zos.write(bytes)
                    zos.closeArchiveEntry()
                }
                zos.finish()
            }
        }
    }

    private fun createTarGz(dest: File, specs: List<TarSpec>) {
        FileOutputStream(dest).use { fos ->
            GzipCompressorOutputStream(fos).use { gzos ->
                TarArchiveOutputStream(gzos).use { taos ->
                    taos.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                    for (spec in specs) {
                        when (spec) {
                            is TarSpec.Regular -> {
                                val bytes = spec.content.toByteArray(StandardCharsets.UTF_8)
                                val entry = TarArchiveEntry(spec.name).apply { size = bytes.size.toLong() }
                                taos.putArchiveEntry(entry)
                                taos.write(bytes)
                                taos.closeArchiveEntry()
                            }

                            is TarSpec.Symlink -> {
                                val entry = TarArchiveEntry(spec.name, TarArchiveEntry.LF_SYMLINK).apply {
                                    linkName = spec.target
                                }
                                taos.putArchiveEntry(entry)
                                taos.closeArchiveEntry()
                            }
                        }
                    }
                    taos.finish()
                }
            }
        }
    }
}
