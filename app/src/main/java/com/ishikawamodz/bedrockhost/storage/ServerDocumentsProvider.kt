package com.ishikawamodz.bedrockhost.storage

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import com.ishikawamodz.bedrockhost.R
import com.ishikawamodz.bedrockhost.service.ServerManagerRegistry
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

/**
 * Storage Access Framework (SAF) [DocumentsProvider] exposing strictly `filesDir/servers/`
 * to external file managers (Android Files, MT Manager, ZArchiver) with live LevelDB write-lock
 * protection enforced on every entry point via [ServerPathGuard].
 */
class ServerDocumentsProvider : DocumentsProvider() {

    companion object {
        private const val ROOT_ID = "bedrock_host_servers"

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_MIME_TYPES,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_AVAILABLE_BYTES,
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE,
        )
    }

    private fun guard(): ServerPathGuard {
        val ctx = context ?: throw IllegalStateException("Provider context unavailable")
        val serversRoot = File(ctx.filesDir, "servers")
        return ServerPathGuard(
            serversRootDir = serversRoot,
            isServerActive = { serverId ->
                ServerManagerRegistry.getOrNull()?.isServerActive(serverId) == true
            },
            isLiveLockedPath = { serverId, relativePath ->
                ServerManagerRegistry.getOrNull()?.isLiveLockedPath(serverId, relativePath) == true
            },
        )
    }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val ctx = context ?: throw IllegalStateException("Provider context unavailable")
        val serversRoot = File(ctx.filesDir, "servers").apply { mkdirs() }
        val result = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        result.newRow().apply {
            add(Root.COLUMN_ROOT_ID, ROOT_ID)
            add(Root.COLUMN_MIME_TYPES, "*/*")
            add(
                Root.COLUMN_FLAGS,
                Root.FLAG_LOCAL_ONLY or
                    Root.FLAG_SUPPORTS_CREATE or
                    Root.FLAG_SUPPORTS_IS_CHILD,
            )
            add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
            add(Root.COLUMN_TITLE, ctx.getString(R.string.app_name))
            add(Root.COLUMN_SUMMARY, ctx.getString(R.string.saf_root_summary))
            add(Root.COLUMN_DOCUMENT_ID, ServerPathGuard.ROOT_DOCUMENT_ID)
            add(Root.COLUMN_AVAILABLE_BYTES, serversRoot.usableSpace)
        }
        return result
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val g = guard()
        val resolved = g.resolveDocumentId(documentId, requireExists = documentId != ServerPathGuard.ROOT_DOCUMENT_ID)
        if (resolved.isRoot) {
            resolved.file.mkdirs()
        }
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        includeDocumentRow(result, resolved)
        return result
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val g = guard()
        val parent = g.resolveDocumentId(parentDocumentId, requireExists = parentDocumentId != ServerPathGuard.ROOT_DOCUMENT_ID)
        if (parent.isRoot) {
            parent.file.mkdirs()
        }
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        for (child in g.listVisibleChildren(parentDocumentId)) {
            includeDocumentRow(result, child)
        }
        return result
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor {
        val g = guard()
        val resolved = g.resolveDocumentId(documentId, requireExists = true)
        g.assertOpenModeAllowed(resolved, mode)
        val accessMode = ParcelFileDescriptor.parseMode(mode)
        return ParcelFileDescriptor.open(resolved.file, accessMode)
    }

    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String,
    ): String {
        val g = guard()
        val candidate = resolveUniqueChildForCreate(g, parentDocumentId, displayName)
        val created = if (mimeType == Document.MIME_TYPE_DIR) {
            candidate.file.mkdir()
        } else {
            candidate.file.createNewFile()
        }
        if (!created) {
            throw FileNotFoundException("Could not create document: ${candidate.documentId}")
        }
        g.assertCanonicalContainment(candidate.file)
        return candidate.documentId
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        val g = guard()
        val (source, target) = g.resolveRenameTarget(documentId, displayName)
        if (Files.exists(target.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Destination already exists: ${target.documentId}")
        }
        moveFileNoFollow(source.file, target.file)
        g.assertCanonicalContainment(target.file)
        return target.documentId
    }

    override fun deleteDocument(documentId: String) {
        val g = guard()
        val resolved = g.resolveDocumentId(documentId, requireExists = true)
        g.deleteSafely(resolved)
    }

    override fun moveDocument(
        sourceDocumentId: String,
        sourceParentDocumentId: String,
        targetParentDocumentId: String,
    ): String {
        val g = guard()
        g.resolveDocumentId(sourceParentDocumentId, requireExists = true)
        val (source, target) = g.resolveMove(sourceDocumentId, targetParentDocumentId)
        if (Files.exists(target.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Destination already exists: ${target.documentId}")
        }
        moveFileNoFollow(source.file, target.file)
        g.assertCanonicalContainment(target.file)
        return target.documentId
    }

    override fun copyDocument(
        sourceDocumentId: String,
        targetParentDocumentId: String,
    ): String {
        val g = guard()
        val source = g.resolveDocumentId(sourceDocumentId, requireExists = true)
        val desiredName = pickUniqueDisplayName(g, targetParentDocumentId, source.file.name)
        val (validatedSource, target) = g.resolveCopy(
            sourceDocumentId = sourceDocumentId,
            targetParentDocumentId = targetParentDocumentId,
            targetDisplayName = desiredName,
        )
        copyTreeNoFollow(validatedSource.file, target.file, g)
        g.assertCanonicalContainment(target.file)
        return target.documentId
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        return guard().isChildDocument(parentDocumentId, documentId)
    }

    private fun includeDocumentRow(cursor: MatrixCursor, doc: ResolvedDocument) {
        val file = doc.file
        val isDir = doc.isRoot || Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS)
        val mimeType = if (isDir) Document.MIME_TYPE_DIR else guessMimeType(file.name)
        val displayName = if (doc.isRoot) {
            context?.getString(R.string.app_name) ?: "Bedrock Host"
        } else {
            file.name
        }
        val flags = computeDocumentFlags(doc, isDir)

        cursor.newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, doc.documentId)
            add(Document.COLUMN_MIME_TYPE, mimeType)
            add(Document.COLUMN_DISPLAY_NAME, displayName)
            add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            add(Document.COLUMN_FLAGS, flags)
            add(Document.COLUMN_SIZE, if (isDir) 0L else file.length())
        }
    }

    private fun computeDocumentFlags(doc: ResolvedDocument, isDir: Boolean): Int {
        if (doc.isRoot) return 0
        if (doc.isLiveLocked) return 0
        if (doc.isServerRoot) {
            return if (doc.isAncestorOfLiveLock) {
                0
            } else {
                Document.FLAG_DIR_SUPPORTS_CREATE
            }
        }
        if (doc.isAncestorOfLiveLock) {
            return 0
        }
        return if (isDir) {
            Document.FLAG_DIR_SUPPORTS_CREATE or
                Document.FLAG_SUPPORTS_DELETE or
                Document.FLAG_SUPPORTS_RENAME or
                Document.FLAG_SUPPORTS_MOVE or
                Document.FLAG_SUPPORTS_COPY
        } else {
            Document.FLAG_SUPPORTS_WRITE or
                Document.FLAG_SUPPORTS_DELETE or
                Document.FLAG_SUPPORTS_RENAME or
                Document.FLAG_SUPPORTS_MOVE or
                Document.FLAG_SUPPORTS_COPY
        }
    }

    private fun resolveUniqueChildForCreate(
        guard: ServerPathGuard,
        parentDocumentId: String,
        displayName: String,
    ): ResolvedDocument {
        val uniqueName = pickUniqueDisplayName(guard, parentDocumentId, displayName)
        return guard.resolveChildForCreate(parentDocumentId, uniqueName)
    }

    private fun pickUniqueDisplayName(
        guard: ServerPathGuard,
        parentDocumentId: String,
        displayName: String,
    ): String {
        val baseCandidate = guard.resolveChildForCreate(parentDocumentId, displayName)
        if (!Files.exists(baseCandidate.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            return displayName
        }
        val dotIndex = displayName.lastIndexOf('.')
        val stem = if (dotIndex > 0) displayName.substring(0, dotIndex) else displayName
        val ext = if (dotIndex > 0) displayName.substring(dotIndex) else ""
        for (i in 1..999) {
            val suffix = " ($i)"
            val maxStemLen = (ServerPathGuard.MAX_DISPLAY_NAME_LENGTH - suffix.length - ext.length)
                .coerceAtLeast(1)
            val attempt = "${stem.take(maxStemLen)}$suffix$ext"
            val resolved = guard.resolveChildForCreate(parentDocumentId, attempt)
            if (!Files.exists(resolved.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                return attempt
            }
        }
        throw IOException("Unable to allocate unique document name for $displayName")
    }

    private fun moveFileNoFollow(source: File, target: File) {
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) {
            Files.move(source.toPath(), target.toPath())
        }
    }

    private fun copyTreeNoFollow(source: File, target: File, guard: ServerPathGuard) {
        val srcPath = source.toPath()
        if (Files.isSymbolicLink(srcPath)) {
            throw SecurityException("Refusing to copy symbolic link: ${source.name}")
        }
        if (Files.isDirectory(srcPath, LinkOption.NOFOLLOW_LINKS)) {
            if (!target.exists() && !target.mkdirs()) {
                throw IOException("Failed to create directory: ${target.name}")
            }
            guard.assertCanonicalContainment(target)
            source.listFiles()?.forEach { child ->
                if (!Files.isSymbolicLink(child.toPath())) {
                    copyTreeNoFollow(child, File(target, child.name), guard)
                }
            }
        } else if (Files.isRegularFile(srcPath, LinkOption.NOFOLLOW_LINKS)) {
            Files.copy(srcPath, target.toPath(), LinkOption.NOFOLLOW_LINKS)
            guard.assertCanonicalContainment(target)
        }
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty()) return "application/octet-stream"
        return when (ext) {
            "properties", "mcfunction", "lang", "txt", "log" -> "text/plain"
            "json" -> "application/json"
            "js", "mjs" -> "text/javascript"
            "ts" -> "text/plain"
            "yml", "yaml" -> "text/yaml"
            "zip", "mcpack", "mcaddon", "mcworld" -> "application/zip"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: "application/octet-stream"
        }
    }
}
