package com.ishikawamodz.bedrockhost.ui.files

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.service.ServerManager
import com.ishikawamodz.bedrockhost.storage.BackupEntry
import com.ishikawamodz.bedrockhost.storage.BedrockPackCategory
import com.ishikawamodz.bedrockhost.storage.BedrockPackManager
import com.ishikawamodz.bedrockhost.storage.ConflictPolicy
import com.ishikawamodz.bedrockhost.storage.ContentPackImporter
import com.ishikawamodz.bedrockhost.storage.DocumentMutation
import com.ishikawamodz.bedrockhost.storage.ExtractMode
import com.ishikawamodz.bedrockhost.storage.FileArchiveManager
import com.ishikawamodz.bedrockhost.storage.ImportedContentType
import com.ishikawamodz.bedrockhost.storage.InstalledBedrockPack
import com.ishikawamodz.bedrockhost.storage.PackInventory
import com.ishikawamodz.bedrockhost.storage.ServerPathGuard
import com.ishikawamodz.bedrockhost.storage.UploadResult
import com.ishikawamodz.bedrockhost.storage.WorldBackupManager
import com.ishikawamodz.bedrockhost.storage.WorldEntry
import com.ishikawamodz.bedrockhost.storage.WorldsAndProfileManager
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
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

enum class FilesSubTab(val label: String) {
    BROWSE("Browse"),
    WORLDS("Worlds"),
    PACKS("Packs"),
    BACKUPS("Backups"),
}

enum class FileSortMode(val label: String) {
    NAME("Name"),
    NEWEST("Newest"),
    LARGEST("Largest"),
}

enum class ClipboardOpMode {
    COPY,
    MOVE,
}

enum class UploadConflictResolution {
    REPLACE,
    KEEP_BOTH,
    REPLACE_ALL,
    SKIP,
    CANCEL_ALL,
}

data class QueuedUploadItem(
    val displayName: String,
    val openInputStream: () -> InputStream?,
)

@Immutable
data class UploadConflictState(
    val fileName: String,
    val remainingCount: Int,
)

@Immutable
data class FileClipboardState(
    val serverId: String,
    val relativePaths: List<String>,
    val mode: ClipboardOpMode,
)

@Immutable
data class ShareFileEvent(
    val file: File,
    val mimeType: String,
)

@Immutable
sealed interface PendingDeviceExport {
    val suggestedFileName: String
    val mimeType: String

    @Immutable
    data class SingleEntry(
        val serverId: String,
        val relativePath: String,
        val isDirectory: Boolean,
        override val suggestedFileName: String,
        override val mimeType: String,
    ) : PendingDeviceExport

    @Immutable
    data class MultiEntries(
        val serverId: String,
        val relativePaths: List<String>,
        override val suggestedFileName: String,
        override val mimeType: String = "application/zip",
    ) : PendingDeviceExport

    @Immutable
    data class WorldMcworld(
        val serverId: String,
        val worldFolderName: String,
        override val suggestedFileName: String,
        override val mimeType: String = "application/zip",
    ) : PendingDeviceExport

    @Immutable
    data class BackupFile(
        val serverId: String,
        val backupFileName: String,
        override val suggestedFileName: String,
        override val mimeType: String = "application/zip",
    ) : PendingDeviceExport
}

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
    val isExtractableArchive: Boolean = false,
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
    val subTab: FilesSubTab = FilesSubTab.BROWSE,
    val currentRelativePath: String = "",
    val searchQuery: String = "",
    val sortMode: FileSortMode = FileSortMode.NAME,
    val entries: List<FileBrowserEntry> = emptyList(),
    val selectedRelativePaths: Set<String> = emptySet(),
    val clipboard: FileClipboardState? = null,
    val worlds: List<WorldEntry> = emptyList(),
    val packInventory: PackInventory? = null,
    val selectedPackWorld: String? = null,
    val packCategoryFilter: BedrockPackCategory = BedrockPackCategory.BEHAVIOR,
    val showStockPacks: Boolean = false,
    val backups: List<BackupEntry> = emptyList(),
    val isLoading: Boolean = false,
    val isImporting: Boolean = false,
    val isBackingUp: Boolean = false,
    val isRestoring: Boolean = false,
    val isBusyOperation: Boolean = false,
    val busyOperationLabel: String? = null,
    val uploadConflict: UploadConflictState? = null,
    val pendingDeviceExport: PendingDeviceExport? = null,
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

    val isAnyOperationBusy: Boolean
        get() = isImporting || isBackingUp || isRestoring || isBusyOperation

    val visiblePacks: List<InstalledBedrockPack>
        get() = packInventory?.packs
            ?.filter { pack ->
                pack.category == packCategoryFilter && (showStockPacks || !pack.isStockPack)
            }
            ?: emptyList()
}

private data class FilesLocalState(
    val loadedForServerId: String? = null,
    val subTab: FilesSubTab = FilesSubTab.BROWSE,
    val currentRelativePath: String = "",
    val searchQuery: String = "",
    val sortMode: FileSortMode = FileSortMode.NAME,
    val rawEntries: List<FileBrowserEntry> = emptyList(),
    val selectedRelativePaths: Set<String> = emptySet(),
    val clipboard: FileClipboardState? = null,
    val worlds: List<WorldEntry> = emptyList(),
    val packInventory: PackInventory? = null,
    val selectedPackWorld: String? = null,
    val packCategoryFilter: BedrockPackCategory = BedrockPackCategory.BEHAVIOR,
    val showStockPacks: Boolean = false,
    val backups: List<BackupEntry> = emptyList(),
    val isLoading: Boolean = false,
    val isImporting: Boolean = false,
    val isBackingUp: Boolean = false,
    val isRestoring: Boolean = false,
    val isBusyOperation: Boolean = false,
    val busyOperationLabel: String? = null,
    val uploadConflict: UploadConflictState? = null,
    val pendingDeviceExport: PendingDeviceExport? = null,
    val editor: FileEditorState? = null,
)

class FilesViewModel(
    private val serverRepository: ServerRepository,
    private val serverManager: ServerManager,
    private val serversRootDir: File,
    private val contentPackImporter: ContentPackImporter,
    private val worldBackupManager: WorldBackupManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val cacheDir: File = File(serversRootDir.parentFile ?: serversRootDir, "cache"),
    pathGuardOverride: ServerPathGuard? = null,
    fileArchiveManagerOverride: FileArchiveManager? = null,
    bedrockPackManagerOverride: BedrockPackManager? = null,
    worldsAndProfileManagerOverride: WorldsAndProfileManager? = null,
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
            "cfg",
            "ini",
            "md",
            "log",
            "toml",
            "csv",
            "mcmeta",
            "wlist",
            "html",
            "htm",
            "xml",
            "sh",
            "bat",
            "env",
        )

        fun isEditableTextFile(fileName: String, sizeBytes: Long): Boolean {
            if (sizeBytes < 0L || sizeBytes > MAX_EDITABLE_TEXT_BYTES) return false
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return ext in EDITABLE_EXTENSIONS
        }

        internal fun filterAndSortEntries(
            entries: List<FileBrowserEntry>,
            searchQuery: String,
            sortMode: FileSortMode,
        ): List<FileBrowserEntry> {
            val needle = searchQuery.trim()
            val filtered = if (needle.isEmpty()) {
                entries
            } else {
                entries.filter { it.name.contains(needle, ignoreCase = true) }
            }
            val comparator = when (sortMode) {
                FileSortMode.NAME -> compareBy<FileBrowserEntry> { !it.isDirectory }
                    .thenBy { it.name.lowercase() }

                FileSortMode.NEWEST -> compareBy<FileBrowserEntry> { !it.isDirectory }
                    .thenByDescending { it.lastModifiedEpochMs }
                    .thenBy { it.name.lowercase() }

                FileSortMode.LARGEST -> compareBy<FileBrowserEntry> { !it.isDirectory }
                    .thenByDescending { it.sizeBytes }
                    .thenBy { it.name.lowercase() }
            }
            return filtered.sortedWith(comparator)
        }
    }

    private val pathGuard: ServerPathGuard = pathGuardOverride ?: ServerPathGuard(
        serversRootDir = serversRootDir,
        isServerActive = { id -> serverManager.isServerActive(id) },
        isLiveLockedPath = { id, rel -> serverManager.isLiveLockedPath(id, rel) },
    )

    private val fileArchiveManager: FileArchiveManager = fileArchiveManagerOverride ?: FileArchiveManager(
        serversRootDir = serversRootDir,
        cacheDir = cacheDir,
        pathGuard = pathGuard,
        ioDispatcher = ioDispatcher,
    )

    private val bedrockPackManager: BedrockPackManager = bedrockPackManagerOverride ?: BedrockPackManager(
        pathGuard = pathGuard,
        ioDispatcher = ioDispatcher,
    )

    private val worldsAndProfileManager: WorldsAndProfileManager = worldsAndProfileManagerOverride
        ?: WorldsAndProfileManager(
            serverRepository = serverRepository,
            cacheDir = cacheDir,
            pathGuard = pathGuard,
            worldBackupManager = worldBackupManager,
            isServerActive = { id -> serverManager.isServerActive(id) },
            ioDispatcher = ioDispatcher,
        )

    private val localState = MutableStateFlow(FilesLocalState())
    private val messages = Channel<String>(Channel.BUFFERED)
    val messageEvents: Flow<String> = messages.receiveAsFlow()

    private val shareChannel = Channel<ShareFileEvent>(Channel.BUFFERED)
    val shareEvents: Flow<ShareFileEvent> = shareChannel.receiveAsFlow()

    private var refreshJob: Job? = null

    // Sequential upload queue state (owned on ViewModel main thread; never holds open InputStreams)
    private val uploadQueue = ArrayDeque<QueuedUploadItem>()
    private var uploadBatchTargetServerId: String? = null
    private var uploadBatchTargetRelPath: String = ""
    private var uploadReplaceAllActive: Boolean = false
    private var uploadCompletedCount: Int = 0
    private var uploadSkippedCount: Int = 0
    private var uploadFailedCount: Int = 0
    private var isProcessingUploadQueue: Boolean = false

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
        val visibleEntries = if (matchesServer) {
            filterAndSortEntries(local.rawEntries, local.searchQuery, local.sortMode)
        } else {
            emptyList()
        }
        FilesUiState(
            selectedServer = selected,
            isSelectedServerRunning = isRunning,
            subTab = local.subTab,
            currentRelativePath = if (matchesServer) local.currentRelativePath else "",
            searchQuery = local.searchQuery,
            sortMode = local.sortMode,
            entries = visibleEntries,
            selectedRelativePaths = if (matchesServer) local.selectedRelativePaths else emptySet(),
            clipboard = local.clipboard?.takeIf { selected != null && it.serverId == selected.id },
            worlds = if (matchesServer) local.worlds else emptyList(),
            packInventory = if (matchesServer) local.packInventory else null,
            selectedPackWorld = if (matchesServer) local.selectedPackWorld else null,
            packCategoryFilter = local.packCategoryFilter,
            showStockPacks = local.showStockPacks,
            backups = if (matchesServer) local.backups else emptyList(),
            isLoading = local.isLoading,
            isImporting = local.isImporting,
            isBackingUp = local.isBackingUp,
            isRestoring = local.isRestoring,
            isBusyOperation = local.isBusyOperation,
            busyOperationLabel = local.busyOperationLabel,
            uploadConflict = local.uploadConflict,
            pendingDeviceExport = local.pendingDeviceExport,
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

    fun selectSubTab(tab: FilesSubTab) {
        localState.update { it.copy(subTab = tab, selectedRelativePaths = emptySet()) }
    }

    fun updateSearchQuery(query: String) {
        localState.update { it.copy(searchQuery = query) }
    }

    fun selectSortMode(mode: FileSortMode) {
        localState.update { it.copy(sortMode = mode) }
    }

    fun navigateTo(relativePath: String) {
        localState.update {
            it.copy(
                currentRelativePath = relativePath,
                selectedRelativePaths = emptySet(),
            )
        }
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

    fun toggleEntrySelection(relativePath: String) {
        localState.update { state ->
            val next = if (relativePath in state.selectedRelativePaths) {
                state.selectedRelativePaths - relativePath
            } else {
                state.selectedRelativePaths + relativePath
            }
            state.copy(selectedRelativePaths = next)
        }
    }

    fun clearSelection() {
        localState.update { it.copy(selectedRelativePaths = emptySet()) }
    }

    fun selectAllVisible() {
        val allVisible = uiState.value.entries.map { it.relativePath }.toSet()
        localState.update { it.copy(selectedRelativePaths = allVisible) }
    }

    // ---- Upload Queue (Sequential, Conflict-Resolving, Never Holding Streams Open) ----

    fun enqueueUploads(items: List<QueuedUploadItem>) {
        val server = uiState.value.selectedServer ?: return
        if (items.isEmpty()) return
        if (uiState.value.isCurrentDirLiveLocked) {
            messages.trySend("Cannot upload into live-locked world database while server is running")
            return
        }
        if (!isProcessingUploadQueue && localState.value.uploadConflict == null) {
            uploadBatchTargetServerId = server.id
            uploadBatchTargetRelPath = localState.value.currentRelativePath
            uploadReplaceAllActive = false
            uploadCompletedCount = 0
            uploadSkippedCount = 0
            uploadFailedCount = 0
        }
        items.forEach { uploadQueue.addLast(it) }
        if (!isProcessingUploadQueue && localState.value.uploadConflict == null) {
            processNextUploadInQueue()
        }
    }

    fun resolveUploadConflict(resolution: UploadConflictResolution) {
        val head = uploadQueue.firstOrNull()
        localState.update { it.copy(uploadConflict = null) }
        if (head == null) {
            finishUploadBatch()
            return
        }
        when (resolution) {
            UploadConflictResolution.REPLACE -> {
                uploadQueue.removeFirst()
                executeSingleUploadItem(head, ConflictPolicy.REPLACE)
            }

            UploadConflictResolution.KEEP_BOTH -> {
                uploadQueue.removeFirst()
                executeSingleUploadItem(head, ConflictPolicy.KEEP_BOTH)
            }

            UploadConflictResolution.REPLACE_ALL -> {
                uploadReplaceAllActive = true
                uploadQueue.removeFirst()
                executeSingleUploadItem(head, ConflictPolicy.REPLACE)
            }

            UploadConflictResolution.SKIP -> {
                uploadQueue.removeFirst()
                uploadSkippedCount += 1
                processNextUploadInQueue()
            }

            UploadConflictResolution.CANCEL_ALL -> {
                uploadQueue.clear()
                uploadReplaceAllActive = false
                isProcessingUploadQueue = false
                localState.update {
                    it.copy(isBusyOperation = false, busyOperationLabel = null, uploadConflict = null)
                }
                val summary = if (uploadCompletedCount > 0) {
                    "Uploaded $uploadCompletedCount file(s); remaining canceled"
                } else {
                    "Upload canceled"
                }
                messages.trySend(summary)
                refresh()
            }
        }
    }

    private fun processNextUploadInQueue() {
        val next = uploadQueue.firstOrNull()
        if (next == null) {
            finishUploadBatch()
            return
        }
        uploadQueue.removeFirst()
        val policy = if (uploadReplaceAllActive) ConflictPolicy.REPLACE else ConflictPolicy.ASK
        executeSingleUploadItem(next, policy)
    }

    private fun executeSingleUploadItem(item: QueuedUploadItem, policy: ConflictPolicy) {
        val serverId = uploadBatchTargetServerId ?: uiState.value.selectedServer?.id ?: run {
            finishUploadBatch()
            return
        }
        val destParentRel = uploadBatchTargetRelPath
        isProcessingUploadQueue = true
        localState.update {
            it.copy(
                isBusyOperation = true,
                busyOperationLabel = "Uploading ${item.displayName}…",
            )
        }
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                val stream = try {
                    item.openInputStream()
                } catch (t: Throwable) {
                    return@withContext Result.failure<UploadResult>(t)
                } ?: return@withContext Result.failure<UploadResult>(
                    IOException("Unable to open stream for ${item.displayName}"),
                )
                stream.use { input ->
                    fileArchiveManager.uploadStreamToFolder(
                        serverId = serverId,
                        destParentRelativePath = destParentRel,
                        rawDisplayName = item.displayName,
                        inputStream = input,
                        conflictPolicy = policy,
                    )
                }
            }

            isProcessingUploadQueue = false
            result.onSuccess { uploadRes ->
                when (uploadRes) {
                    is UploadResult.Uploaded -> {
                        uploadCompletedCount += 1
                        processNextUploadInQueue()
                    }

                    is UploadResult.Skipped -> {
                        uploadSkippedCount += 1
                        processNextUploadInQueue()
                    }

                    is UploadResult.ConflictDetected -> {
                        // Put item back at head of queue (stream already closed!) and prompt user
                        uploadQueue.addFirst(item)
                        localState.update {
                            it.copy(
                                isBusyOperation = false,
                                busyOperationLabel = null,
                                uploadConflict = UploadConflictState(
                                    fileName = uploadRes.fileName,
                                    remainingCount = uploadQueue.size,
                                ),
                            )
                        }
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                uploadFailedCount += 1
                messages.trySend("Upload failed (${item.displayName}): ${err.message ?: "Error"}")
                processNextUploadInQueue()
            }
        }
    }

    private fun finishUploadBatch() {
        isProcessingUploadQueue = false
        uploadReplaceAllActive = false
        localState.update {
            it.copy(isBusyOperation = false, busyOperationLabel = null, uploadConflict = null)
        }
        val parts = buildList {
            if (uploadCompletedCount > 0) add("Uploaded $uploadCompletedCount file(s)")
            if (uploadSkippedCount > 0) add("$uploadSkippedCount skipped")
            if (uploadFailedCount > 0) add("$uploadFailedCount failed")
        }
        if (parts.isNotEmpty()) {
            messages.trySend(parts.joinToString(", "))
        }
        uploadCompletedCount = 0
        uploadSkippedCount = 0
        uploadFailedCount = 0
        refresh()
    }

    // ---- File CRUD, Archive, Extract, Copy/Move/Duplicate ----

    fun createFolder(name: String) {
        val server = uiState.value.selectedServer ?: return
        val parentDocId = ServerPathGuard.buildDocumentId(server.id, localState.value.currentRelativePath)
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    val safeName = pathGuard.sanitizeDisplayName(name)
                    val target = pathGuard.resolveChildForCreate(parentDocId, safeName)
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
                    val safeName = pathGuard.sanitizeDisplayName(name)
                    val target = pathGuard.resolveChildForCreate(parentDocId, safeName)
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
                    val safeName = pathGuard.sanitizeDisplayName(newName)
                    val (source, target) = pathGuard.resolveRenameTarget(documentId, safeName)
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

    fun deleteSelectedEntries() {
        val server = uiState.value.selectedServer ?: return
        val targets = localState.value.selectedRelativePaths.toList()
        if (targets.isEmpty()) return
        runBusyOperation("Deleting ${targets.size} item(s)…") {
            val result = withContext(ioDispatcher) {
                runCatching {
                    var deleted = 0
                    val errors = mutableListOf<String>()
                    for (rel in FileArchiveManager.filterRedundantNestedPaths(targets)) {
                        val docId = ServerPathGuard.buildDocumentId(server.id, rel)
                        runCatching {
                            val doc = pathGuard.resolveDocumentId(docId, requireExists = true)
                            pathGuard.deleteSafely(doc)
                            deleted += 1
                        }.onFailure { err ->
                            errors += err.message ?: rel
                        }
                    }
                    deleted to errors
                }
            }
            result.onSuccess { (deleted, errors) ->
                clearSelection()
                val msg = if (errors.isEmpty()) {
                    "Deleted $deleted item(s)"
                } else {
                    "Deleted $deleted item(s); ${errors.size} failed (${errors.first()})"
                }
                messages.trySend(msg)
                refresh()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Delete failed")
            }
        }
    }

    fun duplicateEntry(relativePath: String) {
        val server = uiState.value.selectedServer ?: return
        runBusyOperation("Duplicating…") {
            val result = fileArchiveManager.duplicateEntry(server.id, relativePath)
            result.onSuccess { createdRel ->
                messages.trySend("Duplicated to ${createdRel.substringAfterLast('/')}")
                refresh()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Duplicate failed")
            }
        }
    }

    fun stageClipboard(relativePaths: List<String>, mode: ClipboardOpMode) {
        val server = uiState.value.selectedServer ?: return
        val cleaned = FileArchiveManager.filterRedundantNestedPaths(relativePaths)
        if (cleaned.isEmpty()) return
        localState.update {
            it.copy(
                clipboard = FileClipboardState(
                    serverId = server.id,
                    relativePaths = cleaned,
                    mode = mode,
                ),
                selectedRelativePaths = emptySet(),
            )
        }
        val verb = if (mode == ClipboardOpMode.COPY) "copied" else "cut"
        messages.trySend("${cleaned.size} item(s) $verb — navigate to destination and tap Paste Here")
    }

    fun cancelClipboard() {
        localState.update { it.copy(clipboard = null) }
    }

    fun pasteClipboardHere() {
        val server = uiState.value.selectedServer ?: return
        val clip = localState.value.clipboard ?: return
        if (clip.serverId != server.id) {
            localState.update { it.copy(clipboard = null) }
            return
        }
        val destRel = localState.value.currentRelativePath
        val verb = if (clip.mode == ClipboardOpMode.COPY) "Copying" else "Moving"
        runBusyOperation("$verb ${clip.relativePaths.size} item(s)…") {
            val res = if (clip.mode == ClipboardOpMode.COPY) {
                fileArchiveManager.copyEntries(
                    serverId = server.id,
                    sourceRelativePaths = clip.relativePaths,
                    destParentRelativePath = destRel,
                    conflictPolicy = ConflictPolicy.KEEP_BOTH,
                )
            } else {
                fileArchiveManager.moveEntries(
                    serverId = server.id,
                    sourceRelativePaths = clip.relativePaths,
                    destParentRelativePath = destRel,
                    conflictPolicy = ConflictPolicy.KEEP_BOTH,
                )
            }
            res.onSuccess { batch ->
                localState.update { it.copy(clipboard = null) }
                val doneVerb = if (clip.mode == ClipboardOpMode.COPY) "Copied" else "Moved"
                messages.trySend("$doneVerb ${batch.processedPaths.size} item(s)")
                refresh()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "$verb failed")
            }
        }
    }

    fun archiveEntries(relativePaths: List<String>, archiveName: String) {
        val server = uiState.value.selectedServer ?: return
        val destRel = localState.value.currentRelativePath
        runBusyOperation("Creating archive…") {
            val res = fileArchiveManager.createZipArchive(
                serverId = server.id,
                sourceRelativePaths = relativePaths,
                destParentRelativePath = destRel,
                archiveName = archiveName,
                conflictPolicy = ConflictPolicy.KEEP_BOTH,
            )
            res.onSuccess { created ->
                clearSelection()
                messages.trySend("Created ${created.archiveFile.name} (${created.fileCount} files)")
                refresh()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Archive creation failed")
            }
        }
    }

    fun extractArchive(
        archiveRelativePath: String,
        mode: ExtractMode,
        conflictPolicy: ConflictPolicy,
    ) {
        val server = uiState.value.selectedServer ?: return
        val destRel = localState.value.currentRelativePath
        runBusyOperation("Extracting archive…") {
            val res = fileArchiveManager.extractArchive(
                serverId = server.id,
                archiveRelativePath = archiveRelativePath,
                destParentRelativePath = destRel,
                mode = mode,
                conflictPolicy = conflictPolicy,
            )
            res.onSuccess { extracted ->
                val skipNote = if (extracted.skippedFiles > 0) " (${extracted.skippedFiles} skipped)" else ""
                messages.trySend("Extracted ${extracted.extractedFiles} file(s)$skipNote")
                refresh()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Extraction failed")
            }
        }
    }

    // ---- Cancel-Safe Device Export & Scoped Share ----

    fun beginEntryDeviceExport(entry: FileBrowserEntry): SaveFileRequest? {
        val server = uiState.value.selectedServer ?: return null
        if (entry.isLiveLocked || pathGuard.containsLiveLockedDescendant(server.id, entry.relativePath)) {
            messages.trySend("Live-locked world path cannot be exported directly while running. Use Hot Backup or Worlds → Save .mcworld.")
            return null
        }
        val suggestedName = if (entry.isDirectory) "${entry.name}.zip" else entry.name
        val mime = guessExportMimeType(suggestedName)
        val pending = PendingDeviceExport.SingleEntry(
            serverId = server.id,
            relativePath = entry.relativePath,
            isDirectory = entry.isDirectory,
            suggestedFileName = suggestedName,
            mimeType = mime,
        )
        localState.update { it.copy(pendingDeviceExport = pending) }
        return SaveFileRequest(suggestedFileName = suggestedName, mimeType = mime)
    }

    fun beginSelectedDeviceExport(): SaveFileRequest? {
        val server = uiState.value.selectedServer ?: return null
        val selected = localState.value.selectedRelativePaths.toList()
        if (selected.isEmpty()) return null
        if (selected.size == 1) {
            val match = localState.value.rawEntries.firstOrNull { it.relativePath == selected[0] }
            if (match != null) return beginEntryDeviceExport(match)
        }
        for (rel in selected) {
            if (pathGuard.containsLiveLockedDescendant(server.id, rel)) {
                messages.trySend("Selection contains live-locked world database. Stop the server or use Hot Backup.")
                return null
            }
        }
        val suggested = "${server.name.replace(Regex("[^A-Za-z0-9._ -]"), "_")}-files.zip"
        val pending = PendingDeviceExport.MultiEntries(
            serverId = server.id,
            relativePaths = selected,
            suggestedFileName = suggested,
        )
        localState.update { it.copy(pendingDeviceExport = pending) }
        return SaveFileRequest(suggestedFileName = suggested, mimeType = pending.mimeType)
    }

    fun beginWorldDeviceExport(world: WorldEntry): SaveFileRequest? {
        val server = uiState.value.selectedServer ?: return null
        val safeBase = world.folderName.replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "world" }
        val suggested = "$safeBase.mcworld"
        val pending = PendingDeviceExport.WorldMcworld(
            serverId = server.id,
            worldFolderName = world.folderName,
            suggestedFileName = suggested,
        )
        localState.update { it.copy(pendingDeviceExport = pending) }
        return SaveFileRequest(suggestedFileName = suggested, mimeType = pending.mimeType)
    }

    fun beginBackupDeviceExport(backup: BackupEntry): SaveFileRequest? {
        val server = uiState.value.selectedServer ?: return null
        val pending = PendingDeviceExport.BackupFile(
            serverId = server.id,
            backupFileName = backup.fileName,
            suggestedFileName = backup.fileName,
        )
        localState.update { it.copy(pendingDeviceExport = pending) }
        return SaveFileRequest(suggestedFileName = backup.fileName, mimeType = pending.mimeType)
    }

    fun cancelPendingDeviceExport() {
        localState.update { it.copy(pendingDeviceExport = null) }
    }

    fun completePendingDeviceExport(context: Context, targetUri: Uri) {
        val pending = localState.value.pendingDeviceExport ?: return
        localState.update { it.copy(pendingDeviceExport = null) }
        runBusyOperation("Saving ${pending.suggestedFileName}…") {
            var tempToDelete: File? = null
            try {
                val sourceFile = when (pending) {
                    is PendingDeviceExport.SingleEntry -> {
                        if (pending.isDirectory) {
                            fileArchiveManager.createTempExportZip(
                                serverId = pending.serverId,
                                sourceRelativePaths = listOf(pending.relativePath),
                                suggestedFileName = pending.suggestedFileName,
                            ).getOrThrow().also { tempToDelete = it }
                        } else {
                            withContext(ioDispatcher) {
                                pathGuard.resolveDocumentId(
                                    ServerPathGuard.buildDocumentId(pending.serverId, pending.relativePath),
                                    requireExists = true,
                                ).file
                            }
                        }
                    }

                    is PendingDeviceExport.MultiEntries -> {
                        fileArchiveManager.createTempExportZip(
                            serverId = pending.serverId,
                            sourceRelativePaths = pending.relativePaths,
                            suggestedFileName = pending.suggestedFileName,
                        ).getOrThrow().also { tempToDelete = it }
                    }

                    is PendingDeviceExport.WorldMcworld -> {
                        worldsAndProfileManager.prepareWorldExportArchive(
                            serverId = pending.serverId,
                            worldFolderName = pending.worldFolderName,
                            serverManager = serverManager,
                        ).getOrThrow().also { tempToDelete = it }
                    }

                    is PendingDeviceExport.BackupFile -> {
                        withContext(ioDispatcher) {
                            pathGuard.resolveDocumentId(
                                ServerPathGuard.buildDocumentId(
                                    pending.serverId,
                                    "backups/${pending.backupFileName}",
                                ),
                                requireExists = true,
                            ).file
                        }
                    }
                }

                fileArchiveManager.writeSourceToSafUri(
                    context = context,
                    sourceFile = sourceFile,
                    targetUri = targetUri,
                ).getOrThrow()

                clearSelection()
                messages.trySend("Saved ${pending.suggestedFileName} to device")
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                messages.trySend(t.message ?: "Failed to save to device")
            } finally {
                tempToDelete?.let { f -> withContext(ioDispatcher) { f.delete() } }
            }
        }
    }

    fun requestShareEntry(entry: FileBrowserEntry) {
        val server = uiState.value.selectedServer ?: return
        runBusyOperation("Preparing share…") {
            val res = fileArchiveManager.prepareShareableCopy(server.id, entry.relativePath)
            res.onSuccess { staged ->
                shareChannel.trySend(
                    ShareFileEvent(
                        file = staged,
                        mimeType = guessExportMimeType(staged.name),
                    ),
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Unable to prepare file for sharing")
            }
        }
    }

    fun requestShareBackup(backup: BackupEntry) {
        runBusyOperation("Preparing backup share…") {
            val res = fileArchiveManager.prepareShareableFileCopy(backup.file, backup.fileName)
            res.onSuccess { staged ->
                shareChannel.trySend(
                    ShareFileEvent(
                        file = staged,
                        mimeType = "application/zip",
                    ),
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Unable to share backup")
            }
        }
    }

    // ---- Editor ----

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
            messages.trySend("Binary or unsupported format; use Save to Device or SAF")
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
                    if (FileArchiveManager.isLikelyBinaryFile(doc.file)) {
                        throw IOException("Binary file detected (contains NUL bytes); cannot edit as text")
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

    // ---- Worlds Tab ----

    fun setActiveWorld(worldFolderName: String) {
        val server = uiState.value.selectedServer ?: return
        runBusyOperation("Switching active world…") {
            worldsAndProfileManager.setActiveWorld(server.id, worldFolderName)
                .onSuccess {
                    messages.trySend("Active world set to $worldFolderName")
                    refresh()
                }
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    messages.trySend(err.message ?: "Failed to set active world")
                }
        }
    }

    fun duplicateWorld(worldFolderName: String) {
        val server = uiState.value.selectedServer ?: return
        runBusyOperation("Duplicating world…") {
            worldsAndProfileManager.duplicateWorld(server.id, worldFolderName)
                .onSuccess { created ->
                    messages.trySend("Duplicated world as ${created.folderName}")
                    refresh()
                }
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    messages.trySend(err.message ?: "Failed to duplicate world")
                }
        }
    }

    fun renameWorld(currentFolderName: String, newFolderName: String) {
        val server = uiState.value.selectedServer ?: return
        runBusyOperation("Renaming world…") {
            worldsAndProfileManager.renameWorld(server.id, currentFolderName, newFolderName)
                .onSuccess { renamed ->
                    messages.trySend("Renamed world to ${renamed.folderName}")
                    refresh()
                }
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    messages.trySend(err.message ?: "Failed to rename world")
                }
        }
    }

    fun deleteWorld(worldFolderName: String) {
        val server = uiState.value.selectedServer ?: return
        runBusyOperation("Deleting world…") {
            worldsAndProfileManager.deleteWorld(server.id, worldFolderName)
                .onSuccess {
                    messages.trySend("Deleted world $worldFolderName")
                    refresh()
                }
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    messages.trySend(err.message ?: "Failed to delete world")
                }
        }
    }

    // ---- Packs Tab ----

    fun selectPackWorld(worldName: String) {
        localState.update { it.copy(selectedPackWorld = worldName) }
        refresh()
    }

    fun selectPackCategory(category: BedrockPackCategory) {
        localState.update { it.copy(packCategoryFilter = category) }
    }

    fun setShowStockPacks(show: Boolean) {
        localState.update { it.copy(showStockPacks = show) }
    }

    fun togglePackEnabled(pack: InstalledBedrockPack, enabled: Boolean) {
        val server = uiState.value.selectedServer ?: return
        val targetWorld = localState.value.selectedPackWorld
            ?: localState.value.packInventory?.targetWorldName
            ?: BedrockPackManager.DEFAULT_WORLD_NAME
        val running = uiState.value.isSelectedServerRunning
        viewModelScope.launch {
            bedrockPackManager.setPackEnabled(
                serverId = server.id,
                targetWorldFolder = targetWorld,
                pack = pack,
                enabled = enabled,
            ).onSuccess {
                val action = if (enabled) "Enabled" else "Disabled"
                val suffix = if (running) " — restart server to apply pack changes" else ""
                messages.trySend("$action ${pack.name} for $targetWorld$suffix")
                refresh()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Failed to update pack state")
            }
        }
    }

    fun deleteCustomPack(pack: InstalledBedrockPack) {
        val server = uiState.value.selectedServer ?: return
        val isRunning = serverManager.isServerActive(server.id)
        viewModelScope.launch {
            bedrockPackManager.deleteCustomPack(
                serverId = server.id,
                pack = pack,
                isServerRunning = isRunning,
            ).onSuccess {
                messages.trySend("Deleted pack ${pack.name}")
                refresh()
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Failed to delete pack")
            }
        }
    }

    // ---- Content Pack / World Import & Backups ----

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

    private fun runBusyOperation(label: String, block: suspend () -> Unit) {
        if (localState.value.isBusyOperation) return
        localState.update { it.copy(isBusyOperation = true, busyOperationLabel = label) }
        viewModelScope.launch {
            try {
                block()
            } finally {
                localState.update { it.copy(isBusyOperation = false, busyOperationLabel = null) }
            }
        }
    }

    private data class LoadedFilesSnapshot(
        val entries: List<FileBrowserEntry>,
        val backups: List<BackupEntry>,
        val worlds: List<WorldEntry>,
        val packInventory: PackInventory?,
    )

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
            val requestedPackWorld = if (serverChanged) null else localState.value.selectedPackWorld

            localState.update {
                it.copy(
                    isLoading = true,
                    currentRelativePath = relPath,
                    selectedRelativePaths = if (serverChanged) emptySet() else it.selectedRelativePaths,
                    editor = if (serverChanged) null else it.editor,
                )
            }

            val loaded = withContext(ioDispatcher) {
                val serverDir = serverRepository.serverDirectory(server.id).apply { mkdirs() }
                val targetDocId = ServerPathGuard.buildDocumentId(server.id, relPath)
                val children = runCatching { pathGuard.listVisibleChildren(targetDocId) }
                    .getOrElse { pathGuard.listVisibleChildren(server.id) }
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
                        isExtractableArchive = !isDir && FileArchiveManager.isSupportedArchiveName(doc.file.name),
                    )
                }
                val backups = worldBackupManager.listBackups(serverDir)
                val worlds = worldsAndProfileManager.listWorlds(server.id).getOrDefault(emptyList())
                val packs = bedrockPackManager.listInstalledPacks(
                    serverId = server.id,
                    targetWorldFolder = requestedPackWorld,
                ).getOrNull()
                LoadedFilesSnapshot(
                    entries = entries,
                    backups = backups,
                    worlds = worlds,
                    packInventory = packs,
                )
            }

            localState.update {
                it.copy(
                    loadedForServerId = server.id,
                    currentRelativePath = relPath,
                    rawEntries = loaded.entries,
                    backups = loaded.backups,
                    worlds = loaded.worlds,
                    packInventory = loaded.packInventory,
                    selectedPackWorld = loaded.packInventory?.targetWorldName ?: requestedPackWorld,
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
        private val cacheDir: File,
        private val pathGuard: ServerPathGuard,
        private val fileArchiveManager: FileArchiveManager,
        private val bedrockPackManager: BedrockPackManager,
        private val worldsAndProfileManager: WorldsAndProfileManager,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return FilesViewModel(
                serverRepository = serverRepository,
                serverManager = serverManager,
                serversRootDir = serversRootDir,
                contentPackImporter = contentPackImporter,
                worldBackupManager = worldBackupManager,
                cacheDir = cacheDir,
                pathGuardOverride = pathGuard,
                fileArchiveManagerOverride = fileArchiveManager,
                bedrockPackManagerOverride = bedrockPackManager,
                worldsAndProfileManagerOverride = worldsAndProfileManager,
            ) as T
        }
    }
}
