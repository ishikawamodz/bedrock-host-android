package com.ishikawamodz.bedrockhost.storage

import com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.runtime.AndroidPosixOps
import com.ishikawamodz.bedrockhost.runtime.ArchiveExtractor
import com.ishikawamodz.bedrockhost.runtime.ArchiveLimits
import com.ishikawamodz.bedrockhost.runtime.ArchiveSecurityException
import com.ishikawamodz.bedrockhost.runtime.PosixOps
import com.ishikawamodz.bedrockhost.service.ServerManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

data class WorldEntry(
    val folderName: String,
    val displayName: String,
    val relativePath: String,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
    val isActive: Boolean,
    val hasLevelDat: Boolean,
)

data class ImportedProfileResult(
    val server: ServerInstance,
    val detectedIpv4Port: Int,
    val detectedIpv6Port: Int,
    val strippedBlockedEntries: Int,
)

/**
 * Manages Bedrock worlds (list, switch active `level-name`, duplicate, rename, delete,
 * root-aligned `.mcworld` export with live Hot Backup delegation) and Server Profile
 * operations (disk usage, duplicate, export ZIP, import ZIP stripping blocked secrets/binaries).
 */
class WorldsAndProfileManager(
    private val serverRepository: ServerRepository,
    private val cacheDir: File,
    private val pathGuard: ServerPathGuard,
    private val worldBackupManager: WorldBackupManager,
    private val isServerActive: (serverId: String) -> Boolean = { false },
    private val posixOps: PosixOps = AndroidPosixOps,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val limits: ArchiveLimits = ArchiveLimits(),
) {
    companion object {
        private const val WORLDS_DIR = "worlds"
        private const val DEFAULT_LEVEL_NAME = "Bedrock level"
        private const val EXPORT_STAGING_DIR = "export_staging"
        private const val PROFILE_IMPORT_STAGING_DIR = "profile_import_staging"
        private const val IO_BUFFER_BYTES = 64 * 1024
        private val MINECRAFT_FORMAT_CODE_REGEX = Regex("§.")
        private val BLOCKED_PROFILE_ROOT_NAMES = setOf("keys", "bedrock_server")
        private const val BLOCKED_HIDDEN_PREFIX = ".bedrockhost-"
    }

    suspend fun listWorlds(serverId: String): Result<List<WorldEntry>> = withContext(ioDispatcher) {
        try {
            val serverDir = serverRepository.serverDirectory(serverId)
            val activeLevelName = readActiveLevelName(serverDir)
            val worldsDir = File(serverDir, WORLDS_DIR)
            if (!Files.isDirectory(worldsDir.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                Files.isSymbolicLink(worldsDir.toPath())
            ) {
                return@withContext Result.success(emptyList())
            }

            val entries = worldsDir.listFiles()
                ?.mapNotNull { dir ->
                    currentCoroutineContext().ensureActive()
                    val dirPath = dir.toPath()
                    if (Files.isSymbolicLink(dirPath) ||
                        !Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)
                    ) {
                        return@mapNotNull null
                    }
                    val rel = "$WORLDS_DIR/${dir.name}"
                    if (pathGuard.isBlockedRelativePath(rel)) return@mapNotNull null
                    val displayName = readLevelDisplayName(dir) ?: dir.name
                    val hasLevelDat = File(dir, "level.dat").let { f ->
                        Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                            !Files.isSymbolicLink(f.toPath())
                    }
                    WorldEntry(
                        folderName = dir.name,
                        displayName = displayName,
                        relativePath = rel,
                        sizeBytes = computeDirectoryBytesNoFollow(dir),
                        lastModifiedEpochMs = dir.lastModified(),
                        isActive = dir.name == activeLevelName,
                        hasLevelDat = hasLevelDat,
                    )
                }
                ?.sortedWith(
                    compareByDescending<WorldEntry> { it.isActive }
                        .thenBy { it.displayName.lowercase() },
                )
                ?: emptyList()

            Result.success(entries)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun setActiveWorld(
        serverId: String,
        worldFolderName: String,
    ): Result<Unit> = withContext(ioDispatcher) {
        try {
            if (isServerActive(serverId)) {
                return@withContext Result.failure(
                    IllegalStateException("Stop the server before switching the active world"),
                )
            }
            val safeName = pathGuard.sanitizeDisplayName(worldFolderName)
            val docId = ServerPathGuard.buildDocumentId(serverId, "$WORLDS_DIR/$safeName")
            val worldDoc = pathGuard.resolveDocumentId(docId, requireExists = true)
            if (!Files.isDirectory(worldDoc.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IllegalArgumentException("World folder not found: $safeName")
            }

            val serverDir = serverRepository.serverDirectory(serverId)
            val propsFile = File(serverDir, "server.properties")
            val updated = ServerPropertiesStore.readFile(propsFile).withProperty("level-name", safeName)
            ServerPropertiesStore.writeAtomic(propsFile, updated)
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun duplicateWorld(
        serverId: String,
        worldFolderName: String,
        newFolderName: String? = null,
    ): Result<WorldEntry> = withContext(ioDispatcher) {
        try {
            if (isServerActive(serverId)) {
                return@withContext Result.failure(
                    IllegalStateException("Stop the server before duplicating a world"),
                )
            }
            val safeSource = pathGuard.sanitizeDisplayName(worldFolderName)
            val sourceDoc = pathGuard.resolveDocumentId(
                ServerPathGuard.buildDocumentId(serverId, "$WORLDS_DIR/$safeSource"),
                requireExists = true,
            )
            if (!Files.isDirectory(sourceDoc.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IllegalArgumentException("World not found: $safeSource")
            }

            val worldsDoc = pathGuard.resolveDocumentId(
                ServerPathGuard.buildDocumentId(serverId, WORLDS_DIR),
                requireExists = true,
            )
            val requestedName = newFolderName?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { pathGuard.sanitizeDisplayName(it) }
                ?: allocateUniqueWorldFolderName(worldsDoc, safeSource)
            val targetDoc = pathGuard.resolveChildForCreate(worldsDoc.documentId, requestedName)
            if (Files.exists(targetDoc.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("World already exists: $requestedName")
            }

            copyTreeNoFollow(sourceDoc.file, targetDoc.file)
            pathGuard.assertCanonicalContainment(targetDoc.file)

            val levelNameFile = File(targetDoc.file, "levelname.txt")
            if (Files.isRegularFile(levelNameFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                writeTextAtomically(levelNameFile, requestedName)
            }

            val activeLevel = readActiveLevelName(serverRepository.serverDirectory(serverId))
            Result.success(
                WorldEntry(
                    folderName = requestedName,
                    displayName = readLevelDisplayName(targetDoc.file) ?: requestedName,
                    relativePath = "$WORLDS_DIR/$requestedName",
                    sizeBytes = computeDirectoryBytesNoFollow(targetDoc.file),
                    lastModifiedEpochMs = targetDoc.file.lastModified(),
                    isActive = requestedName == activeLevel,
                    hasLevelDat = File(targetDoc.file, "level.dat").isFile,
                ),
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun renameWorld(
        serverId: String,
        currentFolderName: String,
        newFolderName: String,
    ): Result<WorldEntry> = withContext(ioDispatcher) {
        try {
            if (isServerActive(serverId)) {
                return@withContext Result.failure(
                    IllegalStateException("Stop the server before renaming a world"),
                )
            }
            val safeOld = pathGuard.sanitizeDisplayName(currentFolderName)
            val safeNew = pathGuard.sanitizeDisplayName(newFolderName)
            val sourceDocId = ServerPathGuard.buildDocumentId(serverId, "$WORLDS_DIR/$safeOld")
            val (sourceDoc, targetDoc) = pathGuard.resolveRenameTarget(sourceDocId, safeNew)
            if (!Files.isDirectory(sourceDoc.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IllegalArgumentException("World not found: $safeOld")
            }
            if (Files.exists(targetDoc.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("World already exists: $safeNew")
            }

            try {
                Files.move(sourceDoc.file.toPath(), targetDoc.file.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (_: IOException) {
                Files.move(sourceDoc.file.toPath(), targetDoc.file.toPath())
            }
            pathGuard.assertCanonicalContainment(targetDoc.file)

            val levelNameFile = File(targetDoc.file, "levelname.txt")
            if (Files.isRegularFile(levelNameFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                writeTextAtomically(levelNameFile, safeNew)
            }

            val serverDir = serverRepository.serverDirectory(serverId)
            val activeLevel = readActiveLevelName(serverDir)
            val nowActive = if (activeLevel == safeOld) {
                val propsFile = File(serverDir, "server.properties")
                val updated = ServerPropertiesStore.readFile(propsFile).withProperty("level-name", safeNew)
                ServerPropertiesStore.writeAtomic(propsFile, updated)
                true
            } else {
                safeNew == activeLevel
            }

            Result.success(
                WorldEntry(
                    folderName = safeNew,
                    displayName = readLevelDisplayName(targetDoc.file) ?: safeNew,
                    relativePath = "$WORLDS_DIR/$safeNew",
                    sizeBytes = computeDirectoryBytesNoFollow(targetDoc.file),
                    lastModifiedEpochMs = targetDoc.file.lastModified(),
                    isActive = nowActive,
                    hasLevelDat = File(targetDoc.file, "level.dat").isFile,
                ),
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun deleteWorld(
        serverId: String,
        worldFolderName: String,
    ): Result<Unit> = withContext(ioDispatcher) {
        try {
            if (isServerActive(serverId)) {
                return@withContext Result.failure(
                    IllegalStateException("Stop the server before deleting a world"),
                )
            }
            val safeName = pathGuard.sanitizeDisplayName(worldFolderName)
            val docId = ServerPathGuard.buildDocumentId(serverId, "$WORLDS_DIR/$safeName")
            val worldDoc = pathGuard.resolveDocumentId(docId, requireExists = true)
            if (!Files.isDirectory(worldDoc.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IllegalArgumentException("World not found: $safeName")
            }
            pathGuard.deleteSafely(worldDoc)
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    /**
     * Builds a temporary `.mcworld` ZIP in `cacheDir/export_staging/` with `level.dat`, `db/`,
     * `levelname.txt`, etc. directly at the **ZIP root** (never nested under `worlds/<world>/`).
     *
     * When the server is running and [worldFolderName] is the active world, delegates to
     * [WorldBackupManager.createHotBackup] (`save hold` -> `save query` -> `save resume`),
     * then strips the `worlds/<worldFolderName>/` prefix to the ZIP root.
     */
    suspend fun prepareWorldExportArchive(
        serverId: String,
        worldFolderName: String,
        serverManager: ServerManager? = null,
    ): Result<File> = withContext(ioDispatcher) {
        var stagedFile: File? = null
        try {
            val safeName = pathGuard.sanitizeDisplayName(worldFolderName)
            val docId = ServerPathGuard.buildDocumentId(serverId, "$WORLDS_DIR/$safeName")
            val worldDoc = pathGuard.resolveDocumentId(docId, requireExists = true)
            if (!Files.isDirectory(worldDoc.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IllegalArgumentException("World not found: $safeName")
            }

            val serverDir = serverRepository.serverDirectory(serverId)
            val activeLevel = readActiveLevelName(serverDir)
            val running = isServerActive(serverId)

            val stagingDir = File(cacheDir, EXPORT_STAGING_DIR).apply { mkdirs() }
            val safeFileBase = safeName.replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "world" }
            val outFile = File(stagingDir, "${UUID.randomUUID()}-$safeFileBase.mcworld")
            stagedFile = outFile

            if (running && safeName == activeLevel) {
                val manager = serverManager
                    ?: throw IllegalStateException("Server manager required for live world hot export")
                val hotBackup = worldBackupManager.createHotBackup(serverDir, manager).getOrThrow()
                repackWorldBackupToMcworldRoot(
                    backupZip = hotBackup.entry.file,
                    worldFolderName = safeName,
                    outputMcworld = outFile,
                )
            } else {
                zipDirectoryAtRoot(
                    sourceDir = worldDoc.file,
                    outputZip = outFile,
                    excludeBlockedRootEntries = false,
                    skipUnreadableLockFile = true,
                )
            }

            stagedFile = null
            Result.success(outFile)
        } catch (t: Throwable) {
            stagedFile?.delete()
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun computeServerDiskUsageBytes(serverId: String): Long = withContext(ioDispatcher) {
        val dir = runCatching { serverRepository.serverDirectory(serverId) }.getOrNull()
            ?: return@withContext 0L
        if (!Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            Files.isSymbolicLink(dir.toPath())
        ) {
            return@withContext 0L
        }
        computeDirectoryBytesNoFollow(dir)
    }

    suspend fun duplicateServerProfile(
        sourceServerId: String,
        newName: String,
    ): Result<ServerInstance> = withContext(ioDispatcher) {
        var createdServer: ServerInstance? = null
        try {
            if (isServerActive(sourceServerId)) {
                return@withContext Result.failure(
                    IllegalStateException("Stop the server before duplicating its profile"),
                )
            }
            val snap = serverRepository.snapshot.first()
            val sourceServer = snap.servers.firstOrNull { it.id == sourceServerId }
                ?: return@withContext Result.failure(IllegalArgumentException("Unknown server: $sourceServerId"))
            val sourceDir = serverRepository.serverDirectory(sourceServerId)

            val created = serverRepository.createServer(
                name = newName,
                ipv4Port = sourceServer.ipv4Port,
                ipv6Port = sourceServer.ipv6Port,
                networkMode = sourceServer.networkMode,
                box64Preset = sourceServer.box64Preset,
            ).getOrThrow()
            createdServer = created

            val targetDir = serverRepository.serverDirectory(created.id)
            copyProfileTreeExcludingBlocked(sourceDir, targetDir)

            val sourceSettings = snap.settingsFor(sourceServerId)
            serverRepository.updateServerSettings(created.id) { sourceSettings }

            createdServer = null
            Result.success(created)
        } catch (t: Throwable) {
            createdServer?.let { serverRepository.deleteServer(it.id, activeRunningServerId = null) }
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun prepareProfileExportZip(serverId: String): Result<File> = withContext(ioDispatcher) {
        var stagedFile: File? = null
        try {
            if (isServerActive(serverId)) {
                return@withContext Result.failure(
                    IllegalStateException("Stop the server before exporting its profile"),
                )
            }
            val snap = serverRepository.snapshot.first()
            val server = snap.servers.firstOrNull { it.id == serverId }
                ?: return@withContext Result.failure(IllegalArgumentException("Unknown server: $serverId"))
            val serverDir = serverRepository.serverDirectory(serverId)
            if (!Files.isDirectory(serverDir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Server directory does not exist")
            }

            val stagingDir = File(cacheDir, EXPORT_STAGING_DIR).apply { mkdirs() }
            val safeBase = server.name.replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { server.id }
            val outFile = File(stagingDir, "${UUID.randomUUID()}-$safeBase-profile.zip")
            stagedFile = outFile

            zipDirectoryAtRoot(
                sourceDir = serverDir,
                outputZip = outFile,
                excludeBlockedRootEntries = true,
                skipUnreadableLockFile = false,
            )

            stagedFile = null
            Result.success(outFile)
        } catch (t: Throwable) {
            stagedFile?.delete()
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun importServerProfileZip(
        zipFile: File,
        newProfileName: String,
    ): Result<ImportedProfileResult> = withContext(ioDispatcher) {
        val stagingRoot = File(cacheDir, PROFILE_IMPORT_STAGING_DIR).apply { mkdirs() }
        val stagingDir = File(stagingRoot, "profile-${UUID.randomUUID()}")
        var createdServer: ServerInstance? = null
        try {
            if (!Files.isRegularFile(zipFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Profile archive not found: ${zipFile.name}")
            }
            val cleanName = newProfileName.trim()
            if (cleanName.isEmpty() || cleanName.length > ServerRepository.MAX_SERVER_NAME_LENGTH) {
                throw IllegalArgumentException(
                    "Profile name must be 1–${ServerRepository.MAX_SERVER_NAME_LENGTH} characters",
                )
            }

            ArchiveExtractor.extractZip(
                archiveFile = zipFile,
                destDir = stagingDir,
                posixOps = posixOps,
                limits = limits,
            )

            val contentRoot = unwrapSingleProfileFolder(stagingDir)
            val strippedCount = stripBlockedAndSymlinkEntries(contentRoot, isProfileRoot = true)

            val propsFile = File(contentRoot, "server.properties")
            val propsDoc = if (Files.isRegularFile(propsFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                ServerPropertiesStore.readFile(propsFile)
            } else {
                null
            }
            val ipv4 = propsDoc?.get("server-port")?.trim()?.toIntOrNull()
                ?.takeIf { it in 1..65535 } ?: 19132
            val rawIpv6 = propsDoc?.get("server-portv6")?.trim()?.toIntOrNull()
                ?.takeIf { it in 1..65535 }
            val ipv6 = when {
                rawIpv6 != null && rawIpv6 != ipv4 -> rawIpv6
                ipv4 != 19133 -> 19133
                else -> 19134
            }

            val created = serverRepository.createServer(
                name = cleanName,
                ipv4Port = ipv4,
                ipv6Port = ipv6,
            ).getOrThrow()
            createdServer = created

            val targetServerDir = serverRepository.serverDirectory(created.id)
            copyProfileTreeExcludingBlocked(contentRoot, targetServerDir)

            createdServer = null
            Result.success(
                ImportedProfileResult(
                    server = created,
                    detectedIpv4Port = ipv4,
                    detectedIpv6Port = ipv6,
                    strippedBlockedEntries = strippedCount,
                ),
            )
        } catch (t: Throwable) {
            createdServer?.let { serverRepository.deleteServer(it.id, activeRunningServerId = null) }
            if (t is CancellationException) throw t
            Result.failure(t)
        } finally {
            deleteTreeNoFollow(stagingDir)
        }
    }

    private suspend fun repackWorldBackupToMcworldRoot(
        backupZip: File,
        worldFolderName: String,
        outputMcworld: File,
    ) {
        val prefix = "$WORLDS_DIR/$worldFolderName/"
        val buffer = ByteArray(IO_BUFFER_BYTES)
        var copiedEntries = 0
        var totalBytes = 0L

        FileOutputStream(outputMcworld).use { fos ->
            ZipArchiveOutputStream(fos).use { zos ->
                ZipFile.builder().setFile(backupZip).get().use { zf ->
                    val entries = zf.entries
                    while (entries.hasMoreElements()) {
                        currentCoroutineContext().ensureActive()
                        val entry = entries.nextElement()
                        if (entry.isUnixSymlink) continue
                        val normalized = entry.name.replace('\\', '/').trimStart('/')
                        if (!normalized.startsWith(prefix)) continue
                        val stripped = normalized.removePrefix(prefix)
                        if (stripped.isEmpty()) continue
                        if (stripped.contains("..") || stripped.contains('\u0000')) continue

                        if (entry.isDirectory || stripped.endsWith("/")) {
                            val dirName = if (stripped.endsWith("/")) stripped else "$stripped/"
                            zos.putArchiveEntry(ZipArchiveEntry(dirName))
                            zos.closeArchiveEntry()
                        } else {
                            val outEntry = ZipArchiveEntry(stripped).apply {
                                if (entry.size >= 0L) size = entry.size
                            }
                            zos.putArchiveEntry(outEntry)
                            zf.getInputStream(entry).use { input ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    if (read == 0) continue
                                    totalBytes += read
                                    if (totalBytes > limits.maxTotalBytes) {
                                        throw ArchiveSecurityException("World export exceeds max size cap")
                                    }
                                    zos.write(buffer, 0, read)
                                }
                            }
                            zos.closeArchiveEntry()
                            copiedEntries += 1
                        }
                    }
                }
                zos.finish()
                zos.flush()
                fos.fd.sync()
            }
        }
        if (copiedEntries == 0) {
            throw IOException("Hot backup did not contain any files for world '$worldFolderName'")
        }
    }

    private suspend fun zipDirectoryAtRoot(
        sourceDir: File,
        outputZip: File,
        excludeBlockedRootEntries: Boolean,
        skipUnreadableLockFile: Boolean,
    ) {
        val canonicalRoot = sourceDir.canonicalFile.toPath()
        val buffer = ByteArray(IO_BUFFER_BYTES)
        var totalBytes = 0L
        var entryCount = 0

        FileOutputStream(outputZip).use { fos ->
            ZipArchiveOutputStream(fos).use { zos ->
                sourceDir.walkTopDown()
                    .onEnter { dir ->
                        if (dir == sourceDir) return@onEnter true
                        val dirPath = dir.toPath()
                        if (Files.isSymbolicLink(dirPath)) return@onEnter false
                        val canonicalDir = dir.canonicalFile.toPath()
                        if (!canonicalDir.startsWith(canonicalRoot)) return@onEnter false
                        val rel = canonicalRoot.relativize(canonicalDir).toString().replace('\\', '/')
                        if (excludeBlockedRootEntries && isBlockedProfileRelativePath(rel)) return@onEnter false
                        true
                    }
                    .forEach { file ->
                        currentCoroutineContext().ensureActive()
                        if (file == sourceDir) return@forEach
                        val path = file.toPath()
                        if (Files.isSymbolicLink(path)) return@forEach
                        val canonical = file.canonicalFile.toPath()
                        if (!canonical.startsWith(canonicalRoot)) return@forEach

                        val rel = canonicalRoot.relativize(canonical).toString().replace('\\', '/')
                        if (excludeBlockedRootEntries && isBlockedProfileRelativePath(rel)) return@forEach

                        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                            entryCount += 1
                            if (entryCount > limits.maxEntryCount) {
                                throw ArchiveSecurityException("Archive exceeds max entry count")
                            }
                            zos.putArchiveEntry(ZipArchiveEntry("$rel/"))
                            zos.closeArchiveEntry()
                        } else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                            entryCount += 1
                            if (entryCount > limits.maxEntryCount) {
                                throw ArchiveSecurityException("Archive exceeds max entry count")
                            }
                            if (skipUnreadableLockFile && file.name == "LOCK") {
                                val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@forEach
                                val zipEntry = ZipArchiveEntry(rel).apply { size = bytes.size.toLong() }
                                zos.putArchiveEntry(zipEntry)
                                zos.write(bytes)
                                zos.closeArchiveEntry()
                                totalBytes += bytes.size
                                return@forEach
                            }
                            val zipEntry = ZipArchiveEntry(rel).apply { size = file.length().coerceAtLeast(0L) }
                            zos.putArchiveEntry(zipEntry)
                            FileInputStream(file).use { input ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    if (read == 0) continue
                                    totalBytes += read
                                    if (totalBytes > limits.maxTotalBytes) {
                                        throw ArchiveSecurityException("Archive exceeds max size cap")
                                    }
                                    zos.write(buffer, 0, read)
                                }
                            }
                            zos.closeArchiveEntry()
                        }
                    }
                zos.finish()
                zos.flush()
                fos.fd.sync()
            }
        }
    }

    private fun unwrapSingleProfileFolder(stagingDir: File): File {
        if (File(stagingDir, "server.properties").isFile || File(stagingDir, WORLDS_DIR).isDirectory) {
            return stagingDir
        }
        val meaningful = stagingDir.listFiles()
            ?.filter { it.name != "__MACOSX" && it.name != ".DS_Store" }
            ?: emptyList()
        if (meaningful.size == 1 &&
            Files.isDirectory(meaningful[0].toPath(), LinkOption.NOFOLLOW_LINKS) &&
            !Files.isSymbolicLink(meaningful[0].toPath())
        ) {
            return meaningful[0]
        }
        return stagingDir
    }

    private fun stripBlockedAndSymlinkEntries(dir: File, isProfileRoot: Boolean): Int {
        var stripped = 0
        val children = dir.listFiles() ?: return 0
        for (child in children) {
            val childPath = child.toPath()
            val isSymlink = Files.isSymbolicLink(childPath)
            val isBlocked = (isProfileRoot && child.name in BLOCKED_PROFILE_ROOT_NAMES) ||
                child.name.startsWith(BLOCKED_HIDDEN_PREFIX) ||
                child.name == "__MACOSX" ||
                child.name == ".DS_Store"
            if (isSymlink || isBlocked) {
                deleteTreeNoFollow(child)
                stripped += 1
            } else if (Files.isDirectory(childPath, LinkOption.NOFOLLOW_LINKS)) {
                stripped += stripBlockedAndSymlinkEntries(child, isProfileRoot = false)
            }
        }
        return stripped
    }

    private fun isBlockedProfileRelativePath(rel: String): Boolean {
        val segments = rel.split('/')
        if (segments.isEmpty()) return false
        if (segments[0] in BLOCKED_PROFILE_ROOT_NAMES) return true
        return segments.any { it.startsWith(BLOCKED_HIDDEN_PREFIX) }
    }

    private suspend fun copyProfileTreeExcludingBlocked(sourceRoot: File, targetRoot: File) {
        val canonicalSrcRoot = sourceRoot.canonicalFile.toPath()
        targetRoot.mkdirs()
        val buffer = ByteArray(IO_BUFFER_BYTES)

        suspend fun walk(srcDir: File, dstDir: File) {
            val children = srcDir.listFiles() ?: return
            for (child in children) {
                currentCoroutineContext().ensureActive()
                val childPath = child.toPath()
                if (Files.isSymbolicLink(childPath)) continue
                val canonicalChild = child.canonicalFile.toPath()
                if (!canonicalChild.startsWith(canonicalSrcRoot)) continue
                val rel = canonicalSrcRoot.relativize(canonicalChild).toString().replace('\\', '/')
                if (isBlockedProfileRelativePath(rel)) continue

                val dstChild = File(dstDir, child.name)
                if (Files.isDirectory(childPath, LinkOption.NOFOLLOW_LINKS)) {
                    dstChild.mkdirs()
                    pathGuard.assertCanonicalContainment(dstChild)
                    walk(child, dstChild)
                } else if (Files.isRegularFile(childPath, LinkOption.NOFOLLOW_LINKS)) {
                    dstChild.parentFile?.mkdirs()
                    FileInputStream(child).use { input ->
                        FileOutputStream(dstChild).use { fos ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read == 0) continue
                                fos.write(buffer, 0, read)
                            }
                            fos.flush()
                            fos.fd.sync()
                        }
                    }
                    pathGuard.assertCanonicalContainment(dstChild)
                }
            }
        }
        walk(sourceRoot, targetRoot)
    }

    private suspend fun copyTreeNoFollow(source: File, target: File) {
        val srcPath = source.toPath()
        if (Files.isSymbolicLink(srcPath)) return
        if (Files.isDirectory(srcPath, LinkOption.NOFOLLOW_LINKS)) {
            if (!target.exists() && !target.mkdirs()) {
                throw IOException("Failed to create directory: ${target.name}")
            }
            source.listFiles()?.forEach { child ->
                currentCoroutineContext().ensureActive()
                copyTreeNoFollow(child, File(target, child.name))
            }
        } else if (Files.isRegularFile(srcPath, LinkOption.NOFOLLOW_LINKS)) {
            target.parentFile?.mkdirs()
            val buffer = ByteArray(IO_BUFFER_BYTES)
            FileInputStream(source).use { input ->
                FileOutputStream(target).use { fos ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        fos.write(buffer, 0, read)
                    }
                    fos.flush()
                    fos.fd.sync()
                }
            }
        }
    }

    private fun allocateUniqueWorldFolderName(worldsDoc: ResolvedDocument, baseName: String): String {
        for (i in 1..999) {
            val suffix = if (i == 1) " Copy" else " Copy ($i)"
            val maxBase = (ServerPathGuard.MAX_DISPLAY_NAME_LENGTH - suffix.length).coerceAtLeast(1)
            val candidate = "${baseName.take(maxBase)}$suffix"
            val resolved = pathGuard.resolveChildForCreate(worldsDoc.documentId, candidate)
            if (!Files.exists(resolved.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                return candidate
            }
        }
        throw IOException("Unable to allocate unique world folder name for $baseName")
    }

    private fun readActiveLevelName(serverDir: File): String {
        val propsFile = File(serverDir, "server.properties")
        if (!Files.isRegularFile(propsFile.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            Files.isSymbolicLink(propsFile.toPath())
        ) {
            return DEFAULT_LEVEL_NAME
        }
        return runCatching { ServerPropertiesStore.readFile(propsFile)["level-name"]?.trim() }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_LEVEL_NAME
    }

    private fun readLevelDisplayName(worldDir: File): String? {
        val levelNameFile = File(worldDir, "levelname.txt")
        if (!Files.isRegularFile(levelNameFile.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            Files.isSymbolicLink(levelNameFile.toPath())
        ) {
            return null
        }
        return runCatching {
            levelNameFile.readLines(StandardCharsets.UTF_8)
                .firstOrNull { it.isNotBlank() }
                ?.replace(MINECRAFT_FORMAT_CODE_REGEX, "")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun computeDirectoryBytesNoFollow(root: File): Long {
        val rootPath = root.toPath()
        if (Files.isSymbolicLink(rootPath)) return 0L
        if (Files.isRegularFile(rootPath, LinkOption.NOFOLLOW_LINKS)) {
            return root.length().coerceAtLeast(0L)
        }
        if (!Files.isDirectory(rootPath, LinkOption.NOFOLLOW_LINKS)) return 0L
        var total = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                val childPath = child.toPath()
                if (Files.isSymbolicLink(childPath)) continue
                if (Files.isDirectory(childPath, LinkOption.NOFOLLOW_LINKS)) {
                    stack.addLast(child)
                } else if (Files.isRegularFile(childPath, LinkOption.NOFOLLOW_LINKS)) {
                    total += child.length().coerceAtLeast(0L)
                }
            }
        }
        return total
    }

    private fun writeTextAtomically(targetFile: File, text: String) {
        val parent = targetFile.parentFile ?: return
        val part = File(parent, ".${targetFile.name}.part.${UUID.randomUUID()}")
        try {
            FileOutputStream(part).use { fos ->
                fos.write(text.toByteArray(StandardCharsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            try {
                Files.move(
                    part.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: IOException) {
                Files.move(
                    part.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } finally {
            part.delete()
        }
    }

    private fun deleteTreeNoFollow(target: File) {
        val path = target.toPath()
        if (Files.isSymbolicLink(path)) {
            Files.deleteIfExists(path)
            return
        }
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            target.listFiles()?.forEach { child -> deleteTreeNoFollow(child) }
        }
        target.delete()
    }
}
