package com.ishikawamodz.bedrockhost.storage

import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

enum class DocumentMutation {
    WRITE,
    CREATE_INSIDE,
    RENAME,
    DELETE,
    MOVE_SOURCE,
}

data class ResolvedDocument(
    val documentId: String,
    val serverId: String?,
    val relativePath: String,
    val file: File,
    val isRoot: Boolean,
    val isServerRoot: Boolean,
    val isLiveLocked: Boolean,
    val isAncestorOfLiveLock: Boolean,
)

/**
 * Pure-JVM canonical containment and live LevelDB write-lock guard shared by
 * [ServerDocumentsProvider] and the in-app Files browser (`android-security-guard` §2).
 *
 * Document IDs use strictly structured virtual identifiers:
 * - `"root"` -> `filesDir/servers/`
 * - `"<serverId>"` -> `filesDir/servers/<serverId>`
 * - `"<serverId>/<relativePath>"` -> `filesDir/servers/<serverId>/<relativePath>`
 *
 * Raw filesystem paths are never accepted or exposed.
 */
class ServerPathGuard(
    private val serversRootDir: File,
    private val isServerActive: (serverId: String) -> Boolean = { false },
    private val isLiveLockedPath: (serverId: String, relativePath: String) -> Boolean = { _, _ -> false },
) {
    companion object {
        const val ROOT_DOCUMENT_ID = "root"
        const val MAX_DISPLAY_NAME_LENGTH = 255

        val SERVER_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val WINDOWS_DRIVE_REGEX = Regex("^[A-Za-z]:.*")
        private val LIVE_LOCKED_WORLD_DB_REGEX = Regex("^worlds/[^/]+/db(?:/.*)?$")
        private val BLOCKED_ROOT_ENTRIES = setOf("keys", "bedrock_server")
        private const val BLOCKED_HIDDEN_PREFIX = ".bedrockhost-"

        fun buildDocumentId(serverId: String, relativePath: String = ""): String {
            return if (relativePath.isEmpty()) serverId else "$serverId/$relativePath"
        }

        fun isWriteOrTruncateMode(mode: String): Boolean {
            return mode.any { ch ->
                ch == 'w' || ch == 'W' || ch == 't' || ch == 'T' || ch == 'a' || ch == 'A'
            }
        }
    }

    val canonicalRootDir: File
        get() = serversRootDir.canonicalFile

    fun validateDisplayName(displayName: String): String {
        if (displayName.isEmpty()) {
            throw SecurityException("Display name must not be empty")
        }
        if (displayName.length > MAX_DISPLAY_NAME_LENGTH) {
            throw SecurityException("Display name exceeds $MAX_DISPLAY_NAME_LENGTH characters")
        }
        if (displayName.contains('\u0000')) {
            throw SecurityException("Display name contains NUL byte")
        }
        if (displayName.contains('/') || displayName.contains('\\')) {
            throw SecurityException("Display name contains path separator: $displayName")
        }
        if (displayName == "." || displayName == "..") {
            throw SecurityException("Display name must not be traversal segment: $displayName")
        }
        if (WINDOWS_DRIVE_REGEX.matches(displayName)) {
            throw SecurityException("Display name contains drive prefix: $displayName")
        }
        if (displayName.startsWith(BLOCKED_HIDDEN_PREFIX)) {
            throw SecurityException("Access to hidden internal file is forbidden: $displayName")
        }
        return displayName
    }

    fun resolveDocumentId(
        documentId: String,
        requireExists: Boolean = false,
    ): ResolvedDocument {
        val rootDir = canonicalRootDir
        val rootPath = rootDir.toPath()

        if (documentId == ROOT_DOCUMENT_ID) {
            return ResolvedDocument(
                documentId = ROOT_DOCUMENT_ID,
                serverId = null,
                relativePath = "",
                file = rootDir,
                isRoot = true,
                isServerRoot = false,
                isLiveLocked = false,
                isAncestorOfLiveLock = false,
            )
        }

        val (serverId, relSegments) = parseAndValidateDocumentId(documentId)
        val allSegments = ArrayList<String>(relSegments.size + 1).apply {
            add(serverId)
            addAll(relSegments)
        }

        var current: Path = rootPath
        for (segment in allSegments) {
            current = current.resolve(segment)
            if (Files.isSymbolicLink(current)) {
                throw SecurityException("Symbolic link is forbidden inside server storage: $documentId")
            }
        }

        val targetFile = current.toFile()
        val canonicalTarget = targetFile.canonicalFile
        val canonicalTargetPath = canonicalTarget.toPath()
        if (!canonicalTargetPath.startsWith(rootPath) || canonicalTargetPath == rootPath) {
            throw SecurityException("Canonical path escapes servers root: $documentId")
        }

        if (requireExists && !Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
            throw FileNotFoundException("Document not found: $documentId")
        }

        val relativePath = relSegments.joinToString("/")
        val isServerRoot = relSegments.isEmpty()
        val active = isServerActive(serverId)
        val liveLocked = isLiveLockedPath(serverId, relativePath) ||
            (active && LIVE_LOCKED_WORLD_DB_REGEX.matches(relativePath))
        val ancestorOfLiveLock = active && (
            isServerRoot ||
                relativePath == "worlds" ||
                (relSegments.size == 2 && relSegments[0] == "worlds")
            )

        return ResolvedDocument(
            documentId = buildDocumentId(serverId, relativePath),
            serverId = serverId,
            relativePath = relativePath,
            file = targetFile,
            isRoot = false,
            isServerRoot = isServerRoot,
            isLiveLocked = liveLocked,
            isAncestorOfLiveLock = ancestorOfLiveLock,
        )
    }

    fun resolveChildForCreate(
        parentDocumentId: String,
        displayName: String,
    ): ResolvedDocument {
        val parent = resolveDocumentId(parentDocumentId, requireExists = true)
        if (parent.isRoot) {
            throw SecurityException("Cannot create entries directly in servers root")
        }
        if (!Files.isDirectory(parent.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw SecurityException("Parent document is not a directory: $parentDocumentId")
        }
        assertMutable(parent, DocumentMutation.CREATE_INSIDE)
        val validName = validateDisplayName(displayName)
        val childDocId = "${parent.documentId}/$validName"
        val child = resolveDocumentId(childDocId, requireExists = false)
        assertMutable(child, DocumentMutation.WRITE)
        return child
    }

    fun resolveRenameTarget(
        sourceDocumentId: String,
        newDisplayName: String,
    ): Pair<ResolvedDocument, ResolvedDocument> {
        val source = resolveDocumentId(sourceDocumentId, requireExists = true)
        assertMutable(source, DocumentMutation.RENAME)
        val validName = validateDisplayName(newDisplayName)
        val parentDocId = source.documentId.substringBeforeLast('/')
        val targetDocId = "$parentDocId/$validName"
        val target = resolveDocumentId(targetDocId, requireExists = false)
        assertMutable(target, DocumentMutation.WRITE)
        return source to target
    }

    fun resolveMove(
        sourceDocumentId: String,
        targetParentDocumentId: String,
    ): Pair<ResolvedDocument, ResolvedDocument> {
        val source = resolveDocumentId(sourceDocumentId, requireExists = true)
        assertMutable(source, DocumentMutation.MOVE_SOURCE)
        val target = resolveChildForCreate(targetParentDocumentId, source.file.name)
        val sourceCanonical = source.file.canonicalFile.toPath()
        val targetCanonical = target.file.canonicalFile.toPath()
        if (targetCanonical == sourceCanonical || targetCanonical.startsWith(sourceCanonical)) {
            throw SecurityException("Cannot move a directory into itself: $sourceDocumentId")
        }
        return source to target
    }

    fun resolveCopy(
        sourceDocumentId: String,
        targetParentDocumentId: String,
        targetDisplayName: String? = null,
    ): Pair<ResolvedDocument, ResolvedDocument> {
        val source = resolveDocumentId(sourceDocumentId, requireExists = true)
        if (source.isRoot || source.isServerRoot) {
            throw SecurityException("Cannot copy root or server root directory")
        }
        val desiredName = targetDisplayName ?: source.file.name
        val target = resolveChildForCreate(targetParentDocumentId, desiredName)
        val sourceCanonical = source.file.canonicalFile.toPath()
        val targetCanonical = target.file.canonicalFile.toPath()
        if (targetCanonical == sourceCanonical || targetCanonical.startsWith(sourceCanonical)) {
            throw SecurityException("Cannot copy a directory into itself: $sourceDocumentId")
        }
        return source to target
    }

    fun assertMutable(doc: ResolvedDocument, mutation: DocumentMutation) {
        if (doc.isRoot) {
            throw SecurityException("Servers root directory is read-only")
        }
        if (doc.isLiveLocked) {
            throw SecurityException(
                "Path is write-locked while server '${doc.serverId}' is running: ${doc.documentId}",
            )
        }
        val isStructuralMutation = mutation == DocumentMutation.DELETE ||
            mutation == DocumentMutation.RENAME ||
            mutation == DocumentMutation.MOVE_SOURCE
        if (doc.isServerRoot && isStructuralMutation) {
            throw SecurityException("Server root cannot be modified structurally via storage provider")
        }
        if (doc.isAncestorOfLiveLock && isStructuralMutation) {
            throw SecurityException(
                "Cannot modify directory containing active server worlds: ${doc.documentId}",
            )
        }
    }

    fun assertOpenModeAllowed(doc: ResolvedDocument, mode: String) {
        if (doc.isRoot || doc.isServerRoot || Files.isDirectory(doc.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw SecurityException("Cannot open directory as file stream: ${doc.documentId}")
        }
        if (isWriteOrTruncateMode(mode)) {
            assertMutable(doc, DocumentMutation.WRITE)
        }
    }

    fun assertCanonicalContainment(file: File) {
        val rootPath = canonicalRootDir.toPath()
        val rawPath = file.toPath()
        if (Files.isSymbolicLink(rawPath)) {
            throw SecurityException("Symbolic link is forbidden: ${file.name}")
        }
        val canonicalPath = file.canonicalFile.toPath()
        if (!canonicalPath.startsWith(rootPath) || canonicalPath == rootPath) {
            throw SecurityException("Post-operation canonical containment violation: ${file.name}")
        }
        // Verify no parent segment between rootPath and canonicalPath is a symlink
        val rel = rootPath.relativize(canonicalPath)
        var cursor = rootPath
        for (i in 0 until rel.nameCount) {
            cursor = cursor.resolve(rel.getName(i))
            if (Files.isSymbolicLink(cursor)) {
                throw SecurityException("Parent symbolic link detected: $cursor")
            }
        }
    }

    fun listVisibleChildren(parentDocumentId: String): List<ResolvedDocument> {
        val parent = resolveDocumentId(parentDocumentId, requireExists = false)
        if (!Files.isDirectory(parent.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            return emptyList()
        }
        val children = parent.file.listFiles() ?: return emptyList()
        val resolved = ArrayList<ResolvedDocument>(children.size)
        for (child in children) {
            if (Files.isSymbolicLink(child.toPath())) continue
            val childName = child.name
            val childDocId = if (parent.isRoot) {
                childName
            } else {
                "${parent.documentId}/$childName"
            }
            val candidate = runCatching { resolveDocumentId(childDocId, requireExists = true) }
                .getOrNull() ?: continue
            if (parent.isRoot && !Files.isDirectory(candidate.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                continue
            }
            resolved += candidate
        }
        return resolved.sortedWith(
            compareBy<ResolvedDocument> { !it.file.isDirectory }
                .thenBy { it.file.name.lowercase() },
        )
    }

    fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val parent = runCatching { resolveDocumentId(parentDocumentId, requireExists = false) }
            .getOrNull() ?: return false
        val child = runCatching { resolveDocumentId(documentId, requireExists = false) }
            .getOrNull() ?: return false
        if (parent.isRoot) return true
        if (child.isRoot) return false
        return child.documentId == parent.documentId ||
            child.documentId.startsWith("${parent.documentId}/")
    }

    fun deleteSafely(doc: ResolvedDocument) {
        assertMutable(doc, DocumentMutation.DELETE)
        deleteTreeNoFollow(doc.file)
    }

    private fun deleteTreeNoFollow(target: File) {
        val path = target.toPath()
        if (Files.isSymbolicLink(path)) {
            if (!Files.deleteIfExists(path)) {
                throw IOException("Failed to delete link: ${target.name}")
            }
            return
        }
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            target.listFiles()?.forEach { child ->
                deleteTreeNoFollow(child)
            }
        }
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !target.delete()) {
            throw IOException("Failed to delete ${target.name}")
        }
    }

    private fun parseAndValidateDocumentId(documentId: String): Pair<String, List<String>> {
        if (documentId.isEmpty()) {
            throw SecurityException("Document ID must not be empty")
        }
        if (documentId.contains('\u0000')) {
            throw SecurityException("Document ID contains NUL byte")
        }
        if (documentId.contains('\\')) {
            throw SecurityException("Backslash forbidden in document ID: $documentId")
        }
        if (documentId.startsWith("/") || documentId.endsWith("/")) {
            throw SecurityException("Leading or trailing slash forbidden in document ID: $documentId")
        }
        if (WINDOWS_DRIVE_REGEX.matches(documentId)) {
            throw SecurityException("Drive prefix forbidden in document ID: $documentId")
        }

        val segments = documentId.split('/')
        val serverId = segments[0]
        if (!SERVER_ID_REGEX.matches(serverId)) {
            throw SecurityException("Invalid server ID in document ID: $documentId")
        }

        val relSegments = segments.drop(1)
        for (segment in relSegments) {
            if (segment.isEmpty() || segment.isBlank()) {
                throw SecurityException("Blank path segment in document ID: $documentId")
            }
            if (segment == "." || segment == "..") {
                throw SecurityException("Traversal segment forbidden in document ID: $documentId")
            }
            if (segment.length > MAX_DISPLAY_NAME_LENGTH) {
                throw SecurityException("Path segment exceeds $MAX_DISPLAY_NAME_LENGTH chars: $documentId")
            }
            if (segment.startsWith(BLOCKED_HIDDEN_PREFIX)) {
                throw SecurityException("Access to hidden internal file is forbidden: $documentId")
            }
        }

        if (relSegments.isNotEmpty() && relSegments[0] in BLOCKED_ROOT_ENTRIES) {
            throw SecurityException("Access to protected path is forbidden: $documentId")
        }

        return serverId to relSegments
    }
}
