package com.ishikawamodz.bedrockhost.storage

import com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

enum class BedrockPackCategory {
    BEHAVIOR,
    RESOURCE,
}

@Serializable
data class WorldPackReference(
    @SerialName("pack_id")
    val packId: String,
    val version: List<Int>,
)

data class InstalledBedrockPack(
    val uuid: String,
    val name: String,
    val description: String,
    val version: List<Int>,
    val category: BedrockPackCategory,
    val folderName: String,
    val relativePath: String,
    val isDevelopmentPack: Boolean,
    val isStockPack: Boolean,
    val isEnabledInTargetWorld: Boolean,
    val moduleTypes: List<String> = emptyList(),
    val isWorldScopedPack: Boolean = false,
    val owningWorldFolder: String? = null,
) {
    val versionLabel: String
        get() = version.joinToString(".")
}

data class PackInventory(
    val activeWorldName: String,
    val targetWorldName: String,
    val availableWorlds: List<String>,
    val packs: List<InstalledBedrockPack>,
)

/**
 * Scans, parses, enables/disables, and deletes Minecraft Bedrock behavior & resource packs
 * (standard + development + world-embedded directories) with JSONC/BOM resilience and
 * BOM-free atomic world JSON writes.
 */
class BedrockPackManager(
    private val pathGuard: ServerPathGuard,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    companion object {
        const val DEFAULT_WORLD_NAME = "Bedrock level"
        private const val WORLD_BEHAVIOR_PACKS_FILE = "world_behavior_packs.json"
        private const val WORLD_RESOURCE_PACKS_FILE = "world_resource_packs.json"

        private val MINECRAFT_FORMAT_CODE_REGEX = Regex("§.")

        private val PACK_SCAN_DIRS = listOf(
            Triple("behavior_packs", BedrockPackCategory.BEHAVIOR, false),
            Triple("resource_packs", BedrockPackCategory.RESOURCE, false),
            Triple("development_behavior_packs", BedrockPackCategory.BEHAVIOR, true),
            Triple("development_resource_packs", BedrockPackCategory.RESOURCE, true),
        )

        private val WORLD_PACK_SCAN_DIRS = listOf(
            "behavior_packs" to BedrockPackCategory.BEHAVIOR,
            "resource_packs" to BedrockPackCategory.RESOURCE,
        )

        private val STOCK_PACK_PREFIXES = listOf(
            "vanilla",
            "chemistry",
            "experimental_",
            "editor",
            "test_vanilla",
        )

        @OptIn(ExperimentalSerializationApi::class)
        private val LENIENT_JSON = Json {
            ignoreUnknownKeys = true
            allowTrailingComma = true
            isLenient = true
        }

        private val PRETTY_JSON = Json {
            prettyPrint = true
            encodeDefaults = true
        }

        fun isStockPackFolderName(folderName: String): Boolean {
            val lower = folderName.lowercase()
            return STOCK_PACK_PREFIXES.any { prefix -> lower.startsWith(prefix) }
        }

        /**
         * Strips leading UTF-8 BOM (`\uFEFF`), `//` single-line comments, and `/* ... */` block
         * comments outside quoted JSON string literals so URLs like `"https://..."` remain intact.
         */
        fun stripJsonCommentsAndBom(raw: String): String {
            val input = if (raw.startsWith('\uFEFF')) raw.substring(1) else raw
            val out = StringBuilder(input.length)
            var i = 0
            val len = input.length
            var inString = false
            var escaped = false

            while (i < len) {
                val c = input[i]
                if (inString) {
                    out.append(c)
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '"') {
                        inString = false
                    }
                    i += 1
                    continue
                }

                if (c == '"') {
                    inString = true
                    out.append(c)
                    i += 1
                } else if (c == '/' && i + 1 < len && input[i + 1] == '/') {
                    i += 2
                    while (i < len && input[i] != '\n' && input[i] != '\r') {
                        i += 1
                    }
                } else if (c == '/' && i + 1 < len && input[i + 1] == '*') {
                    i += 2
                    while (i + 1 < len && !(input[i] == '*' && input[i + 1] == '/')) {
                        if (input[i] == '\n') out.append('\n')
                        i += 1
                    }
                    i = (i + 2).coerceAtMost(len)
                } else {
                    out.append(c)
                    i += 1
                }
            }
            return out.toString()
        }

        internal fun parseManifestVersion(versionElement: kotlinx.serialization.json.JsonElement?): List<Int>? {
            if (versionElement == null) return null
            return when (versionElement) {
                is JsonArray -> {
                    val nums = versionElement.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
                    if (nums.isEmpty()) {
                        null
                    } else {
                        listOf(
                            nums.getOrElse(0) { 0 },
                            nums.getOrElse(1) { 0 },
                            nums.getOrElse(2) { 0 },
                        )
                    }
                }

                is JsonPrimitive -> {
                    if (!versionElement.isString) return null
                    val core = versionElement.content.trim()
                        .substringBefore('-')
                        .substringBefore('+')
                    if (core.isEmpty()) return null
                    val parts = core.split('.')
                    val nums = parts.map { it.trim().toIntOrNull() ?: return null }
                    if (nums.isEmpty()) {
                        null
                    } else {
                        listOf(
                            nums.getOrElse(0) { 0 },
                            nums.getOrElse(1) { 0 },
                            nums.getOrElse(2) { 0 },
                        )
                    }
                }

                else -> null
            }
        }

        internal fun parseLangFile(content: String): Map<String, String> {
            val cleaned = if (content.startsWith('\uFEFF')) content.substring(1) else content
            val map = linkedMapOf<String, String>()
            for (rawLine in cleaned.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val eq = line.indexOf('=')
                if (eq <= 0) continue
                val key = line.substring(0, eq).trim()
                val valueWithComment = line.substring(eq + 1)
                val value = valueWithComment.substringBefore("##").trim()
                if (key.isNotEmpty() && value.isNotEmpty()) {
                    map[key] = value
                }
            }
            return map
        }

        internal fun stripFormatCodes(text: String): String {
            return text.replace(MINECRAFT_FORMAT_CODE_REGEX, "").trim()
        }
    }

    suspend fun listInstalledPacks(
        serverId: String,
        targetWorldFolder: String? = null,
    ): Result<PackInventory> = withContext(ioDispatcher) {
        try {
            val serverDoc = pathGuard.resolveDocumentId(serverId, requireExists = false)
            val serverDir = serverDoc.file
            val rawActiveWorldName = readActiveWorldName(serverDir)
            val activeWorldName = runCatching { pathGuard.sanitizeDisplayName(rawActiveWorldName) }
                .getOrDefault(DEFAULT_WORLD_NAME)
            val availableWorlds = listWorldFolders(serverDir)

            val rawTargetWorld = when {
                !targetWorldFolder.isNullOrBlank() && targetWorldFolder in availableWorlds -> targetWorldFolder
                activeWorldName in availableWorlds -> activeWorldName
                availableWorlds.isNotEmpty() -> availableWorlds.first()
                else -> activeWorldName
            }
            val resolvedTargetWorld = runCatching { pathGuard.sanitizeDisplayName(rawTargetWorld) }
                .getOrDefault(DEFAULT_WORLD_NAME)

            val worldsDir = File(serverDir, "worlds")
            val worldDir = File(worldsDir, resolvedTargetWorld)
            val safeWorldDir = !Files.isSymbolicLink(worldsDir.toPath()) &&
                !Files.isSymbolicLink(worldDir.toPath()) &&
                runCatching {
                    worldDir.canonicalFile.toPath().startsWith(serverDir.canonicalFile.toPath())
                }.getOrDefault(false)

            val enabledBehaviorIds = if (safeWorldDir) {
                readWorldPackReferences(File(worldDir, WORLD_BEHAVIOR_PACKS_FILE))
                    .map { it.packId.lowercase() }
                    .toSet()
            } else {
                emptySet()
            }
            val enabledResourceIds = if (safeWorldDir) {
                readWorldPackReferences(File(worldDir, WORLD_RESOURCE_PACKS_FILE))
                    .map { it.packId.lowercase() }
                    .toSet()
            } else {
                emptySet()
            }

            val packs = mutableListOf<InstalledBedrockPack>()
            val seenKeys = hashSetOf<Triple<BedrockPackCategory, String, String>>()

            fun scanContainer(
                container: File,
                containerRel: String,
                category: BedrockPackCategory,
                isDevelopmentPack: Boolean,
                isWorldScopedPack: Boolean,
                owningWorldFolder: String?,
            ) {
                if (Files.isSymbolicLink(container.toPath()) ||
                    !Files.isDirectory(container.toPath(), LinkOption.NOFOLLOW_LINKS)
                ) {
                    return
                }
                val subdirs = container.listFiles()
                    ?.filter { child ->
                        !Files.isSymbolicLink(child.toPath()) &&
                            Files.isDirectory(child.toPath(), LinkOption.NOFOLLOW_LINKS)
                    }
                    ?.sortedBy { it.name.lowercase() }
                    ?: return

                for (packDir in subdirs) {
                    val parsed = parsePackDirectory(
                        packDir = packDir,
                        containerRel = containerRel,
                        category = category,
                        isDevelopmentPack = isDevelopmentPack,
                        isWorldScopedPack = isWorldScopedPack,
                        owningWorldFolder = owningWorldFolder,
                        enabledIds = if (category == BedrockPackCategory.BEHAVIOR) {
                            enabledBehaviorIds
                        } else {
                            enabledResourceIds
                        },
                    )
                    if (parsed != null) {
                        val dedupKey = Triple(parsed.category, parsed.uuid.lowercase(), parsed.relativePath)
                        if (seenKeys.add(dedupKey)) {
                            packs += parsed
                        }
                    }
                }
            }

            // 1. Server-root & development pack directories
            for ((dirRel, category, isDev) in PACK_SCAN_DIRS) {
                scanContainer(
                    container = File(serverDir, dirRel),
                    containerRel = dirRel,
                    category = category,
                    isDevelopmentPack = isDev,
                    isWorldScopedPack = false,
                    owningWorldFolder = null,
                )
            }

            // 2. World-embedded pack directories (<serverDir>/worlds/<targetWorld>/{behavior,resource}_packs/)
            if (safeWorldDir && Files.isDirectory(worldDir.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                for ((subDirName, category) in WORLD_PACK_SCAN_DIRS) {
                    scanContainer(
                        container = File(worldDir, subDirName),
                        containerRel = "worlds/$resolvedTargetWorld/$subDirName",
                        category = category,
                        isDevelopmentPack = false,
                        isWorldScopedPack = true,
                        owningWorldFolder = resolvedTargetWorld,
                    )
                }
            }

            val sorted = packs.sortedWith(
                compareBy<InstalledBedrockPack> { it.isStockPack }
                    .thenByDescending { it.isEnabledInTargetWorld }
                    .thenBy { it.name.lowercase() },
            )

            Result.success(
                PackInventory(
                    activeWorldName = activeWorldName,
                    targetWorldName = resolvedTargetWorld,
                    availableWorlds = availableWorlds,
                    packs = sorted,
                ),
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun setPackEnabled(
        serverId: String,
        targetWorldFolder: String,
        pack: InstalledBedrockPack,
        enabled: Boolean,
    ): Result<Unit> = withContext(ioDispatcher) {
        try {
            val safeWorld = pathGuard.sanitizeDisplayName(targetWorldFolder)
            val jsonFileName = when (pack.category) {
                BedrockPackCategory.BEHAVIOR -> WORLD_BEHAVIOR_PACKS_FILE
                BedrockPackCategory.RESOURCE -> WORLD_RESOURCE_PACKS_FILE
            }
            val worldDirRel = "worlds/$safeWorld"
            val worldDoc = pathGuard.resolveDocumentId(
                ServerPathGuard.buildDocumentId(serverId, worldDirRel),
                requireExists = false,
            )
            if (!Files.exists(worldDoc.file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                worldDoc.file.mkdirs()
            }
            val jsonDoc = pathGuard.resolveDocumentId(
                ServerPathGuard.buildDocumentId(serverId, "$worldDirRel/$jsonFileName"),
                requireExists = false,
            )
            pathGuard.assertMutable(jsonDoc, DocumentMutation.WRITE)

            val existing = readWorldPackReferences(jsonDoc.file)
            val deduped = linkedMapOf<String, WorldPackReference>()
            for (ref in existing) {
                deduped[ref.packId.lowercase()] = ref
            }
            val targetKey = pack.uuid.lowercase()
            if (enabled) {
                deduped[targetKey] = WorldPackReference(
                    packId = pack.uuid,
                    version = pack.version,
                )
            } else {
                deduped.remove(targetKey)
            }

            writeWorldPackReferencesAtomically(jsonDoc.file, deduped.values.toList())
            pathGuard.assertCanonicalContainment(jsonDoc.file)
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun deleteCustomPack(
        serverId: String,
        pack: InstalledBedrockPack,
        isServerRunning: Boolean,
    ): Result<Unit> = withContext(ioDispatcher) {
        try {
            if (isServerRunning) {
                return@withContext Result.failure(
                    IllegalStateException("Stop the server before deleting a pack"),
                )
            }
            if (pack.isStockPack || isStockPackFolderName(pack.folderName)) {
                return@withContext Result.failure(
                    SecurityException("Cannot delete stock Bedrock pack: ${pack.folderName}"),
                )
            }
            val docId = ServerPathGuard.buildDocumentId(serverId, pack.relativePath)
            val resolved = pathGuard.resolveDocumentId(docId, requireExists = true)
            pathGuard.deleteSafely(resolved)

            val serverDir = pathGuard.resolveDocumentId(serverId, requireExists = false).file
            val jsonFileName = when (pack.category) {
                BedrockPackCategory.BEHAVIOR -> WORLD_BEHAVIOR_PACKS_FILE
                BedrockPackCategory.RESOURCE -> WORLD_RESOURCE_PACKS_FILE
            }
            // World-scoped packs only strip pack_id from their owning world; root/dev packs strip all worlds.
            val targetWorlds = if (pack.isWorldScopedPack && pack.owningWorldFolder != null) {
                val safeOwner = pathGuard.sanitizeDisplayName(pack.owningWorldFolder)
                listOf(safeOwner)
            } else {
                listWorldFolders(serverDir)
            }
            for (worldName in targetWorlds) {
                val worldJsonRel = "worlds/$worldName/$jsonFileName"
                val jsonDoc = runCatching {
                    pathGuard.resolveDocumentId(
                        ServerPathGuard.buildDocumentId(serverId, worldJsonRel),
                        requireExists = true,
                    )
                }.getOrNull() ?: continue

                val existing = readWorldPackReferences(jsonDoc.file)
                val filtered = existing.filterNot { it.packId.equals(pack.uuid, ignoreCase = true) }
                if (filtered.size != existing.size) {
                    writeWorldPackReferencesAtomically(jsonDoc.file, filtered)
                }
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    private fun parsePackDirectory(
        packDir: File,
        containerRel: String,
        category: BedrockPackCategory,
        isDevelopmentPack: Boolean,
        isWorldScopedPack: Boolean,
        owningWorldFolder: String?,
        enabledIds: Set<String>,
    ): InstalledBedrockPack? {
        val manifestFile = File(packDir, "manifest.json")
        if (!Files.isRegularFile(manifestFile.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            Files.isSymbolicLink(manifestFile.toPath())
        ) {
            return null
        }

        val rawManifest = runCatching { manifestFile.readText(StandardCharsets.UTF_8) }.getOrNull()
            ?: return null
        val cleanedManifest = stripJsonCommentsAndBom(rawManifest)
        val manifest = runCatching {
            LENIENT_JSON.decodeFromString<BedrockPackManifest>(cleanedManifest)
        }.getOrNull() ?: return null

        // Strictly read header.uuid — NEVER fall back to modules[].uuid
        val headerUuid = manifest.header?.uuid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val version = parseManifestVersion(manifest.header.version) ?: listOf(1, 0, 0)

        val langMap by lazy { readEnUsLangMap(packDir) }
        val resolvedName = resolveLocalizedText(
            rawValue = manifest.header.name,
            defaultLangKey = "pack.name",
            langMap = langMap,
            fallback = packDir.name,
        )
        val resolvedDescription = resolveLocalizedText(
            rawValue = manifest.header.description,
            defaultLangKey = "pack.description",
            langMap = langMap,
            fallback = "",
        )
        val moduleTypes = manifest.modules
            .mapNotNull { it.type?.trim()?.lowercase() }
            .filter { it.isNotEmpty() }

        return InstalledBedrockPack(
            uuid = headerUuid,
            name = resolvedName,
            description = resolvedDescription,
            version = version,
            category = category,
            folderName = packDir.name,
            relativePath = "$containerRel/${packDir.name}",
            isDevelopmentPack = isDevelopmentPack,
            isStockPack = isStockPackFolderName(packDir.name),
            isEnabledInTargetWorld = headerUuid.lowercase() in enabledIds,
            moduleTypes = moduleTypes,
            isWorldScopedPack = isWorldScopedPack,
            owningWorldFolder = owningWorldFolder,
        )
    }

    private fun readEnUsLangMap(packDir: File): Map<String, String> {
        val textsDir = File(packDir, "texts")
        if (Files.isSymbolicLink(textsDir.toPath())) return emptyMap()
        val langFile = File(textsDir, "en_US.lang")
        if (!Files.isRegularFile(langFile.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            Files.isSymbolicLink(langFile.toPath())
        ) {
            return emptyMap()
        }
        val text = runCatching { langFile.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return emptyMap()
        return parseLangFile(text)
    }

    private fun resolveLocalizedText(
        rawValue: String?,
        defaultLangKey: String,
        langMap: Map<String, String>,
        fallback: String,
    ): String {
        val trimmed = rawValue?.trim().orEmpty()
        val shouldLookup = trimmed.isEmpty() ||
            trimmed.equals(defaultLangKey, ignoreCase = true) ||
            trimmed.startsWith("pack.", ignoreCase = true) ||
            trimmed.startsWith("%")
        if (shouldLookup) {
            val lookupKey = trimmed.removePrefix("%").ifEmpty { defaultLangKey }
            val localized = langMap[lookupKey] ?: langMap[defaultLangKey]
            if (!localized.isNullOrBlank()) {
                val stripped = stripFormatCodes(localized)
                if (stripped.isNotEmpty()) return stripped
            }
        }
        val strippedRaw = stripFormatCodes(trimmed)
        return if (strippedRaw.isNotEmpty() && !shouldLookup) {
            strippedRaw
        } else {
            fallback
        }
    }

    private fun readActiveWorldName(serverDir: File): String {
        val propsFile = File(serverDir, "server.properties")
        if (!Files.isRegularFile(propsFile.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            Files.isSymbolicLink(propsFile.toPath())
        ) {
            return DEFAULT_WORLD_NAME
        }
        val doc = runCatching { ServerPropertiesStore.readFile(propsFile) }.getOrNull()
        return doc?.get("level-name")?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_WORLD_NAME
    }

    private fun listWorldFolders(serverDir: File): List<String> {
        val worldsDir = File(serverDir, "worlds")
        if (!Files.isDirectory(worldsDir.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            Files.isSymbolicLink(worldsDir.toPath())
        ) {
            return emptyList()
        }
        return worldsDir.listFiles()
            ?.filter { child ->
                !Files.isSymbolicLink(child.toPath()) &&
                    Files.isDirectory(child.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    !pathGuard.isBlockedRelativePath("worlds/${child.name}")
            }
            ?.map { it.name }
            ?.sortedBy { it.lowercase() }
            ?: emptyList()
    }

    internal fun readWorldPackReferences(file: File): List<WorldPackReference> {
        if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            Files.isSymbolicLink(file.toPath())
        ) {
            return emptyList()
        }
        val raw = runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return emptyList()
        val cleaned = stripJsonCommentsAndBom(raw).trim()
        if (cleaned.isEmpty()) return emptyList()
        return runCatching {
            LENIENT_JSON.decodeFromString<List<WorldPackReference>>(cleaned)
        }.getOrDefault(emptyList())
    }

    private fun writeWorldPackReferencesAtomically(
        targetFile: File,
        references: List<WorldPackReference>,
    ) {
        val parent = targetFile.parentFile ?: throw IOException("Target file has no parent: $targetFile")
        parent.mkdirs()
        val deduped = linkedMapOf<String, WorldPackReference>()
        for (ref in references) {
            val id = ref.packId.trim()
            if (id.isEmpty()) continue
            val normVer = listOf(
                ref.version.getOrElse(0) { 0 },
                ref.version.getOrElse(1) { 0 },
                ref.version.getOrElse(2) { 0 },
            )
            deduped[id.lowercase()] = WorldPackReference(packId = id, version = normVer)
        }
        val encoded = PRETTY_JSON.encodeToString(deduped.values.toList()) + "\n"
        val bytes = encoded.toByteArray(StandardCharsets.UTF_8) // UTF-8 strictly without BOM

        val tempFile = File(parent, ".${targetFile.name}.part.${UUID.randomUUID()}")
        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(bytes)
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
}
