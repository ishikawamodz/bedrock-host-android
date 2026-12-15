package com.ishikawamodz.bedrockhost.storage

import com.ishikawamodz.bedrockhost.runtime.AndroidPosixOps
import com.ishikawamodz.bedrockhost.runtime.ArchiveExtractor
import com.ishikawamodz.bedrockhost.runtime.ArchiveLimits
import com.ishikawamodz.bedrockhost.runtime.ArchiveSecurityException
import com.ishikawamodz.bedrockhost.runtime.PosixOps
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

@Serializable
internal data class BedrockPackManifest(
    @SerialName("format_version")
    val formatVersion: Int? = null,
    val header: BedrockPackHeader? = null,
    val modules: List<BedrockPackModule> = emptyList(),
)

@Serializable
internal data class BedrockPackHeader(
    val name: String? = null,
    val description: String? = null,
    val uuid: String? = null,
    val version: JsonElement? = null,
)

@Serializable
internal data class BedrockPackModule(
    val type: String? = null,
    val uuid: String? = null,
)

enum class ImportedContentType {
    BEHAVIOR_PACK,
    RESOURCE_PACK,
    WORLD,
}

data class ImportedContentItem(
    val type: ImportedContentType,
    val displayName: String,
    val folderName: String,
    val destinationPath: String,
    val uuid: String? = null,
)

data class ContentImportResult(
    val sourceFileName: String,
    val items: List<ImportedContentItem>,
) {
    val behaviorPackCount: Int
        get() = items.count { it.type == ImportedContentType.BEHAVIOR_PACK }
    val resourcePackCount: Int
        get() = items.count { it.type == ImportedContentType.RESOURCE_PACK }
    val worldCount: Int
        get() = items.count { it.type == ImportedContentType.WORLD }
}

/**
 * Pure-Kotlin `.mcpack`, `.mcaddon`, and `.mcworld` importer enforcing `android-security-guard` §1:
 * - Always extracts via [ArchiveExtractor.extractZip] into a sibling temp staging directory
 *   (guaranteed deletion in `finally`) — never shells out and never extracts directly into `serverDir`.
 * - Enforces canonical containment under `<serverDir>/{behavior_packs,resource_packs,worlds}/`.
 * - Blocks `.mcworld` imports while the server is active / live-locked.
 */
class ContentPackImporter(
    private val posixOps: PosixOps = AndroidPosixOps,
    private val isServerActive: (serverId: String) -> Boolean = { false },
    private val isLiveLockedPath: (serverId: String, relativePath: String) -> Boolean = { _, _ -> false },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val limits: ArchiveLimits = ArchiveLimits(),
) {
    companion object {
        const val MAX_NESTING_DEPTH = 2
        private const val MAX_FOLDER_NAME_LENGTH = 48
        private const val BEHAVIOR_PACKS_DIR = "behavior_packs"
        private const val RESOURCE_PACKS_DIR = "resource_packs"
        private const val WORLDS_DIR = "worlds"

        private val MINECRAFT_FORMAT_CODE_REGEX = Regex("§.")
        private val DISALLOWED_FOLDER_CHARS_REGEX = Regex("[^A-Za-z0-9._ -]")
        private val SAFE_FOLDER_NAME_REGEX = Regex("^[A-Za-z0-9._ -]{1,48}$")

        @OptIn(ExperimentalSerializationApi::class)
        private val MANIFEST_JSON = Json {
            ignoreUnknownKeys = true
            allowTrailingComma = true
            isLenient = true
        }

        internal fun sanitizeFolderName(rawName: String?, fallback: String): String {
            val stripped = (rawName ?: "")
                .replace(MINECRAFT_FORMAT_CODE_REGEX, "")
                .replace(DISALLOWED_FOLDER_CHARS_REGEX, "_")
                .trim(' ', '.')
                .take(MAX_FOLDER_NAME_LENGTH)
                .trim(' ', '.')
            if (stripped.isNotEmpty() &&
                stripped != "." &&
                stripped != ".." &&
                SAFE_FOLDER_NAME_REGEX.matches(stripped)
            ) {
                return stripped
            }
            return fallback
        }
    }

    private data class StagedPackCandidate(
        val packDir: File,
        val type: ImportedContentType,
        val displayName: String,
        val preferredFolderName: String,
        val uuid: String?,
    )

    suspend fun importArchive(
        archiveFile: File,
        originalFileName: String,
        serverId: String,
        serverDir: File,
    ): Result<ContentImportResult> = withContext(ioDispatcher) {
        if (!archiveFile.isFile) {
            return@withContext Result.failure(
                IllegalArgumentException("Archive file not found: ${archiveFile.name}"),
            )
        }

        val effectiveName = originalFileName.trim().ifEmpty { archiveFile.name }
        val ext = effectiveName.substringAfterLast('.', "").lowercase()
        val stagingParent = serverDir.parentFile ?: serverDir
        stagingParent.mkdirs()
        serverDir.mkdirs()

        val tempStagingDirs = mutableListOf<File>()
        try {
            val outerStaging = File(stagingParent, ".import-stage-${UUID.randomUUID()}")
            tempStagingDirs += outerStaging
            ArchiveExtractor.extractZip(
                archiveFile = archiveFile,
                destDir = outerStaging,
                posixOps = posixOps,
                limits = limits,
            )

            val imported = when (ext) {
                "mcpack" -> importSinglePackFromStaging(
                    stagingDir = outerStaging,
                    archiveBaseName = effectiveName.substringBeforeLast('.'),
                    serverDir = serverDir,
                )

                "mcaddon" -> importAddonFromStaging(
                    stagingDir = outerStaging,
                    stagingParent = stagingParent,
                    tempStagingDirs = tempStagingDirs,
                    archiveBaseName = effectiveName.substringBeforeLast('.'),
                    serverDir = serverDir,
                    currentDepth = 1,
                )

                "mcworld" -> listOf(
                    importWorldFromStaging(
                        stagingDir = outerStaging,
                        archiveBaseName = effectiveName.substringBeforeLast('.'),
                        serverId = serverId,
                        serverDir = serverDir,
                    ),
                )

                "zip" -> autoDetectAndImportFromStaging(
                    stagingDir = outerStaging,
                    stagingParent = stagingParent,
                    tempStagingDirs = tempStagingDirs,
                    archiveBaseName = effectiveName.substringBeforeLast('.'),
                    serverId = serverId,
                    serverDir = serverDir,
                )

                else -> throw IllegalArgumentException(
                    "Unsupported archive extension '.$ext'. Supported: .mcpack, .mcaddon, .mcworld",
                )
            }

            Result.success(
                ContentImportResult(
                    sourceFileName = effectiveName,
                    items = imported,
                ),
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        } finally {
            for (dir in tempStagingDirs) {
                deleteDirectoryNoFollow(dir)
            }
        }
    }

    private fun autoDetectAndImportFromStaging(
        stagingDir: File,
        stagingParent: File,
        tempStagingDirs: MutableList<File>,
        archiveBaseName: String,
        serverId: String,
        serverDir: File,
    ): List<ImportedContentItem> {
        if (findWorldRoot(stagingDir) != null) {
            return listOf(
                importWorldFromStaging(stagingDir, archiveBaseName, serverId, serverDir),
            )
        }
        if (findPackRoot(stagingDir) != null) {
            return importSinglePackFromStaging(stagingDir, archiveBaseName, serverDir)
        }
        return importAddonFromStaging(
            stagingDir = stagingDir,
            stagingParent = stagingParent,
            tempStagingDirs = tempStagingDirs,
            archiveBaseName = archiveBaseName,
            serverDir = serverDir,
            currentDepth = 1,
        )
    }

    private fun importSinglePackFromStaging(
        stagingDir: File,
        archiveBaseName: String,
        serverDir: File,
    ): List<ImportedContentItem> {
        val packRoot = findPackRoot(stagingDir)
            ?: throw IllegalArgumentException("Archive does not contain a valid manifest.json")
        val candidate = parsePackCandidate(packRoot, archiveBaseName)
        return listOf(installPackCandidate(candidate, serverDir))
    }

    private fun importAddonFromStaging(
        stagingDir: File,
        stagingParent: File,
        tempStagingDirs: MutableList<File>,
        archiveBaseName: String,
        serverDir: File,
        currentDepth: Int,
    ): List<ImportedContentItem> {
        val candidates = mutableListOf<StagedPackCandidate>()
        collectAddonPackCandidates(
            dir = stagingDir,
            stagingParent = stagingParent,
            tempStagingDirs = tempStagingDirs,
            archiveBaseName = archiveBaseName,
            currentDepth = currentDepth,
            out = candidates,
        )
        if (candidates.isEmpty()) {
            throw IllegalArgumentException("No valid packs found inside .mcaddon archive")
        }
        return candidates.map { installPackCandidate(it, serverDir) }
    }

    private fun collectAddonPackCandidates(
        dir: File,
        stagingParent: File,
        tempStagingDirs: MutableList<File>,
        archiveBaseName: String,
        currentDepth: Int,
        out: MutableList<StagedPackCandidate>,
    ) {
        // Case 1: direct manifest.json at this root
        val directManifest = File(dir, "manifest.json")
        if (directManifest.isFile && !Files.isSymbolicLink(directManifest.toPath())) {
            out += parsePackCandidate(dir, archiveBaseName)
            return
        }

        val entries = meaningfulChildren(dir)
        val nestedMcpacks = entries.filter {
            it.isFile && !Files.isSymbolicLink(it.toPath()) &&
                it.name.lowercase().endsWith(".mcpack")
        }
        val nestedSubdirsWithManifest = entries.filter {
            it.isDirectory && !Files.isSymbolicLink(it.toPath()) &&
                File(it, "manifest.json").let { mf -> mf.isFile && !Files.isSymbolicLink(mf.toPath()) }
        }

        for (mcpackFile in nestedMcpacks) {
            if (currentDepth >= MAX_NESTING_DEPTH) {
                throw ArchiveSecurityException(
                    "Nested archive exceeds max nesting depth ($MAX_NESTING_DEPTH): ${mcpackFile.name}",
                )
            }
            val nestedStage = File(stagingParent, ".import-nested-${UUID.randomUUID()}")
            tempStagingDirs += nestedStage
            ArchiveExtractor.extractZip(
                archiveFile = mcpackFile,
                destDir = nestedStage,
                posixOps = posixOps,
                limits = limits,
            )
            // Enforce max nesting depth: reject further nested .mcpack/.mcaddon inside depth 2
            val nestedPackRoot = findPackRoot(nestedStage)
                ?: throw IllegalArgumentException(
                    "Nested pack '${mcpackFile.name}' does not contain a valid manifest.json",
                )
            out += parsePackCandidate(nestedPackRoot, mcpackFile.name.substringBeforeLast('.'))
        }

        for (subdir in nestedSubdirsWithManifest) {
            out += parsePackCandidate(subdir, subdir.name)
        }

        // If nothing found directly, unwrap a single top-level wrapper folder (e.g. MyAddon/{BP,RP})
        if (out.isEmpty() && entries.size == 1 && entries[0].isDirectory && !Files.isSymbolicLink(entries[0].toPath())) {
            collectAddonPackCandidates(
                dir = entries[0],
                stagingParent = stagingParent,
                tempStagingDirs = tempStagingDirs,
                archiveBaseName = entries[0].name,
                currentDepth = currentDepth,
                out = out,
            )
        }
    }

    private fun parsePackCandidate(
        packRoot: File,
        fallbackName: String,
    ): StagedPackCandidate {
        val manifestFile = File(packRoot, "manifest.json")
        if (!manifestFile.isFile || Files.isSymbolicLink(manifestFile.toPath())) {
            throw IllegalArgumentException("Missing manifest.json in pack")
        }
        val rawText = manifestFile.readText(StandardCharsets.UTF_8)
        val cleanedText = BedrockPackManager.stripJsonCommentsAndBom(rawText)
        val manifest = try {
            MANIFEST_JSON.decodeFromString<BedrockPackManifest>(cleanedText)
        } catch (t: Throwable) {
            throw IllegalArgumentException("Malformed manifest.json: ${t.message}", t)
        }

        val moduleTypes = manifest.modules
            .mapNotNull { it.type?.trim()?.lowercase() }
            .filter { it.isNotEmpty() }

        val type = when {
            moduleTypes.any { it == "data" || it == "script" || it == "javascript" } ->
                ImportedContentType.BEHAVIOR_PACK

            moduleTypes.any { it == "resources" } ->
                ImportedContentType.RESOURCE_PACK

            else -> throw IllegalArgumentException(
                "Unsupported or missing pack module type in manifest.json (expected 'data', 'script', or 'resources')",
            )
        }

        val rawHeaderName = manifest.header?.name?.trim().orEmpty()
        val needsLangLookup = rawHeaderName.isEmpty() ||
            rawHeaderName.equals("pack.name", ignoreCase = true) ||
            rawHeaderName.startsWith("pack.", ignoreCase = true) ||
            rawHeaderName.startsWith("%")
        val resolvedLangName = if (needsLangLookup) {
            val textsDir = File(packRoot, "texts")
            val langFile = File(textsDir, "en_US.lang")
            if (!Files.isSymbolicLink(textsDir.toPath()) &&
                Files.isRegularFile(langFile.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.isSymbolicLink(langFile.toPath())
            ) {
                val langMap = runCatching {
                    BedrockPackManager.parseLangFile(langFile.readText(StandardCharsets.UTF_8))
                }.getOrDefault(emptyMap())
                val lookupKey = rawHeaderName.removePrefix("%").ifEmpty { "pack.name" }
                val localized = langMap[lookupKey] ?: langMap["pack.name"]
                localized?.let { BedrockPackManager.stripFormatCodes(it) }?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        } else {
            null
        }

        val headerName = when {
            resolvedLangName != null -> resolvedLangName
            !needsLangLookup -> rawHeaderName
                .replace(MINECRAFT_FORMAT_CODE_REGEX, "")
                .trim()
                .takeIf { it.isNotEmpty() }
            else -> null
        }
        val displayName = headerName ?: fallbackName.ifBlank { "Imported Pack" }
        val preferredFolder = sanitizeFolderName(headerName ?: fallbackName, fallback = "pack")

        return StagedPackCandidate(
            packDir = packRoot,
            type = type,
            displayName = displayName,
            preferredFolderName = preferredFolder,
            uuid = manifest.header?.uuid?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    private fun installPackCandidate(
        candidate: StagedPackCandidate,
        serverDir: File,
    ): ImportedContentItem {
        val containerRel = when (candidate.type) {
            ImportedContentType.BEHAVIOR_PACK -> BEHAVIOR_PACKS_DIR
            ImportedContentType.RESOURCE_PACK -> RESOURCE_PACKS_DIR
            ImportedContentType.WORLD -> WORLDS_DIR
        }
        val containerDir = ensureSafeContainerDir(serverDir, containerRel)
        val (folderName, destDir) = allocateUniqueSafeDestination(
            containerDir = containerDir,
            baseFolderName = candidate.preferredFolderName,
        )
        moveDirectoryIntoPlace(candidate.packDir, destDir, containerDir)
        return ImportedContentItem(
            type = candidate.type,
            displayName = candidate.displayName,
            folderName = folderName,
            destinationPath = "$containerRel/$folderName",
            uuid = candidate.uuid,
        )
    }

    private fun importWorldFromStaging(
        stagingDir: File,
        archiveBaseName: String,
        serverId: String,
        serverDir: File,
    ): ImportedContentItem {
        val worldRoot = findWorldRoot(stagingDir)
            ?: throw IllegalArgumentException("World archive does not contain level.dat")

        val levelNameFile = File(worldRoot, "levelname.txt")
        val rawLevelName = if (levelNameFile.isFile && !Files.isSymbolicLink(levelNameFile.toPath())) {
            runCatching {
                levelNameFile.readLines(StandardCharsets.UTF_8)
                    .firstOrNull { it.isNotBlank() }
                    ?.trim()
            }.getOrNull()
        } else {
            null
        }

        val displayName = (rawLevelName ?: archiveBaseName)
            .replace(MINECRAFT_FORMAT_CODE_REGEX, "")
            .trim()
            .ifEmpty { "Imported World" }
        val preferredFolder = sanitizeFolderName(
            rawName = rawLevelName ?: archiveBaseName,
            fallback = "Imported_World",
        )

        val worldsDir = ensureSafeContainerDir(serverDir, WORLDS_DIR)
        val (folderName, destDir) = allocateUniqueSafeDestination(
            containerDir = worldsDir,
            baseFolderName = preferredFolder,
        )

        // Reject world import while the server is active / live-locked.
        if (isServerActive(serverId) ||
            isLiveLockedPath(serverId, "$WORLDS_DIR/$folderName/db") ||
            isLiveLockedPath(serverId, "$WORLDS_DIR/$folderName/db/CURRENT")
        ) {
            throw SecurityException(
                "Cannot import world while server '$serverId' is running (live LevelDB lock active)",
            )
        }

        moveDirectoryIntoPlace(worldRoot, destDir, worldsDir)
        return ImportedContentItem(
            type = ImportedContentType.WORLD,
            displayName = displayName,
            folderName = folderName,
            destinationPath = "$WORLDS_DIR/$folderName",
        )
    }

    private fun findPackRoot(stagingDir: File): File? {
        val rootManifest = File(stagingDir, "manifest.json")
        if (rootManifest.isFile && !Files.isSymbolicLink(rootManifest.toPath())) {
            return stagingDir
        }
        val entries = meaningfulChildren(stagingDir)
        if (entries.size == 1 && entries[0].isDirectory && !Files.isSymbolicLink(entries[0].toPath())) {
            val wrappedManifest = File(entries[0], "manifest.json")
            if (wrappedManifest.isFile && !Files.isSymbolicLink(wrappedManifest.toPath())) {
                return entries[0]
            }
        }
        return null
    }

    private fun findWorldRoot(stagingDir: File): File? {
        val rootLevelDat = File(stagingDir, "level.dat")
        if (rootLevelDat.isFile && !Files.isSymbolicLink(rootLevelDat.toPath())) {
            return stagingDir
        }
        val entries = meaningfulChildren(stagingDir)
        if (entries.size == 1 && entries[0].isDirectory && !Files.isSymbolicLink(entries[0].toPath())) {
            val wrappedLevelDat = File(entries[0], "level.dat")
            if (wrappedLevelDat.isFile && !Files.isSymbolicLink(wrappedLevelDat.toPath())) {
                return entries[0]
            }
        }
        return null
    }

    private fun meaningfulChildren(dir: File): List<File> {
        return dir.listFiles()
            ?.filter { child ->
                val name = child.name
                name != "__MACOSX" && name != ".DS_Store"
            }
            ?.sortedBy { it.name.lowercase() }
            ?: emptyList()
    }

    private fun ensureSafeContainerDir(serverDir: File, containerName: String): File {
        val canonicalServer = serverDir.canonicalFile
        val container = File(canonicalServer, containerName)
        if (Files.isSymbolicLink(container.toPath())) {
            throw ArchiveSecurityException("Container '$containerName' is a symbolic link")
        }
        if (!container.exists() && !container.mkdirs()) {
            throw IOException("Failed to create container directory: $containerName")
        }
        val canonicalContainer = container.canonicalFile
        if (!canonicalContainer.toPath().startsWith(canonicalServer.toPath()) ||
            canonicalContainer == canonicalServer
        ) {
            throw ArchiveSecurityException("Container escapes server directory: $containerName")
        }
        return canonicalContainer
    }

    private fun allocateUniqueSafeDestination(
        containerDir: File,
        baseFolderName: String,
    ): Pair<String, File> {
        val canonicalContainer = containerDir.canonicalFile
        for (attempt in 1..999) {
            val candidateName = if (attempt == 1) {
                baseFolderName
            } else {
                val suffix = "_$attempt"
                val maxBase = (MAX_FOLDER_NAME_LENGTH - suffix.length).coerceAtLeast(1)
                "${baseFolderName.take(maxBase).trimEnd(' ', '.')}$suffix"
            }
            val dest = File(canonicalContainer, candidateName)
            val canonicalDest = dest.canonicalFile
            if (!canonicalDest.toPath().startsWith(canonicalContainer.toPath()) ||
                canonicalDest == canonicalContainer
            ) {
                throw ArchiveSecurityException("Destination folder escapes container: $candidateName")
            }
            if (!Files.exists(dest.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                return candidateName to dest
            }
        }
        throw IOException("Unable to allocate unique destination folder for $baseFolderName")
    }

    private fun moveDirectoryIntoPlace(sourceDir: File, destDir: File, containerDir: File) {
        val canonicalContainer = containerDir.canonicalFile.toPath()
        val destCanonical = destDir.canonicalFile.toPath()
        if (!destCanonical.startsWith(canonicalContainer) || destCanonical == canonicalContainer) {
            throw ArchiveSecurityException("Target destination escapes container: ${destDir.name}")
        }
        try {
            Files.move(sourceDir.toPath(), destDir.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) {
            try {
                Files.move(sourceDir.toPath(), destDir.toPath())
            } catch (_: IOException) {
                copyDirectoryTreeSafely(sourceDir, destDir)
                deleteDirectoryNoFollow(sourceDir)
            }
        }
        val postCanonical = destDir.canonicalFile.toPath()
        if (!postCanonical.startsWith(canonicalContainer) || postCanonical == canonicalContainer) {
            throw ArchiveSecurityException("Post-move destination escapes container: ${destDir.name}")
        }
    }

    private fun copyDirectoryTreeSafely(source: File, dest: File) {
        val srcPath = source.toPath()
        if (Files.isSymbolicLink(srcPath)) {
            throw ArchiveSecurityException("Refusing to copy symbolic link: ${source.name}")
        }
        if (Files.isDirectory(srcPath, LinkOption.NOFOLLOW_LINKS)) {
            if (!dest.exists() && !dest.mkdirs()) {
                throw IOException("Failed to create directory: ${dest.name}")
            }
            posixOps.chmod(dest.absolutePath, ArchiveExtractor.MODE_DIR)
            source.listFiles()?.forEach { child ->
                if (child.name != "__MACOSX" && child.name != ".DS_Store") {
                    copyDirectoryTreeSafely(child, File(dest, child.name))
                }
            }
        } else if (Files.isRegularFile(srcPath, LinkOption.NOFOLLOW_LINKS)) {
            dest.parentFile?.mkdirs()
            Files.copy(
                srcPath,
                dest.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                LinkOption.NOFOLLOW_LINKS,
            )
            posixOps.chmod(dest.absolutePath, ArchiveExtractor.MODE_FILE_PLAIN)
        }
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
