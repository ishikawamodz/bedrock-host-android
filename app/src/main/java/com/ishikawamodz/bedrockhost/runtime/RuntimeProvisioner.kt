package com.ishikawamodz.bedrockhost.runtime

import android.os.Build
import com.ishikawamodz.bedrockhost.core.model.RuntimeDiagnostics
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

fun interface ArtifactDownloader {
    suspend fun downloadToStream(
        url: String,
        onProgress: (bytesRead: Long, totalBytes: Long?) -> Unit,
        output: OutputStream,
    )
}

class OkHttpArtifactDownloader(
    private val client: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ArtifactDownloader {

    internal fun buildRequest(httpsUrl: String): Request {
        return Request.Builder()
            .url(httpsUrl)
            .header("User-Agent", "bedrock-host-android/1.0")
            .header("Accept-Encoding", "identity")
            .build()
    }

    override suspend fun downloadToStream(
        url: String,
        onProgress: (bytesRead: Long, totalBytes: Long?) -> Unit,
        output: OutputStream,
    ) = withContext(ioDispatcher) {
        val httpsUrl = ArtifactManifest.requireHttpsUrl(url)
        val request = buildRequest(httpsUrl)
        val call = client.newCall(request)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code} downloading $httpsUrl")
                }
                val body = response.body
                val totalLength = body.contentLength().takeIf { it > 0L }
                val buffer = ByteArray(64 * 1024)
                var readSoFar = 0L
                body.byteStream().use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read > 0) {
                            output.write(buffer, 0, read)
                            readSoFar += read
                            onProgress(readSoFar, totalLength)
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            call.cancel()
            if (t is CancellationException) throw t
            throw t
        }
    }
}

/**
 * On-demand runtime installer and SHA-256 verifier implementing [RuntimeProvider].
 *
 * - Required PRoot Bionic binaries (`libproot.so`, `libproot_loader.so`) live in [nativeLibraryDir].
 * - Ubuntu 24.04 ARM64 rootfs (with baked Box64 v0.4.4) is downloaded to a `.part` temp file,
 *   SHA-256 verified with constant-time equality, and atomically extracted into
 *   `filesDir/runtime/ubuntu-24.04-bds-rootfs/`.
 * - Optional `playitd-linux-aarch64` (`v2.1.0`) is downloaded and SHA-256 verified into
 *   `filesDir/runtime/playit/playitd` (`0700`) ONLY when [ensureOptionalComponent] is requested.
 */
class RuntimeProvisioner(
    private val filesDir: File,
    private val nativeLibraryDir: File,
    private val downloader: ArtifactDownloader,
    private val posixOps: PosixOps = AndroidPosixOps,
    private val rootfsSpec: RuntimeAssetSpec = ArtifactManifest.UBUNTU_ROOTFS_ARM64,
    private val playitSpec: RuntimeAssetSpec = ArtifactManifest.PLAYIT_DAEMON_ARM64,
    private val prootSpec: RuntimeAssetSpec = ArtifactManifest.PROOT_BIONIC,
    private val prootLoaderSpec: RuntimeAssetSpec = ArtifactManifest.PROOT_LOADER_BIONIC,
    private val diagnosticsProbe: (suspend () -> RuntimeDiagnostics)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mountsFile: File = File("/proc/self/mounts"),
) : RuntimeProvider {

    companion object {
        const val MODE_OWNER_EXEC = 448 // 0700
        const val ROOTFS_DIR_NAME = "ubuntu-24.04-bds-rootfs"
        const val ROOTFS_MARKER_FILE_NAME = ".bedrockhost-rootfs-sha256"

        /**
         * Returns `true` if any active mount point in [mountsFile] equals [targetDir] or is mounted
         * inside [targetDir], unescaping `/proc/self/mounts` octal escapes (e.g. `\040` spaces).
         */
        fun hasActiveMountsUnder(
            targetDir: File,
            mountsFile: File = File("/proc/self/mounts"),
        ): Boolean {
            if (!mountsFile.isFile) return false
            val targetPath = runCatching { targetDir.canonicalPath }
                .getOrElse { targetDir.absolutePath }
                .trimEnd('/')
            if (targetPath.isEmpty()) return false
            val targetPrefix = "$targetPath/"
            val lines = runCatching {
                mountsFile.readLines(java.nio.charset.StandardCharsets.UTF_8)
            }.getOrNull() ?: return false
            for (line in lines) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val parts = trimmed.split(' ')
                if (parts.size < 2) continue
                val mountPoint = unescapeProcMountPath(parts[1]).trimEnd('/')
                if (mountPoint == targetPath || mountPoint.startsWith(targetPrefix)) {
                    return true
                }
            }
            return false
        }

        internal fun unescapeProcMountPath(raw: String): String {
            if (!raw.contains('\\')) return raw
            return raw
                .replace("\\040", " ")
                .replace("\\011", "\t")
                .replace("\\012", "\n")
                .replace("\\134", "\\")
        }
    }

    private val mutex = Mutex()
    private val _installState = MutableStateFlow<RuntimeInstallState>(RuntimeInstallState.NotInstalled)
    override val installState: StateFlow<RuntimeInstallState> = _installState.asStateFlow()

    val runtimeRootDir: File get() = File(filesDir, "runtime")
    val rootfsDir: File get() = File(runtimeRootDir, ROOTFS_DIR_NAME)
    val rootfsMarkerFile: File get() = File(rootfsDir, ROOTFS_MARKER_FILE_NAME)
    val rootfsBox64Binary: File get() = File(rootfsDir, "usr/local/bin/box64")
    val playitDir: File get() = File(runtimeRootDir, "playit")
    val playitBinary: File get() = File(playitDir, "playitd")
    val prootBinary: File get() = File(nativeLibraryDir, prootSpec.fileName)
    val prootLoaderBinary: File get() = File(nativeLibraryDir, prootLoaderSpec.fileName)

    override suspend fun isRuntimeReady(): Boolean = withContext(ioDispatcher) {
        hasRequiredNativeBinaries() && hasVerifiedRootfs()
    }

    override suspend fun ensureInstalled(): Result<RuntimeDiagnostics> = mutex.withLock {
        try {
            withContext(ioDispatcher) {
                if (!hasRequiredNativeBinaries()) {
                    val missing = listOf(prootBinary, prootLoaderBinary)
                        .filterNot { it.isFile }
                        .joinToString(", ") { it.name }
                    throw IllegalStateException("Missing bundled native PRoot binary: $missing")
                }

                if (!hasVerifiedRootfs()) {
                    runtimeRootDir.mkdirs()
                    _installState.value = RuntimeInstallState.Installing(
                        step = "Downloading Ubuntu 24.04 ARM64 rootfs",
                        progressFraction = 0f,
                    )
                    val partFile = downloadVerifiedToPart(
                        spec = rootfsSpec,
                        targetDir = runtimeRootDir,
                        stepLabel = "Downloading Ubuntu 24.04 ARM64 rootfs",
                    )
                    try {
                        _installState.value = RuntimeInstallState.Installing(
                            step = "Extracting ARM64 rootfs & Box64",
                            progressFraction = null,
                        )
                        ArchiveExtractor.extractTarGz(
                            archiveFile = partFile,
                            destDir = rootfsDir,
                            posixOps = posixOps,
                            allowRootfsVirtualAbsoluteSymlinks = true,
                            onStagingReady = { stagingDir ->
                                File(stagingDir, ROOTFS_MARKER_FILE_NAME).writeText(rootfsSpec.sha256)
                            },
                        )
                    } finally {
                        partFile.delete()
                    }
                    if (!rootfsBox64Binary.isFile) {
                        throw ArtifactIntegrityException(
                            "Extracted rootfs is missing /usr/local/bin/box64",
                        )
                    }
                }
            }

            val diagnostics = buildDiagnostics()
            _installState.value = RuntimeInstallState.Ready(diagnostics)
            Result.success(diagnostics)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _installState.value = RuntimeInstallState.Error(t.message ?: "Runtime provisioning failed")
            Result.failure(t)
        }
    }

    override suspend fun ensureOptionalComponent(id: RuntimeArtifactId): Result<Unit> = mutex.withLock {
        try {
            if (id != RuntimeArtifactId.PLAYIT_DAEMON_ARM64) {
                return@withLock Result.failure(
                    IllegalArgumentException("Only PLAYIT_DAEMON_ARM64 is optional on demand: $id"),
                )
            }
            withContext(ioDispatcher) {
                if (playitBinary.isFile) {
                    val currentDigest = ArtifactManifest.sha256Hex(playitBinary)
                    if (ArtifactManifest.constantTimeHashEquals(playitSpec.sha256, currentDigest)) {
                        posixOps.chmod(playitBinary.absolutePath, MODE_OWNER_EXEC)
                        return@withContext
                    }
                }

                playitDir.mkdirs()
                val partFile = downloadVerifiedToPart(
                    spec = playitSpec,
                    targetDir = playitDir,
                    stepLabel = "Downloading Playit agent",
                    updateInstallState = false,
                )
                try {
                    try {
                        Files.move(
                            partFile.toPath(),
                            playitBinary.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE,
                        )
                    } catch (_: IOException) {
                        Files.move(
                            partFile.toPath(),
                            playitBinary.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                    }
                    posixOps.chmod(playitBinary.absolutePath, MODE_OWNER_EXEC)
                } finally {
                    partFile.delete()
                }
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    override suspend fun verifyIntegrity(): Result<RuntimeDiagnostics> = mutex.withLock {
        try {
            withContext(ioDispatcher) {
                if (!hasRequiredNativeBinaries()) {
                    throw ArtifactIntegrityException("Missing PRoot binaries in nativeLibraryDir")
                }
                if (!hasVerifiedRootfs()) {
                    throw ArtifactIntegrityException("Ubuntu rootfs missing or integrity marker invalid")
                }
                if (playitBinary.isFile) {
                    ArtifactManifest.verifyFileSha256(
                        file = playitBinary,
                        expectedSha256Hex = playitSpec.sha256,
                        deleteOnMismatch = true,
                    )
                }
            }
            val diagnostics = buildDiagnostics()
            _installState.value = RuntimeInstallState.Ready(diagnostics)
            Result.success(diagnostics)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            _installState.value = RuntimeInstallState.Error(t.message ?: "Integrity verification failed")
            Result.failure(t)
        }
    }

    override suspend fun resetRuntime(): Result<Unit> = mutex.withLock {
        try {
            withContext(ioDispatcher) {
                if (hasActiveMountsUnder(rootfsDir, mountsFile)) {
                    throw IllegalStateException(
                        "Cannot reset runtime while mounts are active under ${rootfsDir.name}. Stop the server first.",
                    )
                }
                rootfsDir.deleteRecursively()
                playitDir.deleteRecursively()
                runtimeRootDir.listFiles()?.forEach { child ->
                    if (child.name.endsWith(".part") || child.name.contains(".part.") ||
                        child.name.contains(".extract-")
                    ) {
                        child.deleteRecursively()
                    }
                }
            }
            _installState.value = RuntimeInstallState.NotInstalled
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    private suspend fun downloadVerifiedToPart(
        spec: RuntimeAssetSpec,
        targetDir: File,
        stepLabel: String,
        updateInstallState: Boolean = true,
    ): File {
        val url = ArtifactManifest.requireHttpsUrl(
            spec.downloadUrl ?: throw IllegalStateException("No download URL for ${spec.fileName}"),
        )
        targetDir.mkdirs()
        val partFile = File(targetDir, "${spec.fileName}.part.${UUID.randomUUID()}")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            FileOutputStream(partFile).use { fileOut ->
                val hashingOut = object : OutputStream() {
                    override fun write(b: Int) {
                        digest.update(b.toByte())
                        fileOut.write(b)
                    }

                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (len <= 0) return
                        digest.update(b, off, len)
                        fileOut.write(b, off, len)
                    }

                    override fun flush() {
                        fileOut.flush()
                    }
                }
                downloader.downloadToStream(
                    url = url,
                    onProgress = { read, total ->
                        if (updateInstallState) {
                            val denominator = total ?: spec.expectedSizeBytes
                            val fraction = if (denominator != null && denominator > 0L) {
                                (read.toFloat() / denominator.toFloat()).coerceIn(0f, 1f)
                            } else {
                                null
                            }
                            _installState.value = RuntimeInstallState.Installing(
                                step = stepLabel,
                                progressFraction = fraction,
                            )
                        }
                    },
                    output = hashingOut,
                )
                hashingOut.flush()
                fileOut.fd.sync()
            }

            val actualHex = ArtifactManifest.bytesToHex(digest.digest())
            if (!ArtifactManifest.constantTimeHashEquals(spec.sha256, actualHex)) {
                partFile.delete()
                throw ArtifactIntegrityException(
                    "SHA-256 mismatch for ${spec.fileName}: expected ${spec.sha256}, got $actualHex",
                )
            }
            return partFile
        } catch (t: Throwable) {
            partFile.delete()
            if (t is CancellationException) throw t
            throw t
        }
    }

    private fun hasRequiredNativeBinaries(): Boolean {
        return prootBinary.isFile && prootLoaderBinary.isFile
    }

    private fun hasVerifiedRootfs(): Boolean {
        if (!rootfsDir.isDirectory || !rootfsMarkerFile.isFile || !rootfsBox64Binary.isFile) {
            return false
        }
        val storedDigest = runCatching { rootfsMarkerFile.readText().trim() }.getOrNull() ?: return false
        return ArtifactManifest.constantTimeHashEquals(rootfsSpec.sha256, storedDigest)
    }

    private suspend fun buildDiagnostics(): RuntimeDiagnostics {
        diagnosticsProbe?.let { return it.invoke() }
        val pageSize = runCatching { posixOps.sysconfPageSize() }.getOrDefault(4096)
        val abis: Array<String>? = Build.SUPPORTED_ABIS
        val abi = abis?.firstOrNull()?.takeIf { it.isNotBlank() } ?: "arm64-v8a"
        return RuntimeDiagnostics(
            deviceAbi = abi,
            pageSizeBytes = pageSize,
            prootPresent = prootBinary.isFile,
            prootLoaderPresent = prootLoaderBinary.isFile,
            rootfsInstalled = hasVerifiedRootfs(),
            playitInstalled = playitBinary.isFile,
            freeStorageBytes = filesDir.usableSpace.coerceAtLeast(0L),
        )
    }
}
