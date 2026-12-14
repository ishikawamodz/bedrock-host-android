package com.ishikawamodz.bedrockhost.ui.files

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.service.ServerManager
import com.ishikawamodz.bedrockhost.storage.BackupEntry
import com.ishikawamodz.bedrockhost.storage.ContentPackImporter
import com.ishikawamodz.bedrockhost.storage.DocumentMutation
import com.ishikawamodz.bedrockhost.storage.ImportedContentType
import com.ishikawamodz.bedrockhost.storage.ServerPathGuard
import com.ishikawamodz.bedrockhost.storage.WorldBackupManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

@Immutable
data class FileBrowserEntry(
    val documentId: String,
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
    val isLiveLocked: Boolean,
    val isAncestorOfLiveLock: Boolean,
    val isEditableText: Boolean,
)

@Immutable
data class FileEditorState(
    val documentId: String,
    val fileName: String,
    val relativePath: String,
    val content: String,
    val originalContent: String,
    val isReadOnly: Boolean,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
) {
    val hasChanges: Boolean
        get() = content != originalContent
}

@Immutable
data class FilesUiState(
    val selectedServer: ServerInstance? = null,
    val isSelectedServerRunning: Boolean = false,
    val currentRelativePath: String = "",
    val entries: List<FileBrowserEntry> = emptyList(),
    val backups: List<BackupEntry> = emptyList(),
    val isLoading: Boolean = false,
    val isImporting: Boolean = false,
    val isBackingUp: Boolean = false,
    val isRestoring: Boolean = false,
    val editor: FileEditorState? = null,
) {
    val breadcrumbs: List<String>
        get() = if (currentRelativePath.isEmpty()) {
            emptyList()
        } else {
            currentRelativePath.split('/').filter { it.isNotEmpty() }
        }

    val isCurrentDirLiveLocked: Boolean
        get() = isSelectedServerRunning &&
            Regex("^worlds/[^/]+/db(?:/.*)?$").matches(currentRelativePath)
}

private data class FilesLocalState(
    val loadedForServerId: String? = null,
    val currentRelativePath: String = "",
    val entries: List<FileBrowserEntry> = emptyList(),
    val backups: List<BackupEntry> = emptyList(),
    val isLoading: Boolean = false,
    val isImporting: Boolean = false,
    val isBackingUp: Boolean = false,
    val isRestoring: Boolean = false,
    val editor: FileEditorState? = null,
)

class FilesViewModel(
    private val serverRepository: ServerRepository,
    private val serverManager: ServerManager,
    private val serversRootDir: File,
    private val contentPackImporter: ContentPackImporter,
    private val worldBackupManager: WorldBackupManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    companion object {
        const val MAX_EDITABLE_TEXT_BYTES = 512L * 1024L

        val EDITABLE_EXTENSIONS: Set<String> = setOf(
            "json",
            "js",
            "ts",
            "mcfunction",
            "properties",
            "txt",
            "lang",
            "yml",
            "yaml",
        )

        fun isEditableTextFile(fileName: String, sizeBytes: Long): Boolean {
            if (sizeBytes > MAX_EDITABLE_TEXT_BYTES) return false
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return ext in EDITABLE_EXTENSIONS
        }
    }

    private val pathGuard = ServerPathGuard(
        serversRootDir = serversRootDir,
        isServerActive = { id -> serverManager.isServerActive(id) },
        isLiveLockedPath = { id, rel -> serverManager.isLiveLockedPath(id, rel) },
    )

    private val localState = MutableStateFlow(FilesLocalState())
    private val messages = Channel<String>(Channel.BUFFERED)
    val messageEvents: Flow<String> = messages.receiveAsFlow()

    private var refreshJob: Job? = null

    val uiState: StateFlow<FilesUiState> = combine(
        serverRepository.snapshot,
        serverManager.runtimeState,
        localState,
    ) { snap, runtime, local ->
        val selected = snap.selectedServer
        val isRunning = selected != null &&
            runtime.isRunningOrStarting &&
            runtime.activeServer?.id == selected.id
        val matchesServer = selected != null && local.loadedForServerId == selected.id
        FilesUiState(
            selectedServer = selected,
            isSelectedServerRunning = isRunning,
            currentRelativePath = if (matchesServer) local.currentRelativePath else "",
            entries = if (matchesServer) local.entries else emptyList(),
            backups = if (matchesServer) local.backups else emptyList(),
            isLoading = local.isLoading,
            isImporting = local.isImporting,
            isBackingUp = local.isBackingUp,
            isRestoring = local.isRestoring,
            editor = if (matchesServer) local.editor else null,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = FilesUiState(),
    )

    fun loadForSelectedServer() {
        refreshDirectory(resetPathIfServerChanged = true)
    }

    fun refresh() {
        refreshDirectory(resetPathIfServerChanged = false)
    }

    fun navigateTo(relativePath: String) {
        localState.update { it.copy(currentRelativePath = relativePath) }
        refreshDirectory(resetPathIfServerChanged = false)
    }

    fun navigateUp() {
        val cur = localState.value.currentRelativePath
        if (cur.isEmpty()) return
        val parent = cur.substringBeforeLast('/', "")
        navigateTo(parent)
    }

    fun navigateToBreadcrumb(index: Int) {
        if (index < 0) {
            navigateTo("")
            return
        }
        val parts = localState.value.currentRelativePath
            .split('/')
            .filter { it.isNotEmpty() }
        val target = parts.take(index + 1).joinToString("/")
        navigateTo(target)
    }

    fun createFolder(name: String) {
        val server = uiState.value.selectedServer ?: return
        val parentDocId = ServerPathGuard.buildDocumentId(server.id, localState.value.currentRelativePath)
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    val target = pathGuard.resolveChildForCreate(parentDocId, name.trim())
                    if (Files.exists(target.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        throw IOException("Folder already exists: ${target.file.name}")
                    }
                    if (!target.file.mkdir()) {
                        throw IOException("Failed to create folder: ${target.file.name}")
                    }
                    pathGuard.assertCanonicalContainment(target.file)
                    target.file.name
                }
            }
            result.onSuccess { createdName ->
                messages.trySend("Created folder $createdName")
                refresh()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Failed to create folder")
            }
        }
    }

    fun createFile(name: String) {
        val server = uiState.value.selectedServer ?: return
        val parentDocId = ServerPathGuard.buildDocumentId(server.id, localState.value.currentRelativePath)
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    val target = pathGuard.resolveChildForCreate(parentDocId, name.trim())
                    if (Files.exists(target.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        throw IOException("File already exists: ${target.file.name}")
                    }
                    if (!target.file.createNewFile()) {
                        throw IOException("Failed to create file: ${target.file.name}")
                    }
                    pathGuard.assertCanonicalContainment(target.file)
                    target
                }
            }
            result.onSuccess { created ->
                messages.trySend("Created ${created.file.name}")
                refresh()
                if (isEditableTextFile(created.file.name, 0L)) {
                    localState.update {
                        it.copy(
                            editor = FileEditorState(
                                documentId = created.documentId,
                                fileName = created.file.name,
                                relativePath = created.relativePath,
                                content = "",
                                originalContent = "",
                                isReadOnly = created.isLiveLocked,
                            ),
                        )
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Failed to create file")
            }
        }
    }

    fun renameEntry(documentId: String, newName: String) {
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    val (source, target) = pathGuard.resolveRenameTarget(documentId, newName.trim())
                    if (Files.exists(target.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                        throw IOException("Target already exists: ${target.file.name}")
                    }
                    try {
                        Files.move(source.file.toPath(), target.file.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    } catch (_: IOException) {
                        Files.move(source.file.toPath(), target.file.toPath())
                    }
                    pathGuard.assertCanonicalContainment(target.file)
                    target.file.name
                }
            }
            result.onSuccess { renamed ->
                messages.trySend("Renamed to $renamed")
                refresh()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Rename failed")
            }
        }
    }

    fun deleteEntry(documentId: String) {
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    val doc = pathGuard.resolveDocumentId(documentId, requireExists = true)
                    val name = doc.file.name
                    pathGuard.deleteSafely(doc)
                    name
                }
            }
            result.onSuccess { name ->
                messages.trySend("Deleted $name")
                refresh()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Delete failed")
            }
        }
    }

    fun openFileForEdit(entry: FileBrowserEntry) {
        if (entry.isDirectory) {
            navigateTo(entry.relativePath)
            return
        }
        if (entry.sizeBytes > MAX_EDITABLE_TEXT_BYTES) {
            messages.trySend("File exceeds 512 KB editor limit")
            return
        }
        if (!entry.isEditableText) {
            messages.trySend("Binary or unsupported format; use Android Files / MT Manager via SAF")
            return
        }
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    val doc = pathGuard.resolveDocumentId(entry.documentId, requireExists = true)
                    val len = doc.file.length()
                    if (len > MAX_EDITABLE_TEXT_BYTES) {
                        throw IOException("File exceeds 512 KB editor limit")
                    }
                    val text = doc.file.readText(StandardCharsets.UTF_8)
                    doc to text
                }
            }
            result.onSuccess { (doc, text) ->
                localState.update {
                    it.copy(
                        editor = FileEditorState(
                            documentId = doc.documentId,
                            fileName = doc.file.name,
                            relativePath = doc.relativePath,
                            content = text,
                            originalContent = text,
                            isReadOnly = doc.isLiveLocked,
                        ),
                    )
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Failed to open file")
            }
        }
    }

    fun updateEditorContent(nextContent: String) {
        localState.update { state ->
            val current = state.editor ?: return@update state
            state.copy(editor = current.copy(content = nextContent, errorMessage = null))
        }
    }

    fun dismissEditor() {
        localState.update { it.copy(editor = null) }
    }

    fun saveEditor(triggerReload: Boolean) {
        val currentEditor = localState.value.editor ?: return
        val isRunning = uiState.value.isSelectedServerRunning
        if (currentEditor.isReadOnly) {
            messages.trySend("File is write-locked while server is running")
            return
        }
        localState.update { it.copy(editor = currentEditor.copy(isSaving = true, errorMessage = null)) }
        viewModelScope.launch {
            val writeResult = withContext(ioDispatcher) {
                runCatching {
                    val doc = pathGuard.resolveDocumentId(currentEditor.documentId, requireExists = false)
                    pathGuard.assertMutable(doc, DocumentMutation.WRITE)
                    writeFileAtomically(doc.file, currentEditor.content)
                    pathGuard.assertCanonicalContainment(doc.file)
                }
            }
            writeResult.onSuccess {
                var reloadNote = ""
                if (triggerReload && isRunning) {
                    val reloadRes = serverManager.sendCommand("reload")
                    reloadNote = if (reloadRes.isSuccess) {
                        " & sent /reload"
                    } else {
                        " (saved, but /reload failed)"
                    }
                }
                localState.update { state ->
                    val ed = state.editor ?: return@update state
                    state.copy(
                        editor = ed.copy(
                            originalContent = currentEditor.content,
                            isSaving = false,
                            errorMessage = null,
                        ),
                    )
                }
                messages.trySend("Saved ${currentEditor.fileName}$reloadNote")
                refresh()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val msg = err.message ?: "Failed to save file"
                localState.update { state ->
                    val ed = state.editor ?: return@update state
                    state.copy(editor = ed.copy(isSaving = false, errorMessage = msg))
                }
                messages.trySend(msg)
            }
        }
    }

    fun importArchiveTempFile(tempFile: File, originalFileName: String) {
        val server = uiState.value.selectedServer
        if (server == null) {
            tempFile.delete()
            return
        }
        if (localState.value.isImporting) {
            tempFile.delete()
            return
        }
        localState.update { it.copy(isImporting = true) }
        viewModelScope.launch {
            try {
                val serverDir = serverRepository.serverDirectory(server.id)
                val result = contentPackImporter.importArchive(
                    archiveFile = tempFile,
                    originalFileName = originalFileName,
                    serverId = server.id,
                    serverDir = serverDir,
                )
                result.onSuccess { imported ->
                    val summary = if (imported.items.size == 1) {
                        val item = imported.items.single()
                        val kind = when (item.type) {
                            ImportedContentType.BEHAVIOR_PACK -> "behavior pack"
                            ImportedContentType.RESOURCE_PACK -> "resource pack"
                            ImportedContentType.WORLD -> "world"
                        }
                        "Imported $kind '${item.displayName}' -> ${item.destinationPath}"
                    } else {
                        "Imported ${imported.items.size} items (${imported.behaviorPackCount} BP, ${imported.resourcePackCount} RP)"
                    }
                    messages.trySend(summary)
                    refresh()
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    messages.trySend(err.message ?: "Import failed")
                }
            } finally {
                withContext(ioDispatcher) { tempFile.delete() }
                localState.update { it.copy(isImporting = false) }
            }
        }
    }

    fun createBackup() {
        val server = uiState.value.selectedServer ?: return
        if (localState.value.isBackingUp || localState.value.isRestoring) return
        localState.update { it.copy(isBackingUp = true) }
        viewModelScope.launch {
            try {
                val serverDir = serverRepository.serverDirectory(server.id)
                val result = worldBackupManager.createBackup(
                    serverId = server.id,
                    serverDir = serverDir,
                    serverManager = serverManager,
                )
                result.onSuccess { res ->
                    val mode = if (res.isHotBackup) "Hot backup" else "Backup"
                    val pruneSuffix = if (res.prunedCount > 0) " (${res.prunedCount} old pruned)" else ""
                    messages.trySend("$mode created: ${res.entry.fileName}$pruneSuffix")
                    refresh()
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    messages.trySend(err.message ?: "Backup failed")
                }
            } finally {
                localState.update { it.copy(isBackingUp = false) }
            }
        }
    }

    fun restoreBackup(fileName: String) {
        val server = uiState.value.selectedServer ?: return
        if (localState.value.isRestoring || localState.value.isBackingUp) return
        val isRunning = serverManager.isServerActive(server.id)
        if (isRunning) {
            messages.trySend("Stop the server before restoring a backup")
            return
        }
        localState.update { it.copy(isRestoring = true) }
        viewModelScope.launch {
            try {
                val serverDir = serverRepository.serverDirectory(server.id)
                val result = worldBackupManager.restoreBackup(
                    serverDir = serverDir,
                    backupFileName = fileName,
                    isServerRunning = serverManager.isServerActive(server.id),
                )
                result.onSuccess {
                    messages.trySend("Restored worlds from $fileName")
                    refresh()
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    messages.trySend(err.message ?: "Restore failed")
                }
            } finally {
                localState.update { it.copy(isRestoring = false) }
            }
        }
    }

    fun deleteBackup(fileName: String) {
        val server = uiState.value.selectedServer ?: return
        viewModelScope.launch {
            val serverDir = serverRepository.serverDirectory(server.id)
            val result = worldBackupManager.deleteBackup(serverDir, fileName)
            result.onSuccess {
                messages.trySend("Deleted backup $fileName")
                refresh()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Failed to delete backup")
            }
        }
    }

    private fun refreshDirectory(resetPathIfServerChanged: Boolean) {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            val server = serverRepository.snapshot.first().selectedServer ?: return@launch
            val serverChanged = localState.value.loadedForServerId != server.id
            val relPath = if (resetPathIfServerChanged && serverChanged) {
                ""
            } else {
                localState.value.currentRelativePath
            }
            localState.update {
                it.copy(
                    isLoading = true,
                    currentRelativePath = relPath,
                    editor = if (serverChanged) null else it.editor,
                )
            }

            val loaded = withContext(ioDispatcher) {
                val serverDir = serverRepository.serverDirectory(server.id).apply { mkdirs() }
                val targetDocId = ServerPathGuard.buildDocumentId(server.id, relPath)
                val children = runCatching { pathGuard.listVisibleChildren(targetDocId) }
                    .getOrElse {
                        // Fallback to server root if previously visited folder was deleted externally
                        pathGuard.listVisibleChildren(server.id)
                    }
                val entries = children.map { doc ->
                    val isDir = Files.isDirectory(doc.file.toPath(), LinkOption.NOFOLLOW_LINKS)
                    val size = if (isDir) 0L else doc.file.length().coerceAtLeast(0L)
                    FileBrowserEntry(
                        documentId = doc.documentId,
                        name = doc.file.name,
                        relativePath = doc.relativePath,
                        isDirectory = isDir,
                        sizeBytes = size,
                        lastModifiedEpochMs = doc.file.lastModified(),
                        isLiveLocked = doc.isLiveLocked,
                        isAncestorOfLiveLock = doc.isAncestorOfLiveLock,
                        isEditableText = !isDir && isEditableTextFile(doc.file.name, size),
                    )
                }
                val backups = worldBackupManager.listBackups(serverDir)
                entries to backups
            }

            localState.update {
                it.copy(
                    loadedForServerId = server.id,
                    currentRelativePath = relPath,
                    entries = loaded.first,
                    backups = loaded.second,
                    isLoading = false,
                )
            }
        }
    }

    private fun writeFileAtomically(targetFile: File, content: String) {
        val parent = targetFile.parentFile
            ?: throw IOException("Target file has no parent directory")
        parent.mkdirs()
        val tempFile = File(parent, ".${targetFile.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(content.toByteArray(StandardCharsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            try {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: IOException) {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } finally {
            tempFile.delete()
        }
    }

    class Factory(
        private val serverRepository: ServerRepository,
        private val serverManager: ServerManager,
        private val serversRootDir: File,
        private val contentPackImporter: ContentPackImporter,
        private val worldBackupManager: WorldBackupManager,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return FilesViewModel(
                serverRepository = serverRepository,
                serverManager = serverManager,
                serversRootDir = serversRootDir,
                contentPackImporter = contentPackImporter,
                worldBackupManager = worldBackupManager,
            ) as T
        }
    }
}
