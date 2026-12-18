package com.ishikawamodz.bedrockhost.storage

import com.ishikawamodz.bedrockhost.runtime.AndroidPosixOps
import com.ishikawamodz.bedrockhost.runtime.ArchiveExtractor
import com.ishikawamodz.bedrockhost.runtime.ArchiveLimits
import com.ishikawamodz.bedrockhost.runtime.ArchiveSecurityException
import com.ishikawamodz.bedrockhost.runtime.PosixOps
import com.ishikawamodz.bedrockhost.service.ConsoleRingBuffer
import com.ishikawamodz.bedrockhost.service.ServerManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

data class BackupEntry(
    val fileName: String,
    val file: File,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
    val isPreUpgrade: Boolean,
)

data class BackupResult(
    val entry: BackupEntry,
    val isHotBackup: Boolean,
    val filesBackedUp: Int,
    val prunedCount: Int,
)

internal data class HotBackupFileSpec(
    val relativePath: String,
    val byteLength: Long,
)

/**
 * Manages cold and true BDS hot world backups (`save hold` -> `save query` -> bounded copy ->
 * guaranteed `save resume`), retention pruning (`backup-*.zip`, never touching `pre-upgrade-*.zip`),
 * listing, deletion, and safe stopped-only restore via [ArchiveExtractor.extractZip].
 */
class WorldBackupManager(
    private val posixOps: PosixOps = AndroidPosixOps,
    private val nowEpochMs: () -> Long = { System.currentTimeMillis() },
    private val maxBackups: Int = DEFAULT_MAX_BACKUPS,
    private val hotSaveQueryTimeoutMs: Long = DEFAULT_HOT_SAVE_QUERY_TIMEOUT_MS,
    private val hotSavePollIntervalMs: Long = DEFAULT_HOT_SAVE_POLL_INTERVAL_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val limits: ArchiveLimits = ArchiveLimits(),
    private val prepareFilesForHotBackupRead: (suspend (File) -> Unit)? = null,
) {
    private val hotBackupMutex = Mutex()

    init {
        require(maxBackups > 0) { "maxBackups must be positive" }
        require(hotSaveQueryTimeoutMs > 0L) { "hotSaveQueryTimeoutMs must be positive" }
        require(hotSavePollIntervalMs > 0L) { "hotSavePollIntervalMs must be positive" }
    }

    companion object {
        const val DEFAULT_MAX_BACKUPS = 5
        const val DEFAULT_HOT_SAVE_QUERY_TIMEOUT_MS = 15_000L
        const val DEFAULT_HOT_SAVE_POLL_INTERVAL_MS = 350L

        private const val WORLDS_DIR = "worlds"
        private const val BACKUPS_DIR = "backups"
        private const val SAVE_READY_MARKER = "Data saved. Files are now ready to be copied."

        private val MANAGED_BACKUP_REGEX = Regex("^backup-.*\\.zip$")
        private val PRE_UPGRADE_BACKUP_REGEX = Regex("^pre-upgrade-.*\\.zip$")
        private val WORLD_DB_REL_REGEX = Regex("^[^/]+/db(?:/.*)?$")
        private val BDS_LOG_PREFIX_REGEX = Regex("^\\[[^\\]]+]\\s*")

        internal fun parseSaveQueryManifest(lines: List<String>): List<HotBackupFileSpec>? {
            var markerIndex = -1
            var trailingOnMarkerLine = ""
            for (i in lines.indices) {
                val idx = lines[i].indexOf(SAVE_READY_MARKER, ignoreCase = true)
                if (idx >= 0) {
                    markerIndex = i
                    trailingOnMarkerLine = lines[i].substring(idx + SAVE_READY_MARKER.length).trim()
                }
            }
            if (markerIndex < 0) return null

            val candidateLines = mutableListOf<String>()
            if (trailingOnMarkerLine.isNotEmpty()) {
                candidateLines += trailingOnMarkerLine
            }
            for (i in (markerIndex + 1) until lines.size) {
                val stripped = lines[i].replace(BDS_LOG_PREFIX_REGEX, "").trim()
                if (stripped.isNotEmpty()) {
                    candidateLines += stripped
                }
            }

            val parsed = mutableListOf<HotBackupFileSpec>()
            for (line in candidateLines) {
                val tokens = line.split(',')
                var matchedAnyInLine = false
                for (rawToken in tokens) {
                    val token = rawToken.trim()
                    if (token.isEmpty()) continue
                    val colonIdx = token.lastIndexOf(':')
                    if (colonIdx <= 0 || colonIdx == token.lastIndex) continue
                    val relPath = token.substring(0, colonIdx).trim()
                    val length = token.substring(colonIdx + 1).trim().toLongOrNull() ?: continue
                    if (relPath.isEmpty() || length < 0L) continue
                    // Exclude log timestamps or unrelated lines where path lacks file-like characters
                    if (relPath.contains('\u0000') || relPath.contains('\\')) continue
                    parsed += HotBackupFileSpec(relativePath = relPath, byteLength = length)
                    matchedAnyInLine = true
                }
                // Stop scanning once we've collected the manifest line block
                if (parsed.isNotEmpty() && !matchedAnyInLine) {
                    break
                }
            }

            return parsed.takeIf { it.isNotEmpty() }
        }
    }

    suspend fun createBackup(
        serverId: String,
        serverDir: File,
        serverManager: ServerManager,
    ): Result<BackupResult> {
        return if (serverManager.isServerActive(serverId)) {
            createHotBackup(serverDir, serverManager)
        } else {
            createColdBackup(serverDir)
        }
    }

    suspend fun createColdBackup(serverDir: File): Result<BackupResult> = withContext(ioDispatcher) {
        try {
            val worldsDir = requireSafeWorldsDir(serverDir)
            if (worldsDir.listFiles().isNullOrEmpty()) {
                return@withContext Result.failure(IllegalStateException("No worlds found to back up"))
            }
            val backupsDir = ensureSafeBackupsDir(serverDir)
            val targetZip = allocateBackupFile(backupsDir)
            val tempZip = File(backupsDir, "${targetZip.name}.${UUID.randomUUID()}.zip.part")
            val canonicalWorlds = worldsDir.canonicalFile.toPath()

            var filesBackedUp = 0
            try {
                FileOutputStream(tempZip).use { fos ->
                    ZipArchiveOutputStream(fos).use { zos ->
                        worldsDir.walkTopDown()
                            .onEnter { dir -> !Files.isSymbolicLink(dir.toPath()) }
                            .forEach { entryFile ->
                                if (entryFile == worldsDir) return@forEach
                                val entryPath = entryFile.toPath()
                                if (Files.isSymbolicLink(entryPath)) return@forEach
                                val canonicalEntry = entryFile.canonicalFile.toPath()
                                if (!canonicalEntry.startsWith(canonicalWorlds)) return@forEach

                                val rel = canonicalWorlds.relativize(canonicalEntry).toString()
                                    .replace('\\', '/')
                                if (Files.isDirectory(entryPath, LinkOption.NOFOLLOW_LINKS)) {
                                    val dirEntry = ZipArchiveEntry("$WORLDS_DIR/$rel/")
                                    zos.putArchiveEntry(dirEntry)
                                    zos.closeArchiveEntry()
                                } else if (Files.isRegularFile(entryPath, LinkOption.NOFOLLOW_LINKS)) {
                                    val fileEntry = ZipArchiveEntry("$WORLDS_DIR/$rel")
                                    fileEntry.size = entryFile.length()
                                    zos.putArchiveEntry(fileEntry)
                                    FileInputStream(entryFile).use { input -> input.copyTo(zos) }
                                    zos.closeArchiveEntry()
                                    filesBackedUp += 1
                                }
                            }
                        zos.finish()
                        zos.flush()
                        fos.fd.sync()
                    }
                }
                moveAtomically(tempZip, targetZip)
                targetZip.setLastModified(nowEpochMs())
            } finally {
                tempZip.delete()
            }

            val pruned = pruneOldBackups(backupsDir)
            Result.success(
                BackupResult(
                    entry = toBackupEntry(targetZip),
                    isHotBackup = false,
                    filesBackedUp = filesBackedUp,
                    prunedCount = pruned,
                ),
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun createHotBackup(
        serverDir: File,
        serverManager: ServerManager,
    ): Result<BackupResult> = hotBackupMutex.withLock {
        withContext(ioDispatcher) {
            val worldsDir = try {
                requireSafeWorldsDir(serverDir)
            } catch (t: Throwable) {
                return@withContext Result.failure(t)
            }

            val startSeq = serverManager.consoleBuffer.snapshot().lastOrNull()?.sequenceId ?: 0L
            val holdResult = serverManager.sendCommand("save hold")
            if (holdResult.isFailure) {
                return@withContext Result.failure(
                    holdResult.exceptionOrNull() ?: IOException("Failed to send 'save hold' to server"),
                )
            }

            var tempZip: File? = null
            try {
                val manifest = try {
                    awaitSaveQueryManifest(serverManager, startSeq)
                } catch (e: TimeoutCancellationException) {
                    throw IOException(
                        "Timed out waiting for BDS 'save query' readiness after ${hotSaveQueryTimeoutMs}ms",
                        e,
                    )
                }
                prepareFilesForHotBackupRead?.let { prepare ->
                    runCatching { prepare(worldsDir) }
                }

                val backupsDir = ensureSafeBackupsDir(serverDir)
                val targetZip = allocateBackupFile(backupsDir)
                val partFile = File(backupsDir, "${targetZip.name}.${UUID.randomUUID()}.zip.part")
                tempZip = partFile
                val canonicalWorlds = worldsDir.canonicalFile
                val canonicalWorldsPath = canonicalWorlds.toPath()

                var filesBackedUp = 0
                val includedZipPaths = HashSet<String>()

                FileOutputStream(partFile).use { fos ->
                    ZipArchiveOutputStream(fos).use { zos ->
                        // 1. Copy every BDS manifest entry truncated to its exact reported byteLength.
                        for (spec in manifest) {
                            val normalizedRel = spec.relativePath
                                .trimStart('/')
                                .removePrefix("$WORLDS_DIR/")
                            val sourceFile = try {
                                ArchiveExtractor.safeResolve(
                                    destDir = canonicalWorlds,
                                    entryName = normalizedRel,
                                    allowDotPrefix = false,
                                )
                            } catch (_: ArchiveSecurityException) {
                                continue
                            }
                            val sourcePath = sourceFile.toPath()
                            if (Files.isSymbolicLink(sourcePath) ||
                                !Files.isRegularFile(sourcePath, LinkOption.NOFOLLOW_LINKS)
                            ) {
                                continue
                            }
                            val canonicalSrc = sourceFile.canonicalFile.toPath()
                            if (!canonicalSrc.startsWith(canonicalWorldsPath)) continue

                            val rel = canonicalWorldsPath.relativize(canonicalSrc).toString()
                                .replace('\\', '/')
                            val zipPath = "$WORLDS_DIR/$rel"
                            if (!includedZipPaths.add(zipPath)) continue

                            val bytesToCopy = minOf(sourceFile.length().coerceAtLeast(0L), spec.byteLength)
                            val zipEntry = ZipArchiveEntry(zipPath).apply {
                                size = bytesToCopy
                            }
                            zos.putArchiveEntry(zipEntry)
                            copyExactBytes(sourceFile, zos, bytesToCopy)
                            zos.closeArchiveEntry()
                            filesBackedUp += 1
                        }

                        // 2. Include non-db world metadata (levelname.txt, world_*_packs.json, etc.) if not listed.
                        worldsDir.walkTopDown()
                            .onEnter { dir -> !Files.isSymbolicLink(dir.toPath()) }
                            .forEach { entryFile ->
                                if (entryFile == worldsDir) return@forEach
                                val entryPath = entryFile.toPath()
                                if (Files.isSymbolicLink(entryPath)) return@forEach
                                if (!Files.isRegularFile(entryPath, LinkOption.NOFOLLOW_LINKS)) return@forEach
                                val canonicalEntry = entryFile.canonicalFile.toPath()
                                if (!canonicalEntry.startsWith(canonicalWorldsPath)) return@forEach

                                val rel = canonicalWorldsPath.relativize(canonicalEntry).toString()
                                    .replace('\\', '/')
                                if (WORLD_DB_REL_REGEX.matches(rel)) return@forEach

                                val zipPath = "$WORLDS_DIR/$rel"
                                if (!includedZipPaths.add(zipPath)) return@forEach

                                val zipEntry = ZipArchiveEntry(zipPath).apply {
                                    size = entryFile.length()
                                }
                                zos.putArchiveEntry(zipEntry)
                                FileInputStream(entryFile).use { input -> input.copyTo(zos) }
                                zos.closeArchiveEntry()
                                filesBackedUp += 1
                            }

                        zos.finish()
                        zos.flush()
                        fos.fd.sync()
                    }
                }

                moveAtomically(partFile, targetZip)
                targetZip.setLastModified(nowEpochMs())
                val pruned = pruneOldBackups(backupsDir)
                Result.success(
                    BackupResult(
                        entry = toBackupEntry(targetZip),
                        isHotBackup = true,
                        filesBackedUp = filesBackedUp,
                        prunedCount = pruned,
                    ),
                )
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                Result.failure(t)
            } finally {
                tempZip?.delete()
                withContext(NonCancellable) {
                    runCatching { serverManager.sendCommand("save resume") }
                }
            }
        }
    }

    /**
     * Captures a live, zero-pollution root-aligned `.mcworld` snapshot of [targetWorldFolderName]
     * directly into [outputZipFile] using BDS `save hold` -> `save query` -> bounded copy ->
     * guaranteed `NonCancellable` `save resume`, without writing into `<serverDir>/backups/`
     * or pruning user backups. Serialized via [hotBackupMutex].
     */
    suspend fun createHotWorldSnapshotToFile(
        serverDir: File,
        serverManager: ServerManager,
        targetWorldFolderName: String,
        outputZipFile: File,
    ): Result<Int> = hotBackupMutex.withLock {
        withContext(ioDispatcher) {
            val worldsDir = try {
                requireSafeWorldsDir(serverDir)
            } catch (t: Throwable) {
                return@withContext Result.failure(t)
            }

            if (targetWorldFolderName.isBlank() ||
                targetWorldFolderName.contains('/') ||
                targetWorldFolderName.contains('\\') ||
                targetWorldFolderName.contains('\u0000') ||
                targetWorldFolderName == "." ||
                targetWorldFolderName == ".."
            ) {
                return@withContext Result.failure(
                    ArchiveSecurityException("Invalid world folder name: $targetWorldFolderName"),
                )
            }

            val canonicalWorlds = worldsDir.canonicalFile
            val canonicalWorldsPath = canonicalWorlds.toPath()
            val targetWorldDir = File(canonicalWorlds, targetWorldFolderName)
            if (Files.isSymbolicLink(targetWorldDir.toPath()) ||
                !Files.isDirectory(targetWorldDir.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) {
                return@withContext Result.failure(
                    IllegalArgumentException("World folder not found: $targetWorldFolderName"),
                )
            }
            val canonicalTargetWorld = targetWorldDir.canonicalFile
            val canonicalTargetWorldPath = canonicalTargetWorld.toPath()
            if (!canonicalTargetWorldPath.startsWith(canonicalWorldsPath) ||
                canonicalTargetWorldPath == canonicalWorldsPath
            ) {
                return@withContext Result.failure(
                    ArchiveSecurityException("World folder escapes worlds directory: $targetWorldFolderName"),
                )
            }

            val startSeq = serverManager.consoleBuffer.snapshot().lastOrNull()?.sequenceId ?: 0L
            val holdResult = serverManager.sendCommand("save hold")
            if (holdResult.isFailure) {
                return@withContext Result.failure(
                    holdResult.exceptionOrNull() ?: IOException("Failed to send 'save hold' to server"),
                )
            }

            var tempZip: File? = null
            try {
                val manifest = try {
                    awaitSaveQueryManifest(serverManager, startSeq)
                } catch (e: TimeoutCancellationException) {
                    throw IOException(
                        "Timed out waiting for BDS 'save query' readiness after ${hotSaveQueryTimeoutMs}ms",
                        e,
                    )
                }
                prepareFilesForHotBackupRead?.let { prepare ->
                    runCatching { prepare(canonicalTargetWorld) }
                }

                val outParent = outputZipFile.parentFile ?: serverDir
                outParent.mkdirs()
                val partFile = File(outParent, "${outputZipFile.name}.${UUID.randomUUID()}.part")
                tempZip = partFile

                var filesWritten = 0
                val includedZipPaths = HashSet<String>()
                val targetPrefix = "$targetWorldFolderName/"

                FileOutputStream(partFile).use { fos ->
                    ZipArchiveOutputStream(fos).use { zos ->
                        // 1. Copy ONLY targetWorldFolderName's manifest files directly at ZIP root.
                        for (spec in manifest) {
                            val normalizedRel = spec.relativePath
                                .trimStart('/')
                                .removePrefix("$WORLDS_DIR/")
                            if (!normalizedRel.startsWith(targetPrefix)) continue
                            val relInsideWorldCandidate = normalizedRel.removePrefix(targetPrefix)
                            if (relInsideWorldCandidate.isEmpty()) continue

                            val sourceFile = try {
                                ArchiveExtractor.safeResolve(
                                    destDir = canonicalTargetWorld,
                                    entryName = relInsideWorldCandidate,
                                    allowDotPrefix = false,
                                )
                            } catch (_: ArchiveSecurityException) {
                                continue
                            }
                            val sourcePath = sourceFile.toPath()
                            if (Files.isSymbolicLink(sourcePath) ||
                                !Files.isRegularFile(sourcePath, LinkOption.NOFOLLOW_LINKS)
                            ) {
                                continue
                            }
                            val canonicalSrc = sourceFile.canonicalFile.toPath()
                            if (!canonicalSrc.startsWith(canonicalTargetWorldPath)) continue

                            val zipPath = canonicalTargetWorldPath.relativize(canonicalSrc)
                                .toString()
                                .replace('\\', '/')
                            if (!includedZipPaths.add(zipPath)) continue

                            val bytesToCopy = minOf(sourceFile.length().coerceAtLeast(0L), spec.byteLength)
                            val zipEntry = ZipArchiveEntry(zipPath).apply {
                                size = bytesToCopy
                            }
                            zos.putArchiveEntry(zipEntry)
                            copyExactBytes(sourceFile, zos, bytesToCopy)
                            zos.closeArchiveEntry()
                            filesWritten += 1
                        }

                        // 2. Include non-db metadata from targetWorldFolderName directly at ZIP root.
                        canonicalTargetWorld.walkTopDown()
                            .onEnter { dir -> !Files.isSymbolicLink(dir.toPath()) }
                            .forEach { entryFile ->
                                if (entryFile == canonicalTargetWorld) return@forEach
                                val entryPath = entryFile.toPath()
                                if (Files.isSymbolicLink(entryPath)) return@forEach
                                if (!Files.isRegularFile(entryPath, LinkOption.NOFOLLOW_LINKS)) return@forEach
                                val canonicalEntry = entryFile.canonicalFile.toPath()
                                if (!canonicalEntry.startsWith(canonicalTargetWorldPath)) return@forEach

                                val zipPath = canonicalTargetWorldPath.relativize(canonicalEntry)
                                    .toString()
                                    .replace('\\', '/')
                                if (zipPath == "db" || zipPath.startsWith("db/")) return@forEach
                                if (!includedZipPaths.add(zipPath)) return@forEach

                                val zipEntry = ZipArchiveEntry(zipPath).apply {
                                    size = entryFile.length().coerceAtLeast(0L)
                                }
                                zos.putArchiveEntry(zipEntry)
                                FileInputStream(entryFile).use { input -> input.copyTo(zos) }
                                zos.closeArchiveEntry()
                                filesWritten += 1
                            }

                        zos.finish()
                        zos.flush()
                        fos.fd.sync()
                    }
                }

                if (filesWritten == 0) {
                    throw IOException("Hot snapshot did not contain any files for world '$targetWorldFolderName'")
                }

                moveAtomically(partFile, outputZipFile)
                Result.success(filesWritten)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                Result.failure(t)
            } finally {
                tempZip?.delete()
                withContext(NonCancellable) {
                    runCatching { serverManager.sendCommand("save resume") }
                }
            }
        }
    }

    suspend fun listBackups(serverDir: File): List<BackupEntry> = withContext(ioDispatcher) {
        val backupsDir = File(serverDir, BACKUPS_DIR)
        if (!backupsDir.isDirectory || Files.isSymbolicLink(backupsDir.toPath())) {
            return@withContext emptyList()
        }
        val canonicalBackups = backupsDir.canonicalFile.toPath()
        backupsDir.listFiles()
            ?.mapNotNull { file ->
                val path = file.toPath()
                if (Files.isSymbolicLink(path)) return@mapNotNull null
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return@mapNotNull null
                if (!file.name.lowercase().endsWith(".zip")) return@mapNotNull null
                if (!file.canonicalFile.toPath().startsWith(canonicalBackups)) return@mapNotNull null
                toBackupEntry(file)
            }
            ?.sortedWith(
                compareByDescending<BackupEntry> { it.lastModifiedEpochMs }
                    .thenByDescending { it.fileName },
            )
            ?: emptyList()
    }

    suspend fun deleteBackup(serverDir: File, fileName: String): Result<Unit> = withContext(ioDispatcher) {
        try {
            val target = resolveSafeBackupFile(serverDir, fileName)
            if (!Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                return@withContext Result.failure(IOException("Backup not found: $fileName"))
            }
            if (!target.delete()) {
                return@withContext Result.failure(IOException("Failed to delete backup: $fileName"))
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun restoreBackup(
        serverDir: File,
        backupFileName: String,
        isServerRunning: Boolean,
    ): Result<Unit> = withContext(ioDispatcher) {
        if (isServerRunning) {
            return@withContext Result.failure(
                IllegalStateException("Stop the server before restoring a world backup"),
            )
        }

        val stagingParent = serverDir.parentFile ?: serverDir
        stagingParent.mkdirs()
        val stagingDir = File(stagingParent, ".restore-stage-${UUID.randomUUID()}")
        try {
            val backupFile = resolveSafeBackupFile(serverDir, backupFileName)
            if (!Files.isRegularFile(backupFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                return@withContext Result.failure(IOException("Backup file not found: $backupFileName"))
            }

            ArchiveExtractor.extractZip(
                archiveFile = backupFile,
                destDir = stagingDir,
                posixOps = posixOps,
                limits = limits,
            )

            val stagedWorlds = File(stagingDir, WORLDS_DIR)
            val sourceWorldsDir = when {
                stagedWorlds.isDirectory && !Files.isSymbolicLink(stagedWorlds.toPath()) -> stagedWorlds
                stagingDir.listFiles()?.any {
                    it.isDirectory && File(it, "level.dat").isFile
                } == true -> stagingDir
                else -> throw IllegalArgumentException(
                    "Backup archive does not contain a valid worlds/ directory",
                )
            }

            val canonicalServer = serverDir.canonicalFile
            val destWorlds = File(canonicalServer, WORLDS_DIR)
            if (Files.isSymbolicLink(destWorlds.toPath())) {
                throw ArchiveSecurityException("Destination worlds/ is a symbolic link")
            }

            ArchiveExtractor.replaceDirectoryAtomically(sourceWorldsDir, destWorlds)
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        } finally {
            deleteDirectoryNoFollow(stagingDir)
        }
    }

    internal fun pruneOldBackups(backupsDir: File): Int {
        if (!backupsDir.isDirectory || Files.isSymbolicLink(backupsDir.toPath())) return 0
        val canonicalBackups = backupsDir.canonicalFile.toPath()
        val managed = backupsDir.listFiles()
            ?.filter { file ->
                val path = file.toPath()
                !Files.isSymbolicLink(path) &&
                    Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) &&
                    MANAGED_BACKUP_REGEX.matches(file.name) &&
                    file.canonicalFile.toPath().startsWith(canonicalBackups)
            }
            ?.sortedWith(
                compareByDescending<File> { it.lastModified() }
                    .thenByDescending { it.name },
            )
            ?: return 0

        if (managed.size <= maxBackups) return 0
        var pruned = 0
        for (oldFile in managed.drop(maxBackups)) {
            if (oldFile.delete()) {
                pruned += 1
            }
        }
        return pruned
    }

    private suspend fun awaitSaveQueryManifest(
        serverManager: ServerManager,
        afterSequenceId: Long,
    ): List<HotBackupFileSpec> = withTimeout(hotSaveQueryTimeoutMs) {
        while (true) {
            val queryRes = serverManager.sendCommand("save query")
            if (queryRes.isFailure) {
                throw IOException(
                    "Failed to send 'save query': ${queryRes.exceptionOrNull()?.message}",
                )
            }

            val immediate = parseManifestAfter(serverManager.consoleBuffer, afterSequenceId)
            if (immediate != null) {
                return@withTimeout immediate
            }

            val observed = withTimeoutOrNull(hotSavePollIntervalMs) {
                serverManager.consoleBuffer
                    .observeSnapshots(throttleMs = 25L)
                    .mapNotNull { snapshot ->
                        val freshTexts = snapshot
                            .filter { it.sequenceId > afterSequenceId }
                            .map { it.text }
                        parseSaveQueryManifest(freshTexts)
                    }
                    .first()
            }
            if (observed != null) {
                return@withTimeout observed
            }
        }
        @Suppress("UNREACHABLE_CODE")
        emptyList()
    }

    private fun parseManifestAfter(
        consoleBuffer: ConsoleRingBuffer,
        afterSequenceId: Long,
    ): List<HotBackupFileSpec>? {
        val freshTexts = consoleBuffer.snapshot()
            .filter { it.sequenceId > afterSequenceId }
            .map { it.text }
        return parseSaveQueryManifest(freshTexts)
    }

    private fun copyExactBytes(
        sourceFile: File,
        out: ZipArchiveOutputStream,
        byteCount: Long,
    ) {
        if (byteCount <= 0L) return
        var remaining = byteCount
        val buffer = ByteArray(32 * 1024)
        FileInputStream(sourceFile).use { input ->
            while (remaining > 0L) {
                val toRead = minOf(remaining, buffer.size.toLong()).toInt()
                val read = input.read(buffer, 0, toRead)
                if (read <= 0) break
                out.write(buffer, 0, read)
                remaining -= read
            }
        }
    }

    private fun requireSafeWorldsDir(serverDir: File): File {
        val canonicalServer = serverDir.canonicalFile
        val worldsDir = File(canonicalServer, WORLDS_DIR)
        if (Files.isSymbolicLink(worldsDir.toPath())) {
            throw ArchiveSecurityException("worlds/ directory is a symbolic link")
        }
        if (!worldsDir.isDirectory) {
            throw IllegalStateException("No worlds/ directory found in server")
        }
        val canonicalWorlds = worldsDir.canonicalFile
        if (!canonicalWorlds.toPath().startsWith(canonicalServer.toPath())) {
            throw ArchiveSecurityException("worlds/ escapes server directory")
        }
        return canonicalWorlds
    }

    private fun ensureSafeBackupsDir(serverDir: File): File {
        val canonicalServer = serverDir.canonicalFile
        val backupsDir = File(canonicalServer, BACKUPS_DIR)
        if (Files.isSymbolicLink(backupsDir.toPath())) {
            throw ArchiveSecurityException("backups/ directory is a symbolic link")
        }
        if (!backupsDir.exists() && !backupsDir.mkdirs()) {
            throw IOException("Failed to create backups/ directory")
        }
        val canonicalBackups = backupsDir.canonicalFile
        if (!canonicalBackups.toPath().startsWith(canonicalServer.toPath())) {
            throw ArchiveSecurityException("backups/ escapes server directory")
        }
        return canonicalBackups
    }

    private fun resolveSafeBackupFile(serverDir: File, fileName: String): File {
        if (fileName.isEmpty() ||
            fileName.contains('/') ||
            fileName.contains('\\') ||
            fileName.contains('\u0000') ||
            fileName == "." ||
            fileName == ".."
        ) {
            throw ArchiveSecurityException("Invalid backup file name: $fileName")
        }
        val backupsDir = ensureSafeBackupsDir(serverDir)
        val candidate = File(backupsDir, fileName)
        if (Files.isSymbolicLink(candidate.toPath())) {
            throw ArchiveSecurityException("Backup file must not be a symbolic link: $fileName")
        }
        val canonicalCandidate = candidate.canonicalFile
        if (!canonicalCandidate.toPath().startsWith(backupsDir.toPath()) ||
            canonicalCandidate == backupsDir
        ) {
            throw ArchiveSecurityException("Backup file escapes backups directory: $fileName")
        }
        return canonicalCandidate
    }

    private fun allocateBackupFile(backupsDir: File): File {
        val fmt = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val stamp = fmt.format(Date(nowEpochMs()))
        val primary = File(backupsDir, "backup-$stamp.zip")
        if (!Files.exists(primary.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            return primary
        }
        for (idx in 1..999) {
            val candidate = File(backupsDir, "backup-$stamp-$idx.zip")
            if (!Files.exists(candidate.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                return candidate
            }
        }
        throw IOException("Could not allocate unique backup filename")
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: IOException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun toBackupEntry(file: File): BackupEntry {
        return BackupEntry(
            fileName = file.name,
            file = file,
            sizeBytes = file.length().coerceAtLeast(0L),
            lastModifiedEpochMs = file.lastModified(),
            isPreUpgrade = PRE_UPGRADE_BACKUP_REGEX.matches(file.name),
        )
    }

    private fun deleteDirectoryNoFollow(target: File) {
        val path = target.toPath()
        if (Files.isSymbolicLink(path)) {
            Files.deleteIfExists(path)
            return
        }
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            target.listFiles()?.forEach { child -> deleteDirectoryNoFollow(child) }
        }
        target.delete()
    }
}
