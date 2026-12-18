package com.ishikawamodz.bedrockhost.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Random

class RuntimeProvisionerAndArchiveTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private sealed interface TarSpec {
        val name: String
        val mode: Int

        data class Dir(override val name: String, override val mode: Int = 493) : TarSpec
        data class Regular(
            override val name: String,
            val content: ByteArray,
            override val mode: Int = 420,
        ) : TarSpec

        data class Symlink(
            override val name: String,
            val target: String,
            override val mode: Int = 511,
        ) : TarSpec

        data class Hardlink(
            override val name: String,
            val target: String,
            override val mode: Int = 420,
        ) : TarSpec

        data class Fifo(override val name: String, override val mode: Int = 420) : TarSpec
    }

    private fun buildTarGz(file: File, entries: List<TarSpec>): File {
        TarArchiveOutputStream(GzipCompressorOutputStream(FileOutputStream(file))).use { tos ->
            tos.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            for (spec in entries) {
                when (spec) {
                    is TarSpec.Dir -> {
                        val e = TarArchiveEntry(spec.name)
                        e.mode = spec.mode
                        tos.putArchiveEntry(e)
                        tos.closeArchiveEntry()
                    }

                    is TarSpec.Regular -> {
                        val e = TarArchiveEntry(spec.name, spec.name.startsWith("/"))
                        e.size = spec.content.size.toLong()
                        e.mode = spec.mode
                        tos.putArchiveEntry(e)
                        tos.write(spec.content)
                        tos.closeArchiveEntry()
                    }

                    is TarSpec.Symlink -> {
                        val e = TarArchiveEntry(spec.name, TarConstants.LF_SYMLINK)
                        e.linkName = spec.target
                        e.mode = spec.mode
                        tos.putArchiveEntry(e)
                        tos.closeArchiveEntry()
                    }

                    is TarSpec.Hardlink -> {
                        val e = TarArchiveEntry(spec.name, TarConstants.LF_LINK)
                        e.linkName = spec.target
                        e.mode = spec.mode
                        tos.putArchiveEntry(e)
                        tos.closeArchiveEntry()
                    }

                    is TarSpec.Fifo -> {
                        val e = TarArchiveEntry(spec.name, TarConstants.LF_FIFO)
                        e.mode = spec.mode
                        tos.putArchiveEntry(e)
                        tos.closeArchiveEntry()
                    }
                }
            }
        }
        return file
    }

    private fun buildZip(file: File, entries: List<Pair<String, ByteArray>>): File {
        ZipArchiveOutputStream(FileOutputStream(file)).use { zos ->
            for ((name, bytes) in entries) {
                val e = ZipArchiveEntry(name)
                e.size = bytes.size.toLong()
                e.unixMode = 493
                zos.putArchiveEntry(e)
                if (!name.endsWith("/")) {
                    zos.write(bytes)
                }
                zos.closeArchiveEntry()
            }
        }
        return file
    }

    @Test
    fun `Tar extraction rejects path traversal, absolute names, backslashes, and NUL`() {
        val posix = JvmPosixOps()
        val badNames = listOf(
            "../evil",
            "/etc/passwd",
            "a/../../x",
            "a\\..\\x",
        )
        for ((index, badName) in badNames.withIndex()) {
            val tar = buildTarGz(
                tempFolder.newFile("bad-$index.tar.gz"),
                listOf(TarSpec.Regular(badName, "x".toByteArray())),
            )
            val dest = File(tempFolder.root, "dest-$index")
            assertThrows("Expected rejection for $badName", ArchiveSecurityException::class.java) {
                ArchiveExtractor.extractTarGz(tar, dest, posixOps = posix)
            }
            assertFalse(dest.exists())
        }
        assertThrows(ArchiveSecurityException::class.java) {
            ArchiveExtractor.safeResolve(tempFolder.root, "foo\u0000bar")
        }
    }

    @Test
    fun `Zip extraction rejects path traversal, backslashes, NUL, and symlinks`() {
        val posix = JvmPosixOps()
        for ((index, badName) in listOf("../evil", "/etc/passwd", "a\\..\\x", "foo\u0000bar").withIndex()) {
            val zip = buildZip(
                tempFolder.newFile("bad-zip-$index.zip"),
                listOf(badName to "evil".toByteArray()),
            )
            val dest = File(tempFolder.root, "zip-dest-$index")
            assertThrows(ArchiveSecurityException::class.java) {
                ArchiveExtractor.extractZip(zip, dest, posixOps = posix)
            }
            assertFalse(dest.exists())
        }

        val symlinkZip = tempFolder.newFile("symlink.zip")
        ZipArchiveOutputStream(FileOutputStream(symlinkZip)).use { zos ->
            val e = ZipArchiveEntry("badlink")
            e.unixMode = 41471 // 0120777 symlink
            zos.putArchiveEntry(e)
            zos.write("/data".toByteArray())
            zos.closeArchiveEntry()
        }
        assertThrows(ArchiveSecurityException::class.java) {
            ArchiveExtractor.extractZip(symlinkZip, File(tempFolder.root, "zip-symlink"), posixOps = posix)
        }
    }

    @Test
    fun `Tar extraction rejects symlink-then-file chain`() {
        val posix = JvmPosixOps()
        val outsideDir = tempFolder.newFolder("outside")
        val tar = buildTarGz(
            tempFolder.newFile("chain.tar.gz"),
            listOf(
                TarSpec.Symlink("dir_link", outsideDir.absolutePath),
                TarSpec.Regular("dir_link/pwned.txt", "boom".toByteArray()),
            ),
        )
        val dest = File(tempFolder.root, "chain-dest")
        assertThrows(ArchiveSecurityException::class.java) {
            ArchiveExtractor.extractTarGz(
                tar,
                dest,
                posixOps = posix,
                allowRootfsVirtualAbsoluteSymlinks = false,
            )
        }
        assertFalse(File(outsideDir, "pwned.txt").exists())

        // Also test when symlink itself is valid relative inside archive, then a later file writes through it
        val relativeChainTar = buildTarGz(
            tempFolder.newFile("rel-chain.tar.gz"),
            listOf(
                TarSpec.Dir("real/"),
                TarSpec.Symlink("alias", "real"),
                TarSpec.Regular("alias/file.txt", "hello".toByteArray()),
            ),
        )
        assertThrows(ArchiveSecurityException::class.java) {
            ArchiveExtractor.extractTarGz(
                relativeChainTar,
                File(tempFolder.root, "rel-chain-dest"),
                posixOps = posix,
                allowRootfsVirtualAbsoluteSymlinks = true,
            )
        }
    }

    @Test
    fun `Tar extraction handles Ubuntu rootfs symlinks, hardlink copies, special skips, and mode stripping`() {
        val posix = JvmPosixOps()
        val validRootfsTar = buildTarGz(
            tempFolder.newFile("rootfs.tar.gz"),
            listOf(
                TarSpec.Dir("./"),
                TarSpec.Dir("./usr/"),
                TarSpec.Dir("./usr/bin/"),
                TarSpec.Dir("./usr/share/ca-certificates/mozilla/"),
                TarSpec.Dir("./etc/ssl/certs/"),
                TarSpec.Regular(
                    "./usr/local/bin/box64",
                    "ELF".toByteArray(),
                    mode = 2541, // 04755 setuid + exec
                ),
                TarSpec.Regular(
                    "./usr/share/ca-certificates/mozilla/CA.crt",
                    "CERT".toByteArray(),
                    mode = 1444, // 02644 setgid non-exec
                ),
                TarSpec.Symlink("./bin", "usr/bin"),
                TarSpec.Symlink(
                    "./etc/ssl/certs/CA.pem",
                    "/usr/share/ca-certificates/mozilla/CA.crt",
                ),
                TarSpec.Hardlink("./usr/local/bin/box64-copy", "./usr/local/bin/box64"),
                TarSpec.Fifo("./dev/initctl"),
            ),
        )

        val dest = File(tempFolder.root, "rootfs")
        ArchiveExtractor.extractTarGz(
            archiveFile = validRootfsTar,
            destDir = dest,
            posixOps = posix,
            allowRootfsVirtualAbsoluteSymlinks = true,
        )

        assertTrue(Files.isSymbolicLink(File(dest, "bin").toPath()))
        assertEquals("usr/bin", Files.readSymbolicLink(File(dest, "bin").toPath()).toString())
        assertTrue(Files.isSymbolicLink(File(dest, "etc/ssl/certs/CA.pem").toPath()))
        assertEquals(
            "/usr/share/ca-certificates/mozilla/CA.crt",
            Files.readSymbolicLink(File(dest, "etc/ssl/certs/CA.pem").toPath()).toString(),
        )

        // Hardlink was copied as independent regular file (not link(2))
        val orig = File(dest, "usr/local/bin/box64")
        val copy = File(dest, "usr/local/bin/box64-copy")
        assertTrue(orig.isFile && copy.isFile)
        assertEquals("ELF", copy.readText())
        assertEquals(1, Files.getAttribute(copy.toPath(), "unix:nlink") as Int)

        // Special FIFO skipped
        assertFalse(File(dest, "dev/initctl").exists())

        // Setuid/setgid stripped to 0755 / 0644
        val boxMode = posix.chmodCalls.last { it.path.endsWith("/usr/local/bin/box64") }.mode
        assertEquals(ArchiveExtractor.MODE_FILE_EXEC, boxMode)
        val certMode = posix.chmodCalls.last {
            it.path.endsWith("/usr/share/ca-certificates/mozilla/CA.crt")
        }.mode
        assertEquals(ArchiveExtractor.MODE_FILE_PLAIN, certMode)

        // Escaping virtual rootfs symlink rejected even with rootfs mode enabled
        val escapeSymlinkTar = buildTarGz(
            tempFolder.newFile("escape-sym.tar.gz"),
            listOf(TarSpec.Symlink("etc/ssl/certs/bad.pem", "/../../etc/passwd")),
        )
        assertThrows(ArchiveSecurityException::class.java) {
            ArchiveExtractor.extractTarGz(
                escapeSymlinkTar,
                File(tempFolder.root, "escape-sym-dest"),
                posixOps = posix,
                allowRootfsVirtualAbsoluteSymlinks = true,
            )
        }

        // Non-rootfs tar rejects absolute symlink -> /data
        val nonRootfsAbsTar = buildTarGz(
            tempFolder.newFile("nonrootfs-abs.tar.gz"),
            listOf(TarSpec.Symlink("link", "/data")),
        )
        assertThrows(ArchiveSecurityException::class.java) {
            ArchiveExtractor.extractTarGz(
                nonRootfsAbsTar,
                File(tempFolder.root, "nonrootfs-dest"),
                posixOps = posix,
                allowRootfsVirtualAbsoluteSymlinks = false,
            )
        }
    }

    @Test
    fun `ArchiveExtractor enforces zip-bomb and tar-bomb limits`() {
        val posix = JvmPosixOps()
        val bigPayload = ByteArray(2048) { 0x41 }
        val tarBomb = buildTarGz(
            tempFolder.newFile("bomb.tar.gz"),
            listOf(TarSpec.Regular("big.bin", bigPayload)),
        )
        assertThrows(ArchiveSecurityException::class.java) {
            ArchiveExtractor.extractTarGz(
                tarBomb,
                File(tempFolder.root, "bomb-dest"),
                posixOps = posix,
                limits = ArchiveLimits(maxEntryBytes = 512L),
            )
        }

        val zipBomb = buildZip(
            tempFolder.newFile("bomb.zip"),
            listOf(
                "a.bin" to ByteArray(400),
                "b.bin" to ByteArray(400),
            ),
        )
        assertThrows(ArchiveSecurityException::class.java) {
            ArchiveExtractor.extractZip(
                zipBomb,
                File(tempFolder.root, "zip-bomb-dest"),
                posixOps = posix,
                limits = ArchiveLimits(maxTotalBytes = 600L),
            )
        }
        assertThrows(ArchiveSecurityException::class.java) {
            ArchiveExtractor.extractZip(
                zipBomb,
                File(tempFolder.root, "zip-count-dest"),
                posixOps = posix,
                limits = ArchiveLimits(maxEntryCount = 1),
            )
        }
    }

    @Test
    fun `RuntimeProvisioner downloads, SHA-256 verifies, extracts rootfs, and guards optional playitd`() =
        runTest {
            val filesDir = tempFolder.newFolder("files")
            val nativeLibDir = tempFolder.newFolder("nativeLibs")
            File(nativeLibDir, "libproot.so").writeText("proot")
            File(nativeLibDir, "libproot_loader.so").writeText("loader")

            val rootfsArchive = buildTarGz(
                tempFolder.newFile("test-rootfs.tar.gz"),
                listOf(
                    TarSpec.Dir("./usr/local/bin/"),
                    TarSpec.Regular("./usr/local/bin/box64", "box64-bin".toByteArray(), mode = 493),
                    TarSpec.Symlink("./bin", "usr/bin"),
                ),
            )
            val rootfsBytes = rootfsArchive.readBytes()
            val rootfsSha = ArtifactManifest.bytesToHex(
                MessageDigest.getInstance("SHA-256").digest(rootfsBytes),
            )

            val playitBytes = "playit-static-elf".toByteArray(StandardCharsets.UTF_8)
            val playitSha = ArtifactManifest.bytesToHex(
                MessageDigest.getInstance("SHA-256").digest(playitBytes),
            )

            val rootfsSpec = RuntimeAssetSpec(
                id = RuntimeArtifactId.UBUNTU_ROOTFS_ARM64,
                fileName = "ubuntu-24.04-bds-rootfs-arm64.tar.gz",
                version = "24.04",
                sha256 = rootfsSha,
                downloadUrl = "https://example.com/rootfs.tar.gz",
                required = true,
                expectedSizeBytes = rootfsBytes.size.toLong(),
            )
            val playitSpec = RuntimeAssetSpec(
                id = RuntimeArtifactId.PLAYIT_DAEMON_ARM64,
                fileName = "playitd-linux-aarch64",
                version = "v2.1.0",
                sha256 = playitSha,
                downloadUrl = "https://example.com/playitd",
                required = false,
                expectedSizeBytes = playitBytes.size.toLong(),
            )

            var tamperedMode = false
            val posix = JvmPosixOps(pageSize = 16_384)
            val provisioner = RuntimeProvisioner(
                filesDir = filesDir,
                nativeLibraryDir = nativeLibDir,
                downloader = ArtifactDownloader { url, onProgress, out ->
                    val data = when {
                        url.endsWith("rootfs.tar.gz") && tamperedMode ->
                            rootfsBytes.copyOf().apply { this[0] = (this[0].toInt() xor 0xFF).toByte() }
                        url.endsWith("rootfs.tar.gz") -> rootfsBytes
                        url.endsWith("playitd") -> playitBytes
                        else -> error("Unexpected url: $url")
                    }
                    out.write(data)
                    onProgress(data.size.toLong(), data.size.toLong())
                },
                posixOps = posix,
                rootfsSpec = rootfsSpec,
                playitSpec = playitSpec,
                ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
            )

            // 1. Tampered rootfs must fail, leave no .part files, and NOT create rootfs dir
            tamperedMode = true
            val failedResult = provisioner.ensureInstalled()
            assertTrue(failedResult.isFailure)
            assertTrue(failedResult.exceptionOrNull() is ArtifactIntegrityException)
            assertFalse(provisioner.rootfsDir.exists())
            assertTrue(
                provisioner.runtimeRootDir.listFiles().orEmpty().none { it.name.contains(".part") },
            )

            // 2. Valid install succeeds, extracts rootfs, and does NOT install optional playitd yet
            tamperedMode = false
            val okResult = provisioner.ensureInstalled()
            assertTrue(okResult.isSuccess)
            assertTrue(provisioner.isRuntimeReady())
            assertTrue(provisioner.rootfsBox64Binary.isFile)
            assertFalse("playitd must only install when explicitly requested", provisioner.playitBinary.exists())
            assertEquals(16_384, okResult.getOrThrow().pageSizeBytes)

            // 3. Optional playitd install verifies SHA-256 and sets 0700
            val playitRes = provisioner.ensureOptionalComponent(RuntimeArtifactId.PLAYIT_DAEMON_ARM64)
            assertTrue(playitRes.isSuccess)
            assertTrue(provisioner.playitBinary.isFile)
            assertEquals(
                RuntimeProvisioner.MODE_OWNER_EXEC,
                posix.chmodCalls.last { it.path == provisioner.playitBinary.absolutePath }.mode,
            )
            assertTrue(provisioner.verifyIntegrity().getOrThrow().playitInstalled)
        }

    @Test
    fun `OkHttpArtifactDownloader sets Accept-Encoding identity and hashes raw compressed tar-gz bytes across partial reads`() =
        runTest {
            val payloadBytes = ByteArray(140 * 1024).also { Random(42L).nextBytes(it) }
            val archiveFile = buildTarGz(
                tempFolder.newFile("chunked-rootfs.tar.gz"),
                listOf(
                    TarSpec.Dir("./usr/"),
                    TarSpec.Dir("./usr/local/"),
                    TarSpec.Dir("./usr/local/bin/"),
                    TarSpec.Dir("./usr/lib/"),
                    TarSpec.Regular("./usr/local/bin/box64", "box64-bin".toByteArray(), mode = 493),
                    TarSpec.Regular("./usr/lib/payload.bin", payloadBytes, mode = 420),
                ),
            )
            val rawCompressedBytes = archiveFile.readBytes()
            assertTrue(
                "Compressed archive should exceed 64 KB buffer to exercise multiple reads",
                rawCompressedBytes.size > 64 * 1024,
            )
            val rawSha256 = ArtifactManifest.sha256Hex(archiveFile)

            val directRequest = OkHttpArtifactDownloader(OkHttpClient())
                .buildRequest("https://example.com/ubuntu-24.04-bds-rootfs-arm64.tar.gz")
            assertEquals("identity", directRequest.header("Accept-Encoding"))

            val seenAcceptEncoding = mutableListOf<String?>()
            val client = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    seenAcceptEncoding += req.header("Accept-Encoding")
                    val chunkedSource = object : Source {
                        private var offset = 0

                        override fun read(sink: Buffer, byteCount: Long): Long {
                            if (offset >= rawCompressedBytes.size) return -1L
                            val remaining = (rawCompressedBytes.size - offset).toLong()
                            val toRead = minOf(byteCount, 4097L, remaining).toInt()
                            sink.write(rawCompressedBytes, offset, toRead)
                            offset += toRead
                            return toRead.toLong()
                        }

                        override fun timeout(): Timeout = Timeout.NONE
                        override fun close() = Unit
                    }
                    val body = object : ResponseBody() {
                        override fun contentType() = "application/gzip".toMediaType()
                        override fun contentLength(): Long = rawCompressedBytes.size.toLong()
                        override fun source(): BufferedSource = chunkedSource.buffer()
                    }
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Encoding", "gzip")
                        .body(body)
                        .build()
                }
                .build()

            val downloader = OkHttpArtifactDownloader(client, Dispatchers.Unconfined)
            val directOut = ByteArrayOutputStream()
            val progressMarks = mutableListOf<Long>()
            downloader.downloadToStream(
                url = "https://example.com/ubuntu-24.04-bds-rootfs-arm64.tar.gz",
                onProgress = { read, _ -> progressMarks += read },
                output = directOut,
            )
            val downloadedBytes = directOut.toByteArray()
            assertEquals(listOf("identity"), seenAcceptEncoding)
            assertTrue(rawCompressedBytes.contentEquals(downloadedBytes))
            assertEquals(rawCompressedBytes.size.toLong(), progressMarks.last())
            val downloadedSha = ArtifactManifest.bytesToHex(
                MessageDigest.getInstance("SHA-256").digest(downloadedBytes),
            )
            assertEquals(rawSha256, downloadedSha)

            // End-to-end RuntimeProvisioner verification with chunked OkHttpArtifactDownloader
            val filesDir = tempFolder.newFolder("files-identity")
            val nativeLibDir = tempFolder.newFolder("nativeLibs-identity")
            File(nativeLibDir, "libproot.so").writeText("proot")
            File(nativeLibDir, "libproot_loader.so").writeText("loader")

            val rootfsSpec = RuntimeAssetSpec(
                id = RuntimeArtifactId.UBUNTU_ROOTFS_ARM64,
                fileName = "ubuntu-24.04-bds-rootfs-arm64.tar.gz",
                version = "24.04",
                sha256 = rawSha256,
                downloadUrl = "https://example.com/ubuntu-24.04-bds-rootfs-arm64.tar.gz",
                required = true,
                expectedSizeBytes = rawCompressedBytes.size.toLong(),
            )
            val provisioner = RuntimeProvisioner(
                filesDir = filesDir,
                nativeLibraryDir = nativeLibDir,
                downloader = downloader,
                posixOps = JvmPosixOps(pageSize = 16_384),
                rootfsSpec = rootfsSpec,
                ioDispatcher = Dispatchers.Unconfined,
            )

            val installResult = provisioner.ensureInstalled()
            assertTrue("Expected install success: ${installResult.exceptionOrNull()}", installResult.isSuccess)
            assertTrue(provisioner.isRuntimeReady())
            assertTrue(provisioner.rootfsBox64Binary.isFile)
            assertTrue(
                payloadBytes.contentEquals(File(provisioner.rootfsDir, "usr/lib/payload.bin").readBytes()),
            )
            assertEquals(listOf("identity", "identity"), seenAcceptEncoding)
        }

    @Test
    fun `ensureOptionalComponent PLAYIT_DAEMON_ARM64 does not clobber rootfs installState`() =
        runTest {
            val filesDir = tempFolder.newFolder("files-opt")
            val nativeLibDir = tempFolder.newFolder("native-opt")
            File(nativeLibDir, "libproot.so").writeText("proot")
            File(nativeLibDir, "libproot_loader.so").writeText("loader")

            val playitBytes = "ELF-PLAYIT".toByteArray()
            val playitSha = ArtifactManifest.bytesToHex(
                MessageDigest.getInstance("SHA-256").digest(playitBytes),
            )
            val playitSpec = RuntimeAssetSpec(
                id = RuntimeArtifactId.PLAYIT_DAEMON_ARM64,
                fileName = "playitd",
                version = "2.1.0",
                sha256 = playitSha,
                downloadUrl = "https://example.com/playitd",
                required = false,
            )

            val downloader = ArtifactDownloader { _, _, out ->
                out.write(playitBytes)
                playitBytes.size.toLong()
            }
            val provisioner = RuntimeProvisioner(
                filesDir = filesDir,
                nativeLibraryDir = nativeLibDir,
                downloader = downloader,
                posixOps = JvmPosixOps(),
                playitSpec = playitSpec,
                ioDispatcher = Dispatchers.Unconfined,
            )

            assertEquals(RuntimeInstallState.NotInstalled, provisioner.installState.value)
            val res = provisioner.ensureOptionalComponent(RuntimeArtifactId.PLAYIT_DAEMON_ARM64)
            assertTrue("Expected success: ${res.exceptionOrNull()}", res.isSuccess)
            assertEquals(RuntimeInstallState.NotInstalled, provisioner.installState.value)
        }

    @Test
    fun `hasActiveMountsUnder detects exact, nested, and space-escaped mounts and resetRuntime refuses deletion while mounted`() =
        runTest {
            val filesDir = tempFolder.newFolder("files-mount-guard")
            val nativeLibDir = tempFolder.newFolder("native-mount-guard")
            File(nativeLibDir, "libproot.so").writeText("proot")
            File(nativeLibDir, "libproot_loader.so").writeText("loader")

            val mountsFile = tempFolder.newFile("fake-mounts")
            val provisioner = RuntimeProvisioner(
                filesDir = filesDir,
                nativeLibraryDir = nativeLibDir,
                downloader = ArtifactDownloader { _, _, _ -> error("unused") },
                posixOps = JvmPosixOps(),
                ioDispatcher = Dispatchers.Unconfined,
                mountsFile = mountsFile,
            )

            provisioner.rootfsDir.mkdirs()
            val sentinel = File(provisioner.rootfsDir, "keep-me.txt").apply { writeText("safe") }
            val rootfsCanonical = provisioner.rootfsDir.canonicalPath

            // 1. Sibling directory sharing prefix must NOT trigger false positive
            mountsFile.writeText(
                "tmpfs ${rootfsCanonical}-other/dev tmpfs rw 0 0\n",
                StandardCharsets.UTF_8,
            )
            assertFalse(RuntimeProvisioner.hasActiveMountsUnder(provisioner.rootfsDir, mountsFile))

            // 2. Nested mount inside rootfsDir MUST be detected and block resetRuntime()
            mountsFile.writeText(
                "proc ${rootfsCanonical}/proc proc rw,relatime 0 0\n",
                StandardCharsets.UTF_8,
            )
            assertTrue(RuntimeProvisioner.hasActiveMountsUnder(provisioner.rootfsDir, mountsFile))
            val blocked = provisioner.resetRuntime()
            assertTrue("resetRuntime must fail while mounted", blocked.isFailure)
            assertTrue("rootfs sentinel must survive refused reset", sentinel.isFile)

            // 3. Space-escaped (\040) mount point under target directory MUST be detected
            val spacedDir = File(filesDir, "my rootfs dir").apply { mkdirs() }
            val escapedMount = "${spacedDir.canonicalPath.replace(" ", "\\040")}/dev/shm"
            mountsFile.writeText("tmpfs $escapedMount tmpfs rw 0 0\n", StandardCharsets.UTF_8)
            assertTrue(RuntimeProvisioner.hasActiveMountsUnder(spacedDir, mountsFile))

            // 4. Once mounts are cleared, resetRuntime() succeeds cleanly
            mountsFile.writeText("tmpfs /tmp tmpfs rw 0 0\n", StandardCharsets.UTF_8)
            assertFalse(RuntimeProvisioner.hasActiveMountsUnder(provisioner.rootfsDir, mountsFile))
            val ok = provisioner.resetRuntime()
            assertTrue("Expected reset success: ${ok.exceptionOrNull()}", ok.isSuccess)
            assertFalse(provisioner.rootfsDir.exists())
        }
}
