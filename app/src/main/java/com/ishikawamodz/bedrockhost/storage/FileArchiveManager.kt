package com.ishikawamodz.bedrockhost.storage

import android.content.Context
import android.net.Uri
import com.ishikawamodz.bedrockhost.runtime.AndroidPosixOps
import com.ishikawamodz.bedrockhost.runtime.ArchiveExtractor
import com.ishikawamodz.bedrockhost.runtime.ArchiveLimits
import com.ishikawamodz.bedrockhost.runtime.ArchiveSecurityException
import com.ishikawamodz.bedrockhost.runtime.PosixOps
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

class LiveLockedOperationException(message: String) : SecurityException(message)

enum class ConflictPolicy {
    ASK,
    REPLACE,
    SKIP,
    KEEP_BOTH,
}

enum class ExtractMode {
    EXTRACT_TO_SUBFOLDER,
    EXTRACT_HERE,
}

sealed interface UploadResult {
    data class Uploaded(
        val relativePath: String,
        val fileName: String,
        val sizeBytes: Long,
    ) : UploadResult

    data class ConflictDetected(
        val existingRelativePath: String,
        val fileName: String,
    ) : UploadResult

    data class Skipped(
        val fileName: String,
    ) : UploadResult
}

data class ArchiveCreationResult(
    val archiveFile: File,
    val relativePath: String,
    val fileCount: Int,
    val directoryCount: Int,
    val totalBytes: Long,
)

data class ExtractResult(
    val destinationRelativePath: String,
    val extractedFiles: Int,
    val skippedFiles: Int,
)

data class BatchFileOpResult(
    val processedPaths: List<String>,
    val skippedPaths: List<String>,
)

/**
 * Pure-Kotlin Apache Commons Compress archive, extract, upload, copy/move/duplicate,
 * SAF device export, and scoped share manager enforcing `android-security-guard` §1 & §2.
 */
class FileArchiveManager(
    private val serversRootDir: File,
    private val cacheDir: File,
    private val pathGuard: ServerPathGuard,
    private val posixOps: PosixOps = AndroidPosixOps,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val limits: ArchiveLimits = ArchiveLimits(),
    private val nowEpochMs: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        private const val IO_BUFFER_BYTES = 64 * 1024
        private const val BINARY_SNIFF_BYTES = 4096
        const val SHARE_EXPIRY_MS = 30L * 60L * 1000L
        const val SHARE_EXPORTS_DIR_NAME = "share_exports"
        private const val ARCHIVE_STAGING_DIR_NAME = "archive_staging"
        private const val EXPORT_STAGING_DIR_NAME = "export_staging"
        private const val EXTRACT_STAGING_DIR_NAME = "extract_staging"

        private val ZIP_EXTRACT_EXTENSIONS = setOf("zip", "mcpack", "mcaddon", "mcworld")

        fun isSupportedArchiveName(fileName: String): Boolean {
            val lower = fileName.lowercase()
            if (lower.endsWith(".tar.gz") || lower.endsWith(".tgz")) return true
            val ext = lower.substringAfterLast('.', "")
            return ext in ZIP_EXTRACT_EXTENSIONS
        }

        fun stripArchiveExtension(fileName: String): String {
            val lower = fileName.lowercase()
            return when {
                lower.endsWith(".tar.gz") -> fileName.dropLast(7)
                fileName.contains('.') -> fileName.substringBeforeLast('.')
                else -> fileName
            }.trim().ifEmpty { "extracted" }
        }

        fun isLikelyBinaryFile(file: File): Boolean {
            if (!file.isFile || Files.isSymbolicLink(file.toPath())) return true
            val buf = ByteArray(BINARY_SNIFF_BYTES)
            val read = try {
                FileInputStream(file).use { input -> input.read(buf) }
            } catch (_: IOException) {
                return true
            }
            if (read <= 0) return false
            for (i in 0 until read) {
                if (buf[i] == 0.toByte()) return true
            }
            return false
        }

        fun filterRedundantNestedPaths(relativePaths: List<String>): List<String> {
            val distinct = relativePaths
                .map { it.trim('/') }
                .filter { it.isNotEmpty() }
                .distinct()
                .sortedBy { it.length }
            val result = mutableListOf<String>()
            for (candidate in distinct) {
                val covered = result.any { parent ->
                    candidate == parent || candidate.startsWith("$parent/")
                }
                if (!covered) {
                    result += candidate
                }
            }
            return result
        }
    }

    suspend fun createZipArchive(
        serverId: String,
        sourceRelativePaths: List<String>,
        destParentRelativePath: String,
        archiveName: String,
        conflictPolicy: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
    ): Result<ArchiveCreationResult> = withContext(ioDispatcher) {
        var stagedFile: File? = null
        try {
            val normalizedSources = validateAndPruneSourcesForArchive(serverId, sourceRelativePaths)
            val destParentDocId = ServerPathGuard.buildDocumentId(serverId, destParentRelativePath)
            val destParent = pathGuard.resolveDocumentId(destParentDocId, requireExists = true)
            if (!Files.isDirectory(destParent.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Archive destination is not a directory")
            }
            pathGuard.assertMutable(destParent, DocumentMutation.CREATE_INSIDE)

            val rawName = archiveName.trim().ifEmpty {
                throw IllegalArgumentException("Archive name must not be empty")
            }
            val withZipExt = if (rawName.lowercase().endsWith(".zip")) rawName else "$rawName.zip"
            val sanitizedName = pathGuard.sanitizeDisplayName(withZipExt)

            val targetDoc = resolveTargetWithConflictPolicy(
                parentDoc = destParent,
                desiredName = sanitizedName,
                conflictPolicy = conflictPolicy,
                isDirectoryTarget = false,
            ) ?: throw IOException("Archive already exists: $sanitizedName")

            val stagingDir = File(cacheDir, ARCHIVE_STAGING_DIR_NAME).apply { mkdirs() }
            val partFile = File(stagingDir, "archive-${UUID.randomUUID()}.zip.part")
            stagedFile = partFile

            val stats = writeSourcesToZip(
                serverId = serverId,
                sources = normalizedSources,
                outputFile = partFile,
            )

            commitFileAtomically(partFile, targetDoc.file)
            pathGuard.assertCanonicalContainment(targetDoc.file)

            Result.success(
                ArchiveCreationResult(
                    archiveFile = targetDoc.file,
                    relativePath = targetDoc.relativePath,
                    fileCount = stats.fileCount,
                    directoryCount = stats.directoryCount,
                    totalBytes = stats.totalBytes,
                ),
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        } finally {
            stagedFile?.delete()
        }
    }

    suspend fun createTempExportZip(
        serverId: String,
        sourceRelativePaths: List<String>,
        suggestedFileName: String,
    ): Result<File> = withContext(ioDispatcher) {
        var stagedFile: File? = null
        try {
            val normalizedSources = validateAndPruneSourcesForArchive(serverId, sourceRelativePaths)
            val safeBase = runCatching { pathGuard.sanitizeDisplayName(suggestedFileName) }
                .getOrElse { "export.zip" }
            val safeZipName = if (safeBase.lowercase().endsWith(".zip")) safeBase else "$safeBase.zip"
            val stagingDir = File(cacheDir, EXPORT_STAGING_DIR_NAME).apply { mkdirs() }
            val outFile = File(stagingDir, "${UUID.randomUUID()}-$safeZipName")
            stagedFile = outFile

            writeSourcesToZip(
                serverId = serverId,
                sources = normalizedSources,
                outputFile = outFile,
            )
            stagedFile = null // Caller now owns cleanup in finally
            Result.success(outFile)
        } catch (t: Throwable) {
            stagedFile?.delete()
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun extractArchive(
        serverId: String,
        archiveRelativePath: String,
        destParentRelativePath: String,
        mode: ExtractMode = ExtractMode.EXTRACT_TO_SUBFOLDER,
        conflictPolicy: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
    ): Result<ExtractResult> = withContext(ioDispatcher) {
        val stagingRoot = File(cacheDir, EXTRACT_STAGING_DIR_NAME).apply { mkdirs() }
        val stagingDir = File(stagingRoot, "ext-${UUID.randomUUID()}")
        try {
            val archiveDocId = ServerPathGuard.buildDocumentId(serverId, archiveRelativePath)
            val archiveDoc = pathGuard.resolveDocumentId(archiveDocId, requireExists = true)
            if (archiveDoc.isRoot || archiveDoc.isServerRoot ||
                !Files.isRegularFile(archiveDoc.file.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) {
                throw IllegalArgumentException("Archive is not a regular file: $archiveRelativePath")
            }

            val destParentDocId = ServerPathGuard.buildDocumentId(serverId, destParentRelativePath)
            val destParent = pathGuard.resolveDocumentId(destParentDocId, requireExists = true)
            if (!Files.isDirectory(destParent.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IllegalArgumentException("Extraction destination is not a directory")
            }
            pathGuard.assertMutable(destParent, DocumentMutation.CREATE_INSIDE)

            val archiveNameLower = archiveDoc.file.name.lowercase()
            when {
                archiveNameLower.endsWith(".tar.gz") || archiveNameLower.endsWith(".tgz") -> {
                    ArchiveExtractor.extractTarGz(
                        archiveFile = archiveDoc.file,
                        destDir = stagingDir,
                        posixOps = posixOps,
                        allowRootfsVirtualAbsoluteSymlinks = false,
                        limits = limits,
                    )
                }

                archiveNameLower.substringAfterLast('.', "") in ZIP_EXTRACT_EXTENSIONS -> {
                    ArchiveExtractor.extractZip(
                        archiveFile = archiveDoc.file,
                        destDir = stagingDir,
                        posixOps = posixOps,
                        limits = limits,
                    )
                }

                else -> throw IllegalArgumentException(
                    "Unsupported archive format: ${archiveDoc.file.name}",
                )
            }

            currentCoroutineContext().ensureActive()

            val effectiveSubfolderName: String? = if (mode == ExtractMode.EXTRACT_TO_SUBFOLDER) {
                val baseRaw = stripArchiveExtension(archiveDoc.file.name)
                val sanitizedBase = runCatching { pathGuard.sanitizeDisplayName(baseRaw) }
                    .getOrElse { "extracted" }
                pickUniqueDisplayName(destParent, sanitizedBase)
            } else {
                null
            }

            val targetBaseRel = when {
                effectiveSubfolderName != null && destParent.relativePath.isNotEmpty() ->
                    "${destParent.relativePath}/$effectiveSubfolderName"

                effectiveSubfolderName != null -> effectiveSubfolderName
                else -> destParent.relativePath
            }

            // Pre-flight validate EVERY staged entry against ServerPathGuard before touching destParent.
            val canonicalStaging = stagingDir.canonicalFile.toPath()
            val stagedEntries = mutableListOf<Pair<String, File>>()
            validateStagedTree(
                serverId = serverId,
                currentDir = stagingDir,
                canonicalStagingRoot = canonicalStaging,
                targetBaseRel = targetBaseRel,
                outEntries = stagedEntries,
            )

            if (mode == ExtractMode.EXTRACT_TO_SUBFOLDER && effectiveSubfolderName != null) {
                val subfolderDoc = pathGuard.resolveChildForCreate(destParent.documentId, effectiveSubfolderName)
                if (pathGuard.containsLiveLockedDescendant(serverId, subfolderDoc.relativePath)) {
                    throw LiveLockedOperationException(
                        "Cannot extract into live-locked world path while server is running",
                    )
                }
                val fileCount = stagedEntries.count { (_, f) ->
                    Files.isRegularFile(f.toPath(), LinkOption.NOFOLLOW_LINKS)
                }
                commitDirectoryAtomically(stagingDir, subfolderDoc.file)
                pathGuard.assertCanonicalContainment(subfolderDoc.file)
                return@withContext Result.success(
                    ExtractResult(
                        destinationRelativePath = subfolderDoc.relativePath,
                        extractedFiles = fileCount,
                        skippedFiles = 0,
                    ),
                )
            }

            // EXTRACT_HERE: merge staged entries cleanly into destParent without ever wiping existing files.
            var extractedCount = 0
            var skippedCount = 0
            val effectiveConflict = if (conflictPolicy == ConflictPolicy.ASK) {
                ConflictPolicy.KEEP_BOTH
            } else {
                conflictPolicy
            }

            for ((entryRel, stagedFile) in stagedEntries) {
                currentCoroutineContext().ensureActive()
                val stagedPath = stagedFile.toPath()
                val destServerRel = if (destParent.relativePath.isEmpty()) {
                    entryRel
                } else {
                    "${destParent.relativePath}/$entryRel"
                }
                val destDoc = pathGuard.resolveDocumentId(
                    ServerPathGuard.buildDocumentId(serverId, destServerRel),
                    requireExists = false,
                )
                if (Files.isDirectory(stagedPath, LinkOption.NOFOLLOW_LINKS)) {
                    val destPath = destDoc.file.toPath()
                    if (Files.exists(destPath, LinkOption.NOFOLLOW_LINKS)) {
                        if (!Files.isDirectory(destPath, LinkOption.NOFOLLOW_LINKS)) {
                            when (effectiveConflict) {
                                ConflictPolicy.SKIP -> {
                                    skippedCount += 1
                                    continue
                                }
                                ConflictPolicy.REPLACE -> {
                                    pathGuard.assertMutable(destDoc, DocumentMutation.DELETE)
                                    Files.delete(destPath)
                                    destDoc.file.mkdirs()
                                }
                                ConflictPolicy.KEEP_BOTH, ConflictPolicy.ASK -> {
                                    throw IOException("Cannot merge directory over existing file: $entryRel")
                                }
                            }
                        }
                    } else {
                        destDoc.file.mkdirs()
                    }
                    pathGuard.assertCanonicalContainment(destDoc.file)
                } else if (Files.isRegularFile(stagedPath, LinkOption.NOFOLLOW_LINKS)) {
                    val parentRel = destServerRel.substringBeforeLast('/', "")
                    val parentDoc = pathGuard.resolveDocumentId(
                        ServerPathGuard.buildDocumentId(serverId, parentRel),
                        requireExists = false,
                    )
                    parentDoc.file.mkdirs()
                    val resolvedTarget = resolveTargetWithConflictPolicy(
                        parentDoc = parentDoc,
                        desiredName = stagedFile.name,
                        conflictPolicy = effectiveConflict,
                        isDirectoryTarget = false,
                    )
                    if (resolvedTarget == null) {
                        skippedCount += 1
                    } else {
                        commitFileAtomically(stagedFile, resolvedTarget.file)
                        pathGuard.assertCanonicalContainment(resolvedTarget.file)
                        extractedCount += 1
                    }
                }
            }

            Result.success(
                ExtractResult(
                    destinationRelativePath = destParent.relativePath,
                    extractedFiles = extractedCount,
                    skippedFiles = skippedCount,
                ),
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        } finally {
            deleteTreeNoFollow(stagingDir)
        }
    }

    suspend fun uploadStreamToFolder(
        serverId: String,
        destParentRelativePath: String,
        rawDisplayName: String,
        inputStream: InputStream,
        conflictPolicy: ConflictPolicy = ConflictPolicy.ASK,
    ): Result<UploadResult> = withContext(ioDispatcher) {
        var partFile: File? = null
        try {
            val safeName = pathGuard.sanitizeDisplayName(rawDisplayName)
            val parentDocId = ServerPathGuard.buildDocumentId(serverId, destParentRelativePath)
            val parentDoc = pathGuard.resolveDocumentId(parentDocId, requireExists = true)
            if (!Files.isDirectory(parentDoc.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw IllegalArgumentException("Upload destination is not a directory")
            }
            pathGuard.assertMutable(parentDoc, DocumentMutation.CREATE_INSIDE)

            val initialTarget = pathGuard.resolveChildForCreate(parentDoc.documentId, safeName)
            val targetExists = Files.exists(initialTarget.file.toPath(), LinkOption.NOFOLLOW_LINKS)

            val finalTarget = if (targetExists) {
                when (conflictPolicy) {
                    ConflictPolicy.ASK -> {
                        return@withContext Result.success(
                            UploadResult.ConflictDetected(
                                existingRelativePath = initialTarget.relativePath,
                                fileName = safeName,
                            ),
                        )
                    }

                    ConflictPolicy.SKIP -> {
                        return@withContext Result.success(UploadResult.Skipped(safeName))
                    }

                    ConflictPolicy.REPLACE -> {
                        if (Files.isDirectory(initialTarget.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                            throw IOException("Cannot overwrite existing directory with uploaded file: $safeName")
                        }
                        pathGuard.assertMutable(initialTarget, DocumentMutation.WRITE)
                        initialTarget
                    }

                    ConflictPolicy.KEEP_BOTH -> {
                        val uniqueName = pickUniqueDisplayName(parentDoc, safeName)
                        pathGuard.resolveChildForCreate(parentDoc.documentId, uniqueName)
                    }
                }
            } else {
                initialTarget
            }

            if (pathGuard.containsLiveLockedDescendant(serverId, finalTarget.relativePath)) {
                throw LiveLockedOperationException(
                    "Cannot upload into live-locked world path while server is running",
                )
            }

            val siblingPart = File(parentDoc.file, ".${finalTarget.file.name}.part.${UUID.randomUUID()}")
            partFile = siblingPart

            var totalWritten = 0L
            FileOutputStream(siblingPart).use { fos ->
                val buffer = ByteArray(IO_BUFFER_BYTES)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = inputStream.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    totalWritten += read
                    if (totalWritten > limits.maxTotalBytes) {
                        throw ArchiveSecurityException(
                            "Uploaded file exceeds maximum allowed size (${limits.maxTotalBytes} bytes)",
                        )
                    }
                    fos.write(buffer, 0, read)
                }
                fos.flush()
                fos.fd.sync()
            }

            moveAtomicallySameParent(siblingPart, finalTarget.file)
            partFile = null
            pathGuard.assertCanonicalContainment(finalTarget.file)

            Result.success(
                UploadResult.Uploaded(
                    relativePath = finalTarget.relativePath,
                    fileName = finalTarget.file.name,
                    sizeBytes = totalWritten,
                ),
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        } finally {
            partFile?.delete()
        }
    }

    suspend fun duplicateEntry(
        serverId: String,
        sourceRelativePath: String,
    ): Result<String> = withContext(ioDispatcher) {
        try {
            val sourceDocId = ServerPathGuard.buildDocumentId(serverId, sourceRelativePath)
            val sourceDoc = pathGuard.resolveDocumentId(sourceDocId, requireExists = true)
            if (sourceDoc.isRoot || sourceDoc.isServerRoot) {
                throw SecurityException("Cannot duplicate server root directory")
            }
            if (sourceDoc.isLiveLocked || pathGuard.containsLiveLockedDescendant(serverId, sourceDoc.relativePath)) {
                throw LiveLockedOperationException(
                    "Cannot duplicate live-locked world path while server is running. Stop the server or use Hot Backup.",
                )
            }

            val parentRel = sourceDoc.relativePath.substringBeforeLast('/', "")
            val parentDoc = pathGuard.resolveDocumentId(
                ServerPathGuard.buildDocumentId(serverId, parentRel),
                requireExists = true,
            )
            pathGuard.assertMutable(parentDoc, DocumentMutation.CREATE_INSIDE)

            val uniqueName = pickUniqueDisplayName(parentDoc, sourceDoc.file.name)
            val targetDoc = pathGuard.resolveChildForCreate(parentDoc.documentId, uniqueName)

            val counter = ByteBudget(limits.maxTotalBytes)
            copyTreeSafely(
                serverId = serverId,
                source = sourceDoc.file,
                target = targetDoc.file,
                budget = counter,
            )
            pathGuard.assertCanonicalContainment(targetDoc.file)
            Result.success(targetDoc.relativePath)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun copyEntries(
        serverId: String,
        sourceRelativePaths: List<String>,
        destParentRelativePath: String,
        conflictPolicy: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
    ): Result<BatchFileOpResult> = withContext(ioDispatcher) {
        try {
            val pruned = filterRedundantNestedPaths(sourceRelativePaths)
            if (pruned.isEmpty()) {
                throw IllegalArgumentException("No entries selected to copy")
            }
            val processed = mutableListOf<String>()
            val skipped = mutableListOf<String>()
            val budget = ByteBudget(limits.maxTotalBytes)

            for (srcRel in pruned) {
                currentCoroutineContext().ensureActive()
                val (sourceDoc, destParentDoc) = pathGuard.assertMoveOrCopyAllowed(
                    serverId = serverId,
                    sourceRel = srcRel,
                    destParentRel = destParentRelativePath,
                    isMove = false,
                )
                val isDir = Files.isDirectory(sourceDoc.file.toPath(), LinkOption.NOFOLLOW_LINKS)
                val effectivePolicy = if (conflictPolicy == ConflictPolicy.ASK) {
                    ConflictPolicy.KEEP_BOTH
                } else {
                    conflictPolicy
                }
                val targetDoc = resolveTargetWithConflictPolicy(
                    parentDoc = destParentDoc,
                    desiredName = sourceDoc.file.name,
                    conflictPolicy = effectivePolicy,
                    isDirectoryTarget = isDir,
                )
                if (targetDoc == null) {
                    skipped += srcRel
                    continue
                }
                if (Files.exists(targetDoc.file.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    effectivePolicy == ConflictPolicy.REPLACE
                ) {
                    pathGuard.deleteSafely(targetDoc)
                }
                copyTreeSafely(
                    serverId = serverId,
                    source = sourceDoc.file,
                    target = targetDoc.file,
                    budget = budget,
                )
                pathGuard.assertCanonicalContainment(targetDoc.file)
                processed += targetDoc.relativePath
            }
            Result.success(BatchFileOpResult(processedPaths = processed, skippedPaths = skipped))
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun moveEntries(
        serverId: String,
        sourceRelativePaths: List<String>,
        destParentRelativePath: String,
        conflictPolicy: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
    ): Result<BatchFileOpResult> = withContext(ioDispatcher) {
        try {
            val pruned = filterRedundantNestedPaths(sourceRelativePaths)
            if (pruned.isEmpty()) {
                throw IllegalArgumentException("No entries selected to move")
            }
            val processed = mutableListOf<String>()
            val skipped = mutableListOf<String>()

            for (srcRel in pruned) {
                currentCoroutineContext().ensureActive()
                val (sourceDoc, destParentDoc) = pathGuard.assertMoveOrCopyAllowed(
                    serverId = serverId,
                    sourceRel = srcRel,
                    destParentRel = destParentRelativePath,
                    isMove = true,
                )
                if (sourceDoc.file.parentFile?.canonicalFile == destParentDoc.file.canonicalFile) {
                    skipped += srcRel
                    continue
                }
                val isDir = Files.isDirectory(sourceDoc.file.toPath(), LinkOption.NOFOLLOW_LINKS)
                val effectivePolicy = if (conflictPolicy == ConflictPolicy.ASK) {
                    ConflictPolicy.KEEP_BOTH
                } else {
                    conflictPolicy
                }
                val targetDoc = resolveTargetWithConflictPolicy(
                    parentDoc = destParentDoc,
                    desiredName = sourceDoc.file.name,
                    conflictPolicy = effectivePolicy,
                    isDirectoryTarget = isDir,
                )
                if (targetDoc == null) {
                    skipped += srcRel
                    continue
                }
                if (Files.exists(targetDoc.file.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    effectivePolicy == ConflictPolicy.REPLACE
                ) {
                    pathGuard.deleteSafely(targetDoc)
                }
                if (isDir) {
                    commitDirectoryAtomically(sourceDoc.file, targetDoc.file)
                } else {
                    commitFileAtomically(sourceDoc.file, targetDoc.file)
                }
                pathGuard.assertCanonicalContainment(targetDoc.file)
                processed += targetDoc.relativePath
            }
            Result.success(BatchFileOpResult(processedPaths = processed, skippedPaths = skipped))
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun writeSourceToSafUri(
        context: Context,
        sourceFile: File,
        targetUri: Uri,
    ): Result<Long> = withContext(ioDispatcher) {
        try {
            if (!Files.isRegularFile(sourceFile.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                Files.isSymbolicLink(sourceFile.toPath())
            ) {
                throw FileNotFoundException("Source file is unavailable: ${sourceFile.name}")
            }
            val resolver = context.contentResolver
            val outputStream = try {
                resolver.openOutputStream(targetUri, "wt")
            } catch (e: Exception) {
                when (e) {
                    is FileNotFoundException,
                    is UnsupportedOperationException,
                    is IllegalArgumentException,
                    -> resolver.openOutputStream(targetUri, "w")

                    else -> throw e
                }
            } ?: throw IOException("Unable to open destination URI for writing")

            var totalWritten = 0L
            outputStream.use { out ->
                if (out is FileOutputStream) {
                    runCatching { out.channel.truncate(0L) }
                }
                FileInputStream(sourceFile).use { input ->
                    val buffer = ByteArray(IO_BUFFER_BYTES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        out.write(buffer, 0, read)
                        totalWritten += read
                    }
                }
                out.flush()
                if (out is FileOutputStream) {
                    runCatching { out.fd.sync() }
                }
            }
            Result.success(totalWritten)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun prepareShareableCopy(
        serverId: String,
        relativePath: String,
    ): Result<File> = withContext(ioDispatcher) {
        try {
            val docId = ServerPathGuard.buildDocumentId(serverId, relativePath)
            val doc = pathGuard.resolveDocumentId(docId, requireExists = true)
            if (doc.isRoot || doc.isServerRoot) {
                throw SecurityException("Cannot share server root directly; use Export Profile ZIP instead")
            }
            if (doc.isLiveLocked || pathGuard.containsLiveLockedDescendant(serverId, doc.relativePath)) {
                throw LiveLockedOperationException(
                    "Cannot share live-locked world path while server is running. Use Hot Backup instead.",
                )
            }
            val shareRoot = File(cacheDir, SHARE_EXPORTS_DIR_NAME).apply { mkdirs() }
            pruneExpiredShareCopies(shareRoot)

            val bucket = File(shareRoot, UUID.randomUUID().toString()).apply { mkdirs() }
            val safeName = pathGuard.sanitizeDisplayName(doc.file.name)
            val isDir = Files.isDirectory(doc.file.toPath(), LinkOption.NOFOLLOW_LINKS)
            val stagedFile = if (isDir) {
                val zipTarget = File(bucket, "$safeName.zip")
                writeSourcesToZip(
                    serverId = serverId,
                    sources = listOf(doc),
                    outputFile = zipTarget,
                )
                zipTarget
            } else {
                val copyTarget = File(bucket, safeName)
                copySingleFileWithSync(doc.file, copyTarget)
                copyTarget
            }
            Result.success(stagedFile)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun prepareShareableFileCopy(
        sourceFile: File,
        displayName: String,
    ): Result<File> = withContext(ioDispatcher) {
        try {
            if (!Files.isRegularFile(sourceFile.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                Files.isSymbolicLink(sourceFile.toPath())
            ) {
                throw FileNotFoundException("File not found for sharing: $displayName")
            }
            val safeName = pathGuard.sanitizeDisplayName(displayName)
            val shareRoot = File(cacheDir, SHARE_EXPORTS_DIR_NAME).apply { mkdirs() }
            pruneExpiredShareCopies(shareRoot)
            val bucket = File(shareRoot, UUID.randomUUID().toString()).apply { mkdirs() }
            val copyTarget = File(bucket, safeName)
            copySingleFileWithSync(sourceFile, copyTarget)
            Result.success(copyTarget)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    internal fun commitFileAtomically(source: File, target: File) {
        val parent = target.parentFile ?: throw IOException("Target has no parent directory: $target")
        parent.mkdirs()
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            return
        } catch (_: IOException) {
            // Fall back to cross-mount safe stream copy into sibling .part + fsync + atomic rename
        }

        val siblingPart = File(parent, ".${target.name}.part.${UUID.randomUUID()}")
        try {
            copySingleFileWithSync(source, siblingPart)
            moveAtomicallySameParent(siblingPart, target)
        } finally {
            siblingPart.delete()
            source.delete()
        }
    }

    internal fun commitDirectoryAtomically(sourceDir: File, targetDir: File) {
        val parent = targetDir.parentFile ?: throw IOException("Target dir has no parent: $targetDir")
        parent.mkdirs()
        try {
            Files.move(sourceDir.toPath(), targetDir.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return
        } catch (_: IOException) {
            // Fall back to cross-mount safe copy into sibling staging dir + atomic rename
        }

        val siblingStage = File(parent, ".${targetDir.name}.part.${UUID.randomUUID()}")
        try {
            copyDirectoryRawNoFollow(sourceDir, siblingStage)
            try {
                Files.move(siblingStage.toPath(), targetDir.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (_: IOException) {
                if (!siblingStage.renameTo(targetDir)) {
                    throw IOException("Failed to move staged directory into ${targetDir.name}")
                }
            }
            deleteTreeNoFollow(sourceDir)
        } finally {
            if (siblingStage.exists()) {
                deleteTreeNoFollow(siblingStage)
            }
        }
    }

    private data class ZipStats(
        val fileCount: Int,
        val directoryCount: Int,
        val totalBytes: Long,
    )

    private class ByteBudget(private val maxBytes: Long) {
        var used: Long = 0L
        fun consume(bytes: Long) {
            used += bytes
            if (used > maxBytes) {
                throw ArchiveSecurityException("Operation exceeds maximum byte limit ($maxBytes bytes)")
            }
        }
    }

    private fun validateAndPruneSourcesForArchive(
        serverId: String,
        sourceRelativePaths: List<String>,
    ): List<ResolvedDocument> {
        val pruned = filterRedundantNestedPaths(sourceRelativePaths)
        if (pruned.isEmpty()) {
            throw IllegalArgumentException("Select at least one file or folder to archive")
        }
        return pruned.map { rel ->
            if (pathGuard.isBlockedRelativePath(rel)) {
                throw SecurityException("Blocked path cannot be archived: $rel")
            }
            if (pathGuard.containsLiveLockedDescendant(serverId, rel)) {
                throw LiveLockedOperationException(
                    "Cannot archive live-locked world database while server is running. Use Hot Backup instead.",
                )
            }
            val docId = ServerPathGuard.buildDocumentId(serverId, rel)
            val doc = pathGuard.resolveDocumentId(docId, requireExists = true)
            if (doc.isRoot || doc.isServerRoot) {
                throw SecurityException("Cannot archive server root via file selector")
            }
            if (doc.isLiveLocked) {
                throw LiveLockedOperationException(
                    "Cannot archive live-locked world database while server is running. Use Hot Backup instead.",
                )
            }
            doc
        }
    }

    private suspend fun writeSourcesToZip(
        serverId: String,
        sources: List<ResolvedDocument>,
        outputFile: File,
    ): ZipStats {
        val serverDir = File(serversRootDir.canonicalFile, serverId).canonicalFile
        val serverRootPath = serverDir.toPath()
        var fileCount = 0
        var dirCount = 0
        var entryCount = 0
        var totalBytes = 0L
        val emittedNames = HashSet<String>()
        val buffer = ByteArray(IO_BUFFER_BYTES)

        FileOutputStream(outputFile).use { fos ->
            ZipArchiveOutputStream(fos).use { zos ->
                for (sourceDoc in sources) {
                    currentCoroutineContext().ensureActive()
                    val baseName = sourceDoc.file.name
                    val srcPath = sourceDoc.file.toPath()
                    if (Files.isSymbolicLink(srcPath)) continue

                    if (Files.isRegularFile(srcPath, LinkOption.NOFOLLOW_LINKS)) {
                        pathGuard.assertCanonicalContainment(sourceDoc.file)
                        val entryName = uniqueZipEntryName(baseName, isDir = false, emittedNames)
                        entryCount += 1
                        if (entryCount > limits.maxEntryCount) {
                            throw ArchiveSecurityException("Archive exceeds max entry count (${limits.maxEntryCount})")
                        }
                        val zipEntry = ZipArchiveEntry(entryName).apply {
                            size = sourceDoc.file.length().coerceAtLeast(0L)
                        }
                        zos.putArchiveEntry(zipEntry)
                        totalBytes += copyFileToZip(sourceDoc.file, zos, buffer, totalBytes)
                        zos.closeArchiveEntry()
                        fileCount += 1
                    } else if (Files.isDirectory(srcPath, LinkOption.NOFOLLOW_LINKS)) {
                        val rootPrefix = uniqueZipEntryName(baseName, isDir = true, emittedNames)
                        val rootDirEntry = ZipArchiveEntry("$rootPrefix/")
                        entryCount += 1
                        if (entryCount > limits.maxEntryCount) {
                            throw ArchiveSecurityException("Archive exceeds max entry count (${limits.maxEntryCount})")
                        }
                        zos.putArchiveEntry(rootDirEntry)
                        zos.closeArchiveEntry()
                        dirCount += 1

                        val sourceCanonical = sourceDoc.file.canonicalFile.toPath()
                        sourceDoc.file.walkTopDown()
                            .onEnter { dir ->
                                if (dir == sourceDoc.file) return@onEnter true
                                val dirPath = dir.toPath()
                                if (Files.isSymbolicLink(dirPath)) return@onEnter false
                                val canonicalDir = dir.canonicalFile.toPath()
                                if (!canonicalDir.startsWith(serverRootPath)) return@onEnter false
                                val serverRel = serverRootPath.relativize(canonicalDir).toString().replace('\\', '/')
                                if (pathGuard.isBlockedRelativePath(serverRel)) return@onEnter false
                                if (pathGuard.containsLiveLockedDescendant(serverId, serverRel)) {
                                    throw LiveLockedOperationException(
                                        "Cannot archive live-locked world database while server is running. Use Hot Backup instead.",
                                    )
                                }
                                true
                            }
                            .forEach { child ->
                                currentCoroutineContext().ensureActive()
                                if (child == sourceDoc.file) return@forEach
                                val childPath = child.toPath()
                                if (Files.isSymbolicLink(childPath)) return@forEach
                                pathGuard.assertCanonicalContainment(child)

                                val canonicalChild = child.canonicalFile.toPath()
                                if (!canonicalChild.startsWith(sourceCanonical)) return@forEach
                                val serverRel = serverRootPath.relativize(canonicalChild).toString().replace('\\', '/')
                                if (pathGuard.isBlockedRelativePath(serverRel)) return@forEach
                                if (pathGuard.containsLiveLockedDescendant(serverId, serverRel)) {
                                    throw LiveLockedOperationException(
                                        "Cannot archive live-locked world database while server is running. Use Hot Backup instead.",
                                    )
                                }

                                val relWithinSource = sourceCanonical.relativize(canonicalChild)
                                    .toString()
                                    .replace('\\', '/')
                                val zipPath = "$rootPrefix/$relWithinSource"

                                if (Files.isDirectory(childPath, LinkOption.NOFOLLOW_LINKS)) {
                                    val dirKey = "$zipPath/"
                                    if (emittedNames.add(dirKey)) {
                                        entryCount += 1
                                        if (entryCount > limits.maxEntryCount) {
                                            throw ArchiveSecurityException("Archive exceeds max entry count (${limits.maxEntryCount})")
                                        }
                                        zos.putArchiveEntry(ZipArchiveEntry(dirKey))
                                        zos.closeArchiveEntry()
                                        dirCount += 1
                                    }
                                } else if (Files.isRegularFile(childPath, LinkOption.NOFOLLOW_LINKS)) {
                                    if (emittedNames.add(zipPath)) {
                                        entryCount += 1
                                        if (entryCount > limits.maxEntryCount) {
                                            throw ArchiveSecurityException("Archive exceeds max entry count (${limits.maxEntryCount})")
                                        }
                                        val entry = ZipArchiveEntry(zipPath).apply {
                                            size = child.length().coerceAtLeast(0L)
                                        }
                                        zos.putArchiveEntry(entry)
                                        totalBytes += copyFileToZip(child, zos, buffer, totalBytes)
                                        zos.closeArchiveEntry()
                                        fileCount += 1
                                    }
                                }
                            }
                    }
                }
                zos.finish()
                zos.flush()
                fos.fd.sync()
            }
        }
        return ZipStats(fileCount = fileCount, directoryCount = dirCount, totalBytes = totalBytes)
    }

    private suspend fun copyFileToZip(
        file: File,
        zos: ZipArchiveOutputStream,
        buffer: ByteArray,
        bytesSoFar: Long,
    ): Long {
        var written = 0L
        FileInputStream(file).use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                written += read
                if (bytesSoFar + written > limits.maxTotalBytes) {
                    throw ArchiveSecurityException(
                        "Archive exceeds maximum byte cap (${limits.maxTotalBytes} bytes)",
                    )
                }
                zos.write(buffer, 0, read)
            }
        }
        return written
    }

    private fun uniqueZipEntryName(
        baseName: String,
        isDir: Boolean,
        emitted: MutableSet<String>,
    ): String {
        val clean = baseName.replace('\\', '/').trim('/')
        val keyFor = { candidate: String -> if (isDir) "$candidate/" else candidate }
        if (emitted.add(keyFor(clean))) return clean
        val dot = if (isDir) -1 else clean.lastIndexOf('.')
        val stem = if (dot > 0) clean.substring(0, dot) else clean
        val ext = if (dot > 0) clean.substring(dot) else ""
        for (i in 1..999) {
            val candidate = "$stem ($i)$ext"
            if (emitted.add(keyFor(candidate))) return candidate
        }
        throw IOException("Duplicate archive entry name: $baseName")
    }

    private suspend fun validateStagedTree(
        serverId: String,
        currentDir: File,
        canonicalStagingRoot: java.nio.file.Path,
        targetBaseRel: String,
        outEntries: MutableList<Pair<String, File>>,
    ) {
        val children = currentDir.listFiles()?.sortedBy { it.name.lowercase() } ?: return
        for (child in children) {
            currentCoroutineContext().ensureActive()
            val childPath = child.toPath()
            if (Files.isSymbolicLink(childPath)) {
                throw ArchiveSecurityException("Symbolic links are forbidden when extracting into server storage: ${child.name}")
            }
            // Validate segment name against ServerPathGuard (rejects bedrock_server, keys, .bedrockhost-*, etc.)
            pathGuard.sanitizeDisplayName(child.name)

            val canonicalChild = child.canonicalFile.toPath()
            if (!canonicalChild.startsWith(canonicalStagingRoot) || canonicalChild == canonicalStagingRoot) {
                throw ArchiveSecurityException("Staged entry escapes staging root: ${child.name}")
            }
            val relFromStaging = canonicalStagingRoot.relativize(canonicalChild)
                .toString()
                .replace('\\', '/')
            val targetServerRel = if (targetBaseRel.isEmpty()) {
                relFromStaging
            } else {
                "$targetBaseRel/$relFromStaging"
            }

            if (pathGuard.isBlockedRelativePath(targetServerRel)) {
                throw ArchiveSecurityException("Archive contains blocked path: $targetServerRel")
            }
            val destDoc = pathGuard.resolveDocumentId(
                ServerPathGuard.buildDocumentId(serverId, targetServerRel),
                requireExists = false,
            )
            if (destDoc.isLiveLocked) {
                throw LiveLockedOperationException(
                    "Cannot extract into live-locked world database while server is running: $targetServerRel",
                )
            }
            if (Files.isRegularFile(childPath, LinkOption.NOFOLLOW_LINKS) &&
                pathGuard.containsLiveLockedDescendant(serverId, targetServerRel)
            ) {
                throw LiveLockedOperationException(
                    "Cannot extract into live-locked world database while server is running: $targetServerRel",
                )
            }

            outEntries += relFromStaging to child
            if (Files.isDirectory(childPath, LinkOption.NOFOLLOW_LINKS)) {
                validateStagedTree(
                    serverId = serverId,
                    currentDir = child,
                    canonicalStagingRoot = canonicalStagingRoot,
                    targetBaseRel = targetBaseRel,
                    outEntries = outEntries,
                )
            }
        }
    }

    private fun resolveTargetWithConflictPolicy(
        parentDoc: ResolvedDocument,
        desiredName: String,
        conflictPolicy: ConflictPolicy,
        isDirectoryTarget: Boolean,
    ): ResolvedDocument? {
        val candidate = pathGuard.resolveChildForCreate(parentDoc.documentId, desiredName)
        val exists = Files.exists(candidate.file.toPath(), LinkOption.NOFOLLOW_LINKS)
        if (!exists) return candidate
        return when (conflictPolicy) {
            ConflictPolicy.SKIP -> null
            ConflictPolicy.ASK -> null
            ConflictPolicy.KEEP_BOTH -> {
                val unique = pickUniqueDisplayName(parentDoc, desiredName)
                pathGuard.resolveChildForCreate(parentDoc.documentId, unique)
            }
            ConflictPolicy.REPLACE -> {
                val existingIsDir = Files.isDirectory(candidate.file.toPath(), LinkOption.NOFOLLOW_LINKS)
                if (existingIsDir && !isDirectoryTarget) {
                    throw IOException("Cannot replace directory with file: $desiredName")
                }
                pathGuard.assertMutable(candidate, DocumentMutation.WRITE)
                candidate
            }
        }
    }

    private fun pickUniqueDisplayName(
        parentDoc: ResolvedDocument,
        displayName: String,
    ): String {
        val initial = pathGuard.resolveChildForCreate(parentDoc.documentId, displayName)
        if (!Files.exists(initial.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            return displayName
        }
        val dotIndex = displayName.lastIndexOf('.')
        val stem = if (dotIndex > 0) displayName.substring(0, dotIndex) else displayName
        val ext = if (dotIndex > 0) displayName.substring(dotIndex) else ""
        for (i in 1..999) {
            val suffix = " ($i)"
            val maxStem = (ServerPathGuard.MAX_DISPLAY_NAME_LENGTH - suffix.length - ext.length)
                .coerceAtLeast(1)
            val attempt = "${stem.take(maxStem)}$suffix$ext"
            val resolved = pathGuard.resolveChildForCreate(parentDoc.documentId, attempt)
            if (!Files.exists(resolved.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                return attempt
            }
        }
        throw IOException("Could not allocate unique name for $displayName")
    }

    private suspend fun copyTreeSafely(
        serverId: String,
        source: File,
        target: File,
        budget: ByteBudget,
    ) {
        currentCoroutineContext().ensureActive()
        val srcPath = source.toPath()
        if (Files.isSymbolicLink(srcPath)) {
            throw SecurityException("Symbolic links cannot be copied: ${source.name}")
        }
        val serverRootPath = File(serversRootDir.canonicalFile, serverId).canonicalFile.toPath()
        val srcCanonical = source.canonicalFile.toPath()
        if (srcCanonical.startsWith(serverRootPath) && srcCanonical != serverRootPath) {
            val serverRel = serverRootPath.relativize(srcCanonical).toString().replace('\\', '/')
            if (pathGuard.isBlockedRelativePath(serverRel)) return
            if (pathGuard.containsLiveLockedDescendant(serverId, serverRel)) {
                throw LiveLockedOperationException(
                    "Cannot copy live-locked world path while server is running",
                )
            }
        }

        if (Files.isDirectory(srcPath, LinkOption.NOFOLLOW_LINKS)) {
            if (!target.exists() && !target.mkdirs()) {
                throw IOException("Failed to create directory: ${target.name}")
            }
            pathGuard.assertCanonicalContainment(target)
            source.listFiles()?.forEach { child ->
                if (!Files.isSymbolicLink(child.toPath())) {
                    copyTreeSafely(serverId, child, File(target, child.name), budget)
                }
            }
        } else if (Files.isRegularFile(srcPath, LinkOption.NOFOLLOW_LINKS)) {
            target.parentFile?.mkdirs()
            val part = File(target.parentFile, ".${target.name}.part.${UUID.randomUUID()}")
            try {
                val copied = copySingleFileWithSync(source, part)
                budget.consume(copied)
                moveAtomicallySameParent(part, target)
            } finally {
                part.delete()
            }
            pathGuard.assertCanonicalContainment(target)
        }
    }

    private fun copyDirectoryRawNoFollow(source: File, target: File) {
        val srcPath = source.toPath()
        if (Files.isSymbolicLink(srcPath)) {
            throw ArchiveSecurityException("Refusing to commit symbolic link: ${source.name}")
        }
        if (Files.isDirectory(srcPath, LinkOption.NOFOLLOW_LINKS)) {
            if (!target.exists() && !target.mkdirs()) {
                throw IOException("Failed to create directory: ${target.name}")
            }
            source.listFiles()?.forEach { child ->
                copyDirectoryRawNoFollow(child, File(target, child.name))
            }
        } else if (Files.isRegularFile(srcPath, LinkOption.NOFOLLOW_LINKS)) {
            target.parentFile?.mkdirs()
            copySingleFileWithSync(source, target)
        }
    }

    private fun copySingleFileWithSync(source: File, target: File): Long {
        var total = 0L
        val buffer = ByteArray(IO_BUFFER_BYTES)
        FileInputStream(source).use { input ->
            FileOutputStream(target).use { fos ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    fos.write(buffer, 0, read)
                    total += read
                }
                fos.flush()
                fos.fd.sync()
            }
        }
        return total
    }

    private fun moveAtomicallySameParent(source: File, target: File) {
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

    private fun pruneExpiredShareCopies(shareRoot: File) {
        val cutoff = nowEpochMs() - SHARE_EXPIRY_MS
        shareRoot.listFiles()?.forEach { entry ->
            if (entry.lastModified() < cutoff) {
                deleteTreeNoFollow(entry)
            }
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
