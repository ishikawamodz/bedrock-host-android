package com.ishikawamodz.bedrockhost.runtime

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

class ArchiveSecurityException(message: String) : SecurityException(message)

data class ArchiveLimits(
    val maxTotalBytes: Long = 1024L * 1024L * 1024L,
    val maxEntryCount: Int = 50_000,
    val maxEntryBytes: Long = 512L * 1024L * 1024L,
) {
    init {
        require(maxTotalBytes > 0L) { "maxTotalBytes must be positive" }
        require(maxEntryCount > 0) { "maxEntryCount must be positive" }
        require(maxEntryBytes > 0L) { "maxEntryBytes must be positive" }
    }
}

/**
 * Pure-Kotlin Apache Commons Compress archive extractor enforcing `android-security-guard` §1:
 * - Canonical containment (`safeResolve`) rejecting NUL, `\`, drive letters, absolute paths, `..`
 * - Zip-bomb / tar-bomb limits on entry count, per-entry decompressed bytes, and total bytes
 * - No symlink traversal in parent directories (`LinkOption.NOFOLLOW_LINKS`) checked on the
 *   un-canonicalized logical path inside the staging root
 * - Ubuntu rootfs virtual-root symlink validation + non-rootfs rejection of absolute symlinks
 * - Hardlinks copied as regular file bytes (never `Files.createLink`)
 * - Setuid/setgid bits stripped (`0755` / `0644` mask via [PosixOps.chmod])
 * - Uses `ZipFile` central-directory metadata so `unixMode` and `isUnixSymlink` are always accurate
 * - Atomic staging directory rename with guaranteed cleanup on failure
 */
object ArchiveExtractor {

    const val MODE_DIR: Int = 493 // 0755
    const val MODE_FILE_EXEC: Int = 493 // 0755
    const val MODE_FILE_PLAIN: Int = 420 // 0644
    private const val EXEC_MODE_MASK: Int = 73 // 0111
    private val WINDOWS_DRIVE_REGEX = Regex("^[A-Za-z]:.*")

    fun normalizeRelativeEntryPath(
        entryName: String,
        allowDotPrefix: Boolean = true,
    ): String? {
        if (entryName.contains('\u0000')) {
            throw ArchiveSecurityException("NUL byte in archive entry name")
        }
        if (entryName.contains('\\')) {
            throw ArchiveSecurityException("Backslash in archive entry name: $entryName")
        }
        if (WINDOWS_DRIVE_REGEX.matches(entryName)) {
            throw ArchiveSecurityException("Drive prefix in archive entry name: $entryName")
        }
        if (entryName.startsWith("/")) {
            throw ArchiveSecurityException("Absolute archive entry path: $entryName")
        }

        var trimmed = entryName.trimEnd('/')
        if (allowDotPrefix) {
            if (trimmed == "." || trimmed.isEmpty()) {
                return null
            }
            while (trimmed.startsWith("./")) {
                trimmed = trimmed.removePrefix("./")
            }
            if (trimmed == "." || trimmed.isEmpty()) {
                return null
            }
        }
        if (trimmed.isEmpty()) {
            throw ArchiveSecurityException("Empty archive entry name")
        }
        if (trimmed.startsWith("/")) {
            throw ArchiveSecurityException("Absolute archive entry path: $entryName")
        }
        val segments = trimmed.split('/')
        for (segment in segments) {
            if (segment == ".." || segment == ".") {
                throw ArchiveSecurityException("Traversal segment '$segment' in entry: $entryName")
            }
            if (segment.isEmpty()) {
                throw ArchiveSecurityException("Empty path segment in entry: $entryName")
            }
        }
        return segments.joinToString("/")
    }

    fun safeResolve(
        destDir: File,
        entryName: String,
        allowDotPrefix: Boolean = true,
    ): File {
        val clean = normalizeRelativeEntryPath(entryName, allowDotPrefix)
            ?: throw ArchiveSecurityException("Root '.' entry is not a concrete child path")
        val root = destDir.canonicalFile
        val rootPath = root.toPath()

        val logicalPath = rootPath.resolve(clean).normalize()
        if (!logicalPath.startsWith(rootPath) || logicalPath == rootPath) {
            throw ArchiveSecurityException("Archive logical path escape: $entryName")
        }
        assertNoSymlinkParents(root, logicalPath.toFile())

        val out = logicalPath.toFile().canonicalFile
        val outPath = out.toPath()
        if (!outPath.startsWith(rootPath) || outPath == rootPath) {
            throw ArchiveSecurityException("Archive path escape: $entryName")
        }
        return out
    }

    fun validateSymlinkTarget(
        entryRelativePath: String,
        linkTarget: String,
        allowRootfsVirtualAbsoluteSymlinks: Boolean,
    ) {
        if (linkTarget.isEmpty()) {
            throw ArchiveSecurityException("Empty symlink target for $entryRelativePath")
        }
        if (linkTarget.contains('\u0000')) {
            throw ArchiveSecurityException("NUL byte in symlink target for $entryRelativePath")
        }
        if (linkTarget.contains('\\')) {
            throw ArchiveSecurityException("Backslash in symlink target: $linkTarget")
        }
        if (WINDOWS_DRIVE_REGEX.matches(linkTarget)) {
            throw ArchiveSecurityException("Drive prefix in symlink target: $linkTarget")
        }

        val initialDepth: Int
        val segmentsSource: String
        if (linkTarget.startsWith("/")) {
            if (!allowRootfsVirtualAbsoluteSymlinks) {
                throw ArchiveSecurityException(
                    "Absolute symlink target forbidden outside rootfs: $entryRelativePath -> $linkTarget",
                )
            }
            initialDepth = 0
            segmentsSource = linkTarget.trimStart('/')
        } else {
            val parentPart = entryRelativePath.substringBeforeLast('/', "")
            initialDepth = if (parentPart.isEmpty()) 0 else parentPart.split('/').size
            segmentsSource = linkTarget
        }

        var depth = initialDepth
        for (segment in segmentsSource.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> {
                    depth -= 1
                    if (depth < 0) {
                        throw ArchiveSecurityException(
                            "Symlink target escapes root: $entryRelativePath -> $linkTarget",
                        )
                    }
                }
                else -> depth += 1
            }
        }
    }

    fun assertNoSymlinkParents(rootDir: File, targetFile: File) {
        val rootPath = rootDir.canonicalFile.toPath()
        val targetPath = targetFile.toPath()
        if (!targetPath.startsWith(rootPath)) {
            throw ArchiveSecurityException("Target path outside root: $targetPath")
        }
        val relative = rootPath.relativize(targetPath)
        val parentCount = relative.nameCount - 1
        var current = rootPath
        for (i in 0 until parentCount) {
            current = current.resolve(relative.getName(i))
            if (Files.isSymbolicLink(current)) {
                throw ArchiveSecurityException(
                    "Parent directory is a symlink: ${rootPath.relativize(current)}",
                )
            }
        }
        if (Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(targetPath)) {
            throw ArchiveSecurityException(
                "Refusing to overwrite existing symlink target: ${rootPath.relativize(targetPath)}",
            )
        }
    }

    fun extractTarGz(
        archiveFile: File,
        destDir: File,
        posixOps: PosixOps = AndroidPosixOps,
        allowRootfsVirtualAbsoluteSymlinks: Boolean = false,
        limits: ArchiveLimits = ArchiveLimits(),
        onStagingReady: ((File) -> Unit)? = null,
    ) {
        require(archiveFile.isFile) { "Archive file does not exist: ${archiveFile.absolutePath}" }
        val parentDir = destDir.parentFile
            ?: throw IllegalArgumentException("destDir must have a parent directory: $destDir")
        parentDir.mkdirs()

        val stagingDir = File(parentDir, "${destDir.name}.extract-${UUID.randomUUID()}")
        stagingDir.mkdirs()

        try {
            val canonicalRoot = stagingDir.canonicalFile
            var entryCount = 0
            var totalBytes = 0L

            TarArchiveInputStream(
                GzipCompressorInputStream(BufferedInputStream(FileInputStream(archiveFile))),
            ).use { tais ->
                while (true) {
                    val entry: TarArchiveEntry = tais.nextEntry ?: break
                    entryCount += 1
                    if (entryCount > limits.maxEntryCount) {
                        throw ArchiveSecurityException(
                            "Archive exceeds max entry count (${limits.maxEntryCount})",
                        )
                    }

                    // Skip device nodes, FIFOs, and sockets safely without failing extraction.
                    if (entry.isCharacterDevice || entry.isBlockDevice || entry.isFIFO || isTarSocket(entry)) {
                        continue
                    }

                    val relPath = normalizeRelativeEntryPath(entry.name, allowDotPrefix = true)
                        ?: continue
                    val outFile = safeResolve(canonicalRoot, relPath, allowDotPrefix = false)

                    when {
                        entry.isDirectory -> {
                            if (!outFile.exists() && !outFile.mkdirs()) {
                                throw IOException("Failed to create directory: ${outFile.absolutePath}")
                            }
                            posixOps.chmod(outFile.absolutePath, MODE_DIR)
                        }

                        entry.isSymbolicLink -> {
                            val linkTarget = entry.linkName ?: ""
                            validateSymlinkTarget(
                                entryRelativePath = relPath,
                                linkTarget = linkTarget,
                                allowRootfsVirtualAbsoluteSymlinks = allowRootfsVirtualAbsoluteSymlinks,
                            )
                            outFile.parentFile?.mkdirs()
                            Files.deleteIfExists(outFile.toPath())
                            posixOps.symlink(linkTarget, outFile.absolutePath)
                        }

                        entry.isLink -> {
                            // Never call Files.createLink() on Android; copy resolved target bytes instead.
                            val linkTargetName = entry.linkName ?: ""
                            val resolvedTarget = safeResolve(
                                canonicalRoot,
                                linkTargetName,
                                allowDotPrefix = true,
                            )
                            val targetPath = resolvedTarget.toPath()
                            if (!Files.isRegularFile(targetPath, LinkOption.NOFOLLOW_LINKS) ||
                                Files.isSymbolicLink(targetPath)
                            ) {
                                throw ArchiveSecurityException(
                                    "Hardlink target missing or unsafe: $linkTargetName",
                                )
                            }
                            outFile.parentFile?.mkdirs()
                            Files.deleteIfExists(outFile.toPath())
                            val written = FileInputStream(resolvedTarget).use { src ->
                                copyBounded(
                                    input = src,
                                    outFile = outFile,
                                    maxEntryBytes = limits.maxEntryBytes,
                                    currentTotalBytes = totalBytes,
                                    maxTotalBytes = limits.maxTotalBytes,
                                )
                            }
                            totalBytes += written
                            posixOps.chmod(outFile.absolutePath, sanitizedFileMode(entry.mode))
                        }

                        entry.isFile -> {
                            if (entry.size > limits.maxEntryBytes) {
                                throw ArchiveSecurityException(
                                    "Entry $relPath declared size ${entry.size} exceeds maxEntryBytes (${limits.maxEntryBytes})",
                                )
                            }
                            outFile.parentFile?.mkdirs()
                            Files.deleteIfExists(outFile.toPath())
                            val written = copyBounded(
                                input = tais,
                                outFile = outFile,
                                maxEntryBytes = limits.maxEntryBytes,
                                currentTotalBytes = totalBytes,
                                maxTotalBytes = limits.maxTotalBytes,
                            )
                            totalBytes += written
                            posixOps.chmod(outFile.absolutePath, sanitizedFileMode(entry.mode))
                        }
                    }
                }
            }

            onStagingReady?.invoke(canonicalRoot)
            replaceDirectoryAtomically(stagingDir, destDir)
        } catch (t: Throwable) {
            stagingDir.deleteRecursively()
            if (t is CancellationException) throw t
            throw t
        }
    }

    fun extractZip(
        archiveFile: File,
        destDir: File,
        posixOps: PosixOps = AndroidPosixOps,
        limits: ArchiveLimits = ArchiveLimits(),
        onStagingReady: ((File) -> Unit)? = null,
    ) {
        require(archiveFile.isFile) { "Archive file does not exist: ${archiveFile.absolutePath}" }
        val parentDir = destDir.parentFile
            ?: throw IllegalArgumentException("destDir must have a parent directory: $destDir")
        parentDir.mkdirs()

        val stagingDir = File(parentDir, "${destDir.name}.extract-${UUID.randomUUID()}")
        stagingDir.mkdirs()

        try {
            val canonicalRoot = stagingDir.canonicalFile
            var entryCount = 0
            var totalBytes = 0L

            ZipFile.builder().setFile(archiveFile).get().use { zipFile ->
                val entries = zipFile.entries
                while (entries.hasMoreElements()) {
                    val entry: ZipArchiveEntry = entries.nextElement()
                    entryCount += 1
                    if (entryCount > limits.maxEntryCount) {
                        throw ArchiveSecurityException(
                            "Zip archive exceeds max entry count (${limits.maxEntryCount})",
                        )
                    }
                    if (entry.isUnixSymlink) {
                        throw ArchiveSecurityException(
                            "Symlinks are forbidden inside ZIP archives: ${entry.name}",
                        )
                    }

                    val relPath = normalizeRelativeEntryPath(entry.name, allowDotPrefix = false)
                        ?: continue
                    val outFile = safeResolve(canonicalRoot, relPath, allowDotPrefix = false)

                    if (entry.isDirectory) {
                        if (!outFile.exists() && !outFile.mkdirs()) {
                            throw IOException("Failed to create directory: ${outFile.absolutePath}")
                        }
                        posixOps.chmod(outFile.absolutePath, MODE_DIR)
                    } else {
                        if (entry.size > limits.maxEntryBytes) {
                            throw ArchiveSecurityException(
                                "Zip entry $relPath declared size ${entry.size} exceeds limit",
                            )
                        }
                        outFile.parentFile?.mkdirs()
                        Files.deleteIfExists(outFile.toPath())
                        val written = zipFile.getInputStream(entry).use { zis ->
                            copyBounded(
                                input = zis,
                                outFile = outFile,
                                maxEntryBytes = limits.maxEntryBytes,
                                currentTotalBytes = totalBytes,
                                maxTotalBytes = limits.maxTotalBytes,
                            )
                        }
                        totalBytes += written
                        posixOps.chmod(outFile.absolutePath, sanitizedFileMode(entry.unixMode))
                    }
                }
            }

            onStagingReady?.invoke(canonicalRoot)
            replaceDirectoryAtomically(stagingDir, destDir)
        } catch (t: Throwable) {
            stagingDir.deleteRecursively()
            if (t is CancellationException) throw t
            throw t
        }
    }

    fun sanitizedFileMode(rawMode: Int): Int {
        return if ((rawMode and EXEC_MODE_MASK) != 0) MODE_FILE_EXEC else MODE_FILE_PLAIN
    }

    private fun isTarSocket(entry: TarArchiveEntry): Boolean {
        return entry.name.isNotEmpty() && !entry.isFile && !entry.isDirectory &&
            !entry.isSymbolicLink && !entry.isLink && !entry.isCharacterDevice &&
            !entry.isBlockDevice && !entry.isFIFO
    }

    private fun copyBounded(
        input: InputStream,
        outFile: File,
        maxEntryBytes: Long,
        currentTotalBytes: Long,
        maxTotalBytes: Long,
    ): Long {
        val outPath = outFile.toPath()
        var entryBytes = 0L
        val buffer = ByteArray(64 * 1024)
        Files.newOutputStream(
            outPath,
            StandardOpenOption.CREATE_NEW,
            StandardOpenOption.WRITE,
        ).use { out ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                entryBytes += read
                if (entryBytes > maxEntryBytes) {
                    throw ArchiveSecurityException(
                        "Entry exceeds maxEntryBytes ($maxEntryBytes): ${outFile.name}",
                    )
                }
                if (currentTotalBytes + entryBytes > maxTotalBytes) {
                    throw ArchiveSecurityException(
                        "Archive exceeds maxTotalBytes ($maxTotalBytes)",
                    )
                }
                out.write(buffer, 0, read)
            }
        }
        return entryBytes
    }

    fun replaceDirectoryAtomically(stagingDir: File, destDir: File) {
        val backupDir = if (destDir.exists()) {
            File(destDir.parentFile, "${destDir.name}.old-${UUID.randomUUID()}")
        } else {
            null
        }
        if (backupDir != null) {
            movePath(destDir.toPath(), backupDir.toPath())
        }
        try {
            movePath(stagingDir.toPath(), destDir.toPath())
        } catch (t: Throwable) {
            if (backupDir != null && backupDir.exists() && !destDir.exists()) {
                runCatching { movePath(backupDir.toPath(), destDir.toPath()) }
            }
            throw t
        }
        backupDir?.deleteRecursively()
    }

    private fun movePath(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) {
            if (!source.toFile().renameTo(target.toFile())) {
                throw IOException("Failed to move $source -> $target")
            }
        }
    }
}
